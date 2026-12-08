//! Finds the game's class loader, loads prism-core.jar on top of it and starts the core.
//! Runs on the agent's own thread (attached to the JVM as a daemon thread).

use crate::jvm::{self, Env, Jvmti};
use crate::log::log;
use jni_sys::*;
use std::ffi::c_void;
use std::path::Path;
use std::ptr::null_mut;
use std::sync::atomic::{AtomicBool, AtomicPtr, AtomicUsize, Ordering};
use std::sync::Mutex;
use std::time::{Duration, Instant};

/// Set by Native.unload0() (or the unload file); the agent thread then shuts down.
pub static UNLOAD: AtomicBool = AtomicBool::new(false);
static JVMTI: AtomicPtr<c_void> = AtomicPtr::new(null_mut());
/// Threads inside one of our natives or the class file hook right now; the DLL is only freed at 0.
static IN_FLIGHT: AtomicUsize = AtomicUsize::new(0);
/// The class file hook events are global, so only one retransform runs at a time.
static RETRANSFORM: Mutex<()> = Mutex::new(());
/// False when a thread was still inside our code at unload, so the DLL must stay loaded.
pub static SAFE_TO_FREE: AtomicBool = AtomicBool::new(true);

/// Counts a thread into our code for as long as it lives.
struct InFlight;

impl InFlight {
    fn enter() -> InFlight {
        IN_FLIGHT.fetch_add(1, Ordering::SeqCst);
        InFlight
    }
}

impl Drop for InFlight {
    fn drop(&mut self) {
        IN_FLIGHT.fetch_sub(1, Ordering::SeqCst);
    }
}

/// Runs `f`, turning a Rust panic into a log line and `fallback` instead of crashing the game.
pub fn guard<T>(what: &str, fallback: T, f: impl FnOnce() -> T) -> T {
    let _in = InFlight::enter();
    match std::panic::catch_unwind(std::panic::AssertUnwindSafe(f)) {
        Ok(v) => v,
        Err(e) => {
            let msg = e
                .downcast_ref::<&str>()
                .map(|s| s.to_string())
                .or_else(|| e.downcast_ref::<String>().cloned())
                .unwrap_or_else(|| "unknown".into());
            log(&format!("{what} panicked: {msg}"));
            fallback
        }
    }
}

/// Which class names the client uses.
fn mode_of(env: Env, loader: jobject) -> Option<(&'static str, jclass)> {
    if let Some(mc) = env.load_class(loader, "net.minecraft.client.Minecraft") {
        if env
            .static_method(mc, "getMinecraft", "()Lnet/minecraft/client/Minecraft;")
            .is_some()
        {
            return Some(("mcp", mc)); // Lunar
        }
        if env
            .static_method(mc, "func_71410_x", "()Lnet/minecraft/client/Minecraft;")
            .is_some()
        {
            return Some(("srg", mc)); // Forge
        }
        env.delete_local(mc);
    }
    if let Some(mc) = env.load_class(loader, "ave") {
        if env.static_method(mc, "A", "()Lave;").is_some() {
            return Some(("notch", mc)); // vanilla 1.8.9
        }
        env.delete_local(mc);
    }
    None
}

pub struct Game {
    pub loader: jobject, // global refs
    pub minecraft: jclass,
    pub mode: &'static str,
    /// how the loader was found, and the loader itself (for the log)
    pub found_by: &'static str,
    pub loader_name: String,
}

/// 1) JVMTI: the loader that defined the Minecraft class the game runs (exact: asking another
///    loader to load Minecraft could define a second copy that the game never uses),
/// 2) without JVMTI: the context class loaders of all threads (Lunar's and Forge's show up there).
fn find_game(env: Env, ti: Option<Jvmti>, threads: bool) -> Option<Game> {
    let found = |loader: jobject, found_by: &'static str| -> Option<Game> {
        let (mode, mc) = mode_of(env, loader)?;
        Some(Game {
            loader: env.global(loader),
            minecraft: env.global(mc),
            mode,
            found_by,
            loader_name: env.call_to_string(loader).unwrap_or_default(),
        })
    };
    // 1) JVMTI
    if let Some(ti) = ti {
        let mut game = None;
        ti.for_class_loaders(
            env,
            &["Lnet/minecraft/client/Minecraft;", "Lave;"],
            |_, loader| {
                game = found(loader, "loaded classes");
                game.is_some()
            },
        );
        if game.is_some() || !threads {
            return game;
        }
    }
    // 2) threads (with JVMTI only as a last resort: asking a thread's loader can load the class early)
    (|| -> Option<Game> {
        let thread = env.find_class("java/lang/Thread").ok()?;
        let all = env.static_method(thread, "getAllStackTraces", "()Ljava/util/Map;")?;
        let map = env.call_static_object(thread, all, &[]).ok()?;
        let map_cls = env.find_class("java/util/Map").ok()?;
        let key_set = env.method(map_cls, "keySet", "()Ljava/util/Set;").ok()?;
        let set = env.call_object(map, key_set, &[]).ok()?;
        let coll = env.find_class("java/util/Collection").ok()?;
        let to_array = env.method(coll, "toArray", "()[Ljava/lang/Object;").ok()?;
        let arr = env.call_object(set, to_array, &[]).ok()?;
        let ctx = env
            .method(thread, "getContextClassLoader", "()Ljava/lang/ClassLoader;")
            .ok()?;
        for i in 0..env.array_len(arr) {
            let t = env.array_get(arr, i);
            if t.is_null() {
                let _ = env.take_exception();
                continue;
            }
            if let Ok(loader) = env.call_object(t, ctx, &[]) {
                if !loader.is_null() {
                    if let Some(g) = found(loader, "thread context") {
                        return Some(g);
                    }
                    env.delete_local(loader);
                }
            }
            env.delete_local(t);
        }
        None
    })()
}

/// A URLClassLoader for the core jar with the game's loader as parent, so the core sees game classes.
fn core_loader(env: Env, jar: &Path, parent: jobject) -> Result<jobject, String> {
    let file_cls = env.find_class("java/io/File")?;
    let path = env.string(&jar.to_string_lossy());
    let file = env.new_object(file_cls, "(Ljava/lang/String;)V", &[jvalue { l: path }])?;
    let to_uri = env.method(file_cls, "toURI", "()Ljava/net/URI;")?;
    let uri = env.call_object(file, to_uri, &[])?;
    let uri_cls = env.find_class("java/net/URI")?;
    let to_url = env.method(uri_cls, "toURL", "()Ljava/net/URL;")?;
    let url = env.call_object(uri, to_url, &[])?;
    let url_cls = env.find_class("java/net/URL")?;
    let urls = env.new_object_array(url_cls, 1, url)?;
    let ucl = env.find_class("java/net/URLClassLoader")?;
    env.new_object(
        ucl,
        "([Ljava/net/URL;Ljava/lang/ClassLoader;)V",
        &[jvalue { l: urls }, jvalue { l: parent }],
    )
}

// ------------------------------------------------------------------ natives of prism.core.Native

extern "system" fn n_log(env: *mut JNIEnv, _: jclass, line: jstring) {
    guard("Native.log0", (), || log(&Env(env).rust_string(line)));
}

extern "system" fn n_unload(_: *mut JNIEnv, _: jclass) {
    let _in = InFlight::enter();
    UNLOAD.store(true, Ordering::SeqCst);
}

// The class being retransformed by Native.retransform0 on this thread, and its transformer.
thread_local! {
    static ACTIVE: std::cell::Cell<Option<(usize, usize)>> = const { std::cell::Cell::new(None) };
}

/// Native.retransform0(Class target, Function<byte[], byte[]> transformer): retransforms `target`,
/// passing its original bytes (not earlier retransforms) through `transformer` (null = back to the original class).
/// Returns 0 or the JVMTI error code (-1 when JVMTI is not available).
extern "system" fn n_retransform(
    env: *mut JNIEnv,
    _: jclass,
    target: jclass,
    transformer: jobject,
) -> jint {
    guard("Native.retransform0", -1, || retransform(env, target, transformer))
}

/// Native.crypt0(byte[] data, boolean protect): encrypts or decrypts API keys for this Windows
/// user (DPAPI). Returns null when it can't (or not on Windows).
extern "system" fn n_crypt(env: *mut JNIEnv, _: jclass, data: jbyteArray, protect: jboolean) -> jbyteArray {
    guard("Native.crypt0", null_mut(), || {
        if data.is_null() {
            return null_mut();
        }
        let e = Env(env);
        match crate::secret::crypt(&e.byte_array(data), protect != 0) {
            Some(out) => e.new_byte_array(&out),
            None => null_mut(),
        }
    })
}

/// Native.addToBoot0(String jar): adds a jar to the bootstrap class path (JVMTI), so its classes
/// are visible from every class loader. Returns 0, the JVMTI error code, -1 without JVMTI, or -2
/// for a path the JVM might misread (it takes the platform's encoding, not UTF-8).
extern "system" fn n_add_to_boot(env: *mut JNIEnv, _: jclass, jar: jstring) -> jint {
    guard("Native.addToBoot0", -1, || {
        let p = JVMTI.load(Ordering::SeqCst);
        if p.is_null() || jar.is_null() {
            return -1;
        }
        let path = Env(env).rust_string(jar);
        if !path.is_ascii() || path.contains('\0') {
            return -2;
        }
        let ti: Jvmti = unsafe { std::mem::transmute(p) };
        let r = ti.add_to_bootstrap_search(&std::ffi::CString::new(path).unwrap_or_default());
        if r != 0 {
            log(&format!("AddToBootstrapClassLoaderSearch failed: JVMTI error {r}"));
        }
        r
    })
}

fn retransform(_env: *mut JNIEnv, target: jclass, transformer: jobject) -> jint {
    // the lock first: finish() clears JVMTI under it, so the pointer read after it is still live
    let _one = RETRANSFORM.lock().unwrap_or_else(|e| e.into_inner());
    let p = JVMTI.load(Ordering::SeqCst);
    if p.is_null() || target.is_null() {
        return -1;
    }
    let ti: Jvmti = unsafe { std::mem::transmute(p) };
    ACTIVE.with(|a| a.set(Some((target as usize, transformer as usize))));
    ti.class_file_load_hook_events(true);
    let r = ti.retransform(target);
    ti.class_file_load_hook_events(false);
    ACTIVE.with(|a| a.set(None));
    if r != 0 {
        log(&format!("RetransformClasses failed: JVMTI error {r}"));
    }
    r
}

/// ClassFileLoadHook: only acts on the class Native.retransform0 is working on, on its thread.
extern "system" fn class_file_load_hook(
    _jvmti: *mut c_void,
    jni: *mut JNIEnv,
    class_being_redefined: jclass,
    _loader: jobject,
    _name: *const std::ffi::c_char,
    _pd: jobject,
    len: jint,
    data: *const u8,
    new_len: *mut jint,
    new_data: *mut *mut u8,
) {
    guard("class file hook", (), || transform(class_being_redefined, jni, len, data, new_len, new_data))
}

fn transform(
    class_being_redefined: jclass,
    jni: *mut JNIEnv,
    len: jint,
    data: *const u8,
    new_len: *mut jint,
    new_data: *mut *mut u8,
) {
    let Some((target, transformer)) = ACTIVE.with(|a| a.get()) else {
        return;
    };
    let (target, transformer) = (target as jclass, transformer as jobject);
    if class_being_redefined.is_null() || transformer.is_null() || jni.is_null() || data.is_null() {
        return;
    }
    let env = Env(jni);
    if !env.same_object(class_being_redefined, target) {
        return;
    }
    let p = JVMTI.load(Ordering::SeqCst);
    if p.is_null() {
        return;
    }
    let ti: Jvmti = unsafe { std::mem::transmute(p) };
    if !env.push_frame(16) {
        return;
    }
    let result = (|| -> Result<Option<Vec<u8>>, String> {
        let input = env.new_byte_array(unsafe { std::slice::from_raw_parts(data, len as usize) });
        if input.is_null() {
            return Err("out of memory".into());
        }
        let function = env.find_class("java/util/function/Function")?;
        let apply = env.method(function, "apply", "(Ljava/lang/Object;)Ljava/lang/Object;")?;
        let out = env.call_object(transformer, apply, &[jvalue { l: input }])?;
        if out.is_null() {
            return Ok(None);
        }
        let bytes = env.find_class("[B")?;
        if !env.is_instance_of(out, bytes) {
            return Err("the transformer did not return a byte[]".into());
        }
        Ok(Some(env.byte_array(out)))
    })();
    env.pop_frame();
    match result {
        Ok(Some(bytes)) => {
            let mem = ti.allocate(bytes.len());
            if !mem.is_null() {
                unsafe {
                    std::ptr::copy_nonoverlapping(bytes.as_ptr(), mem, bytes.len());
                    *new_len = bytes.len() as jint;
                    *new_data = mem;
                }
            }
        }
        Ok(None) => {}
        Err(e) => log(&format!("transformer failed: {e}")),
    }
}

// ------------------------------------------------------------------ the agent thread

pub struct Paths {
    pub home: std::path::PathBuf,
    pub core_jar: std::path::PathBuf,
}

/// Everything the agent does, start to unload. `extra_unload` is polled for an outside unload request.
/// bin\status-<pid>: one line for the app ("starting", "started", "failed: <why>", "stayed loaded", "unloaded").
pub fn status(paths: &Paths, line: &str) {
    let file = paths.core_jar.with_file_name(format!("status-{}", std::process::id()));
    if std::fs::write(&file, line).is_err() {
        log("can't write the status file");
    }
}

static FAILED: AtomicBool = AtomicBool::new(false);

fn failed(paths: &Paths, why: &str) {
    FAILED.store(true, Ordering::SeqCst);
    status(paths, &format!("failed: {why}"));
}

pub fn run(vm: *mut JavaVM, paths: Paths, extra_unload: impl Fn() -> bool) {
    UNLOAD.store(false, Ordering::SeqCst);
    FAILED.store(false, Ordering::SeqCst);
    status(&paths, "starting");
    let Some(env) = jvm::attach(vm, "Prism Agent") else {
        log("can't attach to the JVM");
        failed(&paths, "can't attach to Java");
        return;
    };
    let ti = Jvmti::get(vm);
    if let Some(t) = ti {
        let retransform = t.enable_retransform();
        if retransform {
            t.set_class_file_load_hook(class_file_load_hook);
        }
        log(&format!("JVMTI ready (retransform classes: {retransform})"));
        JVMTI.store(
            unsafe { std::mem::transmute::<Jvmti, *mut c_void>(t) },
            Ordering::SeqCst,
        );
    } else {
        log("JVMTI not available");
    }

    // wait for Minecraft to be loaded (injecting at the launcher screen is fine)
    let started = Instant::now();
    let game = loop {
        if UNLOAD.load(Ordering::SeqCst) || extra_unload() {
            return finish(vm, ti, None, None, &paths);
        }
        let g = if env.push_frame(256) {
            let threads = ti.is_none() || started.elapsed() > Duration::from_secs(60);
            let g = find_game(env, ti, threads);
            env.pop_frame();
            g
        } else {
            None
        };
        if let Some(g) = g {
            break g;
        }
        if started.elapsed() > Duration::from_secs(300) {
            log("gave up: no Minecraft 1.8.9 classes found in 5 minutes");
            failed(&paths, "this game isn't Minecraft 1.8.9");
            return finish(vm, ti, None, None, &paths);
        }
        std::thread::sleep(Duration::from_millis(500));
    };
    log(&format!(
        "game found: {} names ({}), class loader from {}: {}",
        game.mode,
        match game.mode {
            "mcp" => "Lunar",
            "srg" => "Forge",
            _ => "vanilla based",
        },
        game.found_by,
        game.loader_name.chars().take(120).collect::<String>()
    ));

    let core = match start_core(env, &paths, &game) {
        Ok(c) => {
            status(&paths, "started");
            Some(c)
        }
        Err(e) => {
            log(&format!("core failed to start: {e}"));
            failed(&paths, &e);
            None
        }
    };

    if core.is_some() {
        while !UNLOAD.load(Ordering::SeqCst) && !extra_unload() {
            std::thread::sleep(Duration::from_millis(100));
        }
        log("unload requested");
    }
    finish(vm, ti, Some(game), core, &paths)
}

pub struct Core {
    loader: jobject, // global
    native: jclass,  // global
    prism: jclass,   // global
}

fn start_core(env: Env, paths: &Paths, game: &Game) -> Result<Core, String> {
    if !paths.core_jar.exists() {
        return Err(format!("{} is missing", paths.core_jar.display()));
    }
    if !env.push_frame(64) {
        return Err("out of memory".into());
    }
    // set as soon as they exist, so a failure below can undo them
    let mut loader: jobject = null_mut();
    let mut native: jclass = null_mut();
    let r = (|| {
        loader = core_loader(env, &paths.core_jar, game.loader)?;
        native = env
            .load_class(loader, "prism.core.Native")
            .ok_or("prism.core.Native not in core jar")?;
        env.register_natives(
            native,
            &[
                ("log0", "(Ljava/lang/String;)V", n_log as *mut c_void),
                ("unload0", "()V", n_unload as *mut c_void),
                (
                    "retransform0",
                    "(Ljava/lang/Class;Ljava/util/function/Function;)I",
                    n_retransform as *mut c_void,
                ),
                ("addToBoot0", "(Ljava/lang/String;)I", n_add_to_boot as *mut c_void),
            ],
        )?;
        // separately: a core from before 0.20 has no crypt0, and that mustn't stop it starting
        if env
            .register_natives(native, &[("crypt0", "([BZ)[B", n_crypt as *mut c_void)])
            .is_err()
        {
            log("this core can't use encrypted keys");
        }
        let prism = env
            .load_class(loader, "prism.core.Prism")
            .ok_or("prism.core.Prism not in core jar")?;
        let start = env
            .static_method(
                prism,
                "start",
                "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/String;",
            )
            .ok_or("Prism.start missing")?;
        let home = env.string(&paths.home.to_string_lossy());
        let mode = env.string(game.mode);
        let err = env.call_static_object(
            prism,
            start,
            &[
                jvalue { l: home },
                jvalue { l: mode },
                jvalue { l: game.minecraft },
            ],
        )?;
        if !err.is_null() {
            return Err(env.rust_string(err));
        }
        log("core started");
        Ok(Core {
            loader: env.global(loader),
            native: env.global(native),
            prism: env.global(prism),
        })
    })();
    if r.is_err() {
        // the core cleaned up after itself (or never ran); drop our natives and its jar
        if !native.is_null() {
            env.unregister_natives(native);
        }
        if !loader.is_null() {
            close_loader(env, loader);
        }
    }
    env.pop_frame();
    r
}

fn close_loader(env: Env, loader: jobject) {
    if let Ok(ucl) = env.find_class("java/net/URLClassLoader") {
        if let Ok(close) = env.method(ucl, "close", "()V") {
            let _ = env.call_void(loader, close, &[]);
        }
        env.delete_local(ucl);
    }
}

/// Stops the core, removes our natives and lets go of every Java reference, then detaches.
fn finish(vm: *mut JavaVM, ti: Option<Jvmti>, game: Option<Game>, core: Option<Core>, paths: &Paths) {
    if let Some(env) = jvm::env_of(vm) {
        if let Some(core) = core {
            if let Some(stop) = env.static_method(core.prism, "stop", "()V") {
                if let Err(e) = env.call_static_void(core.prism, stop, &[]) {
                    log(&format!("Prism.stop failed: {e}"));
                }
            }
            // after this, Native methods throw UnsatisfiedLinkError instead of calling into a freed DLL
            env.unregister_natives(core.native);
            close_loader(env, core.loader);
            env.delete_global(core.native);
            env.delete_global(core.prism);
            env.delete_global(core.loader);
        }
        if let Some(g) = game {
            env.delete_global(g.minecraft);
            env.delete_global(g.loader);
        }
    }
    {
        // a retransform that already started finishes first; after this none can start
        let _one = RETRANSFORM.lock().unwrap_or_else(|e| e.into_inner());
        JVMTI.store(null_mut(), Ordering::SeqCst);
    }
    // a thread may have entered a native or the class file hook just before
    let waited = Instant::now();
    while IN_FLIGHT.load(Ordering::SeqCst) > 0 && waited.elapsed() < Duration::from_secs(5) {
        std::thread::sleep(Duration::from_millis(10));
    }
    if let Some(t) = ti {
        t.dispose();
    }
    jvm::detach(vm);
    if crate::launch::LAUNCHED.load(Ordering::SeqCst) {
        // started with the game: the JVM holds the agent, so it can't load again until a restart
        status(paths, "stayed loaded");
    } else if IN_FLIGHT.load(Ordering::SeqCst) > 0 {
        // freeing the DLL now could crash the game; leaving it loaded costs a little memory
        log("a thread is still inside Prism; the agent stays loaded");
        SAFE_TO_FREE.store(false, Ordering::SeqCst);
        status(paths, "stayed loaded");
    } else if !FAILED.load(Ordering::SeqCst) {
        status(paths, "unloaded");
    }
    log("unloaded");
    crate::log::close();
}
