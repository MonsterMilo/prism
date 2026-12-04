//! Prism started with the game (-agentpath, or JAVA_TOOL_OPTIONS set by the Prism app) instead of
//! injected into a running one.
//!
//! Loaded this early, the agent keeps an untouched copy of each Minecraft class as it loads: it
//! hands the JVM the same bytes back, which makes HotSpot store the original class file. When Prism
//! later places its hooks, the JVM then starts from those original bytes instead of rebuilding the
//! class from memory, which some clients (Badlion) turn into classes that fail verification.
//! The core starts as soon as the JVM is up (VMInit), on the agent's own thread as usual.

use crate::boot::{self, Paths};
use crate::jvm::Jvmti;
use crate::log::log;
use jni_sys::*;
use std::ffi::{c_char, c_void, CStr};
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::Mutex;

/// True when the agent was loaded with the game (never freed then: the JVM holds it).
pub static LAUNCHED: AtomicBool = AtomicBool::new(false);
static VM: AtomicUsize = AtomicUsize::new(0);
static TI: AtomicUsize = AtomicUsize::new(0);
static PATHS: Mutex<Option<Paths>> = Mutex::new(None);

/// Sets up the class copies and the start at VMInit. Returns the JNI result for Agent_OnLoad.
pub fn on_load(vm: *mut JavaVM, paths: Paths) -> jint {
    LAUNCHED.store(true, Ordering::SeqCst);
    crate::log::open(&paths.home.join("logs"));
    log(&format!("Prism agent {} loaded with the game (pid {})", env!("CARGO_PKG_VERSION"), std::process::id()));
    VM.store(vm as usize, Ordering::SeqCst);
    *PATHS.lock().unwrap_or_else(|e| e.into_inner()) = Some(paths);
    let Some(ti) = Jvmti::get(vm) else {
        log("JVMTI not available at launch");
        return 0;   // never stop the game from starting
    };
    TI.store(unsafe { std::mem::transmute::<Jvmti, usize>(ti) }, Ordering::SeqCst);
    let keep = ti.enable_retransform();
    if ti.set_launch_callbacks(vm_init, class_loaded) != 0 || ti.event_on(50) != 0 {
        log("can't watch for the game's start");
        return 0;
    }
    if keep && ti.event_on(54) == 0 {
        log("keeping original game classes");
    }
    0
}

/// Minecraft's own classes: net/minecraft/... (Lunar, Forge) or short obfuscated names in the
/// default package (vanilla based clients, Badlion), about 3,000 classes.
fn game_class(name: &[u8]) -> bool {
    name.starts_with(b"net/minecraft/")
        || (!name.is_empty() && name.len() <= 4 && name.iter().all(|c| c.is_ascii_lowercase()))
}

extern "system" fn class_loaded(
    _jvmti: *mut c_void,
    _jni: *mut JNIEnv,
    class_being_redefined: jclass,
    _loader: jobject,
    name: *const c_char,
    _pd: jobject,
    len: jint,
    data: *const u8,
    new_len: *mut jint,
    new_data: *mut *mut u8,
) {
    if !class_being_redefined.is_null() || name.is_null() || data.is_null() || len <= 0 {
        return;   // a retransform (Prism's own) or a class without a name
    }
    let _ = std::panic::catch_unwind(|| {
        if !game_class(unsafe { CStr::from_ptr(name) }.to_bytes()) {
            return;
        }
        let ti: Jvmti = unsafe { std::mem::transmute(TI.load(Ordering::SeqCst)) };
        let mem = ti.allocate(len as usize);
        if mem.is_null() {
            return;
        }
        // the same bytes back: the JVM then keeps the original class file for retransforms
        unsafe {
            std::ptr::copy_nonoverlapping(data, mem, len as usize);
            *new_len = len;
            *new_data = mem;
        }
    });
}

extern "system" fn vm_init(_jvmti: *mut c_void, _jni: *mut JNIEnv, _thread: jobject) {
    let _ = std::panic::catch_unwind(|| {
        let Some(paths) = PATHS.lock().unwrap_or_else(|e| e.into_inner()).take() else { return };
        let vm = VM.load(Ordering::SeqCst);
        let unload_file = paths.home.join("bin").join(format!("unload-{}", std::process::id()));
        let _ = std::fs::remove_file(&unload_file);
        std::thread::spawn(move || {
            let unload = || {
                let hit = unload_file.exists();
                if hit {
                    let _ = std::fs::remove_file(&unload_file);
                }
                hit
            };
            let run = || boot::run(vm as *mut JavaVM, paths, unload);
            if std::panic::catch_unwind(std::panic::AssertUnwindSafe(run)).is_err() {
                log("agent thread panicked");
            }
        });
    });
}

#[cfg(test)]
mod tests {
    #[test]
    fn game_class() {
        assert!(super::game_class(b"net/minecraft/client/gui/GuiIngame"));
        assert!(super::game_class(b"avo"));
        assert!(super::game_class(b"bfr"));
        assert!(!super::game_class(b"java/lang/String"));
        assert!(!super::game_class(b"com/moonsworth/lunar/Foo"));
        assert!(!super::game_class(b"Main"));
        assert!(!super::game_class(b"abcde"));
    }
}
