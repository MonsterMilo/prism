//! prism_agent: the native part of Prism.
//!
//! On Windows the Prism app loads this DLL into the game with LoadLibraryW. DllMain starts a
//! thread that finds the JVM (JNI_GetCreatedJavaVMs), waits for Minecraft's classes, loads
//! prism-core.jar on top of the game's class loader and calls prism.core.Prism.start().
//!
//! File layout (the Prism folder, %APPDATA%\Prism):
//!   bin\prism_agent-<build>.dll   this DLL (named per build so updates never hit a locked file)
//!   bin\prism-core-<build>.jar    the Java core of the same build
//!   bin\unload-<pid>              created by the app to unload Prism from that game
//!
//! On other systems the same code can be loaded as a JVMTI agent (Agent_OnAttach), which the
//! tests use: options = "<prism folder>|<core jar>".
//!
//! It can also start with the game (Agent_OnLoad, from -agentpath or JAVA_TOOL_OPTIONS): see launch.rs.

mod boot;
mod jvm;
mod launch;
mod log;
#[path = "../../shared/secret.rs"]
mod secret;

use std::path::PathBuf;

/// bin\prism_agent-abc.dll -> (Prism folder, bin\prism-core-abc.jar)
#[allow(dead_code)]
fn paths_from_dll(dll: &std::path::Path) -> boot::Paths {
    let bin = dll.parent().map(PathBuf::from).unwrap_or_default();
    let home = bin
        .parent()
        .map(PathBuf::from)
        .unwrap_or_else(|| bin.clone());
    let stem = dll
        .file_stem()
        .map(|s| s.to_string_lossy().into_owned())
        .unwrap_or_default();
    let jar = match stem.strip_prefix("prism_agent-") {
        Some(build) => format!("prism-core-{build}.jar"),
        None => "prism-core.jar".to_string(),
    };
    boot::Paths {
        home,
        core_jar: bin.join(jar),
    }
}

#[cfg(windows)]
mod win {
    use super::*;
    use jni_sys::{jint, jsize, JavaVM, JNI_OK};
    use std::ffi::c_void;
    use std::os::windows::ffi::OsStringExt;
    use std::ptr::null_mut;
    use windows_sys::Win32::Foundation::{BOOL, HMODULE, TRUE};
    use windows_sys::Win32::System::LibraryLoader::{
        DisableThreadLibraryCalls, FreeLibraryAndExitThread, GetModuleFileNameW, GetModuleHandleA,
        GetProcAddress,
    };
    use windows_sys::Win32::System::SystemServices::DLL_PROCESS_ATTACH;
    use windows_sys::Win32::System::Threading::{CreateThread, GetCurrentProcessId};

    static mut SELF: HMODULE = null_mut();

    type GetCreatedJavaVMs = unsafe extern "system" fn(*mut *mut JavaVM, jsize, *mut jsize) -> jint;

    fn find_vm() -> Option<*mut JavaVM> {
        unsafe {
            let jvm = GetModuleHandleA(c"jvm.dll".as_ptr().cast());
            if jvm.is_null() {
                return None;
            }
            let f = GetProcAddress(jvm, c"JNI_GetCreatedJavaVMs".as_ptr().cast())?;
            let f: GetCreatedJavaVMs = std::mem::transmute(f);
            let mut vm: *mut JavaVM = null_mut();
            let mut n: jsize = 0;
            (f(&mut vm, 1, &mut n) == JNI_OK && n > 0 && !vm.is_null()).then_some(vm)
        }
    }

    fn own_path() -> PathBuf {
        let mut buf = [0u16; 1024];
        let n = unsafe { GetModuleFileNameW(SELF, buf.as_mut_ptr(), buf.len() as u32) } as usize;
        PathBuf::from(std::ffi::OsString::from_wide(&buf[..n]))
    }

    unsafe extern "system" fn agent_thread(_: *mut c_void) -> u32 {
        // loaded with the game: Agent_OnLoad runs right after this DLL loads, and starts the core
        // itself once Java is up. The JVM holds the DLL, so it's never freed here.
        std::thread::sleep(std::time::Duration::from_millis(1500));
        if launch::LAUNCHED.load(std::sync::atomic::Ordering::SeqCst) {
            return 0;
        }
        // a panic must not take the game down, and the DLL must still be freed after one
        if std::panic::catch_unwind(agent_main).is_err() {
            log::log("agent thread panicked");
        }
        // give any thread that was just inside our code a moment to leave, then unload the DLL
        std::thread::sleep(std::time::Duration::from_millis(300));
        if boot::SAFE_TO_FREE.load(std::sync::atomic::Ordering::SeqCst)
            && !launch::LAUNCHED.load(std::sync::atomic::Ordering::SeqCst)
        {
            FreeLibraryAndExitThread(SELF, 0);
        }
        0
    }

    fn agent_main() {
        let paths = paths_from_dll(&own_path());
        log::open(&paths.home.join("logs"));
        log::log(&format!(
            "Prism agent {} loaded into pid {}",
            env!("CARGO_PKG_VERSION"),
            unsafe { GetCurrentProcessId() }
        ));
        let unload_file = paths
            .core_jar
            .with_file_name(format!("unload-{}", unsafe { GetCurrentProcessId() }));
        let _ = std::fs::remove_file(&unload_file);
        let mut vm = None;
        for _ in 0..60 {
            vm = find_vm();
            if vm.is_some() {
                break;
            }
            std::thread::sleep(std::time::Duration::from_millis(500));
        }
        match vm {
            Some(vm) => boot::run(vm, paths, || {
                let hit = unload_file.exists();
                if hit {
                    let _ = std::fs::remove_file(&unload_file);
                }
                hit
            }),
            None => {
                log::log("no JVM in this process");
                boot::status(&paths, "failed: no Java in this game");
            }
        }
    }

    /// Loaded with the game (-agentpath:...\\prism_agent-<build>.dll).
    #[no_mangle]
    #[allow(non_snake_case)]
    pub extern "system" fn Agent_OnLoad(vm: *mut JavaVM, _options: *const std::ffi::c_char, _reserved: *mut c_void) -> jint {
        std::panic::catch_unwind(|| launch::on_load(vm, paths_from_dll(&own_path()))).unwrap_or(0)
    }

    #[no_mangle]
    #[allow(non_snake_case)]
    pub extern "system" fn DllMain(module: HMODULE, reason: u32, _: *mut c_void) -> BOOL {
        if reason == DLL_PROCESS_ATTACH {
            unsafe {
                SELF = module;
                DisableThreadLibraryCalls(module);
                let h = CreateThread(null_mut(), 0, Some(agent_thread), null_mut(), 0, null_mut());
                if !h.is_null() {
                    windows_sys::Win32::Foundation::CloseHandle(h);
                }
            }
        }
        TRUE
    }
}

/// The "<prism folder>|<core jar>" options of the JVMTI entries on other systems.
#[cfg(not(windows))]
fn paths_from_options(options: *const std::ffi::c_char) -> boot::Paths {
    let opts = if options.is_null() {
        String::new()
    } else {
        unsafe { std::ffi::CStr::from_ptr(options) }
            .to_string_lossy()
            .into_owned()
    };
    let mut parts = opts.splitn(2, '|');
    let home = PathBuf::from(parts.next().unwrap_or("."));
    let core_jar = parts
        .next()
        .map(PathBuf::from)
        .unwrap_or_else(|| home.join("bin").join("prism-core.jar"));
    boot::Paths { home, core_jar }
}

/// JVMTI entry for starting with the game (-agentpath:libprism_agent.so=<folder>|<jar>; the tests).
#[cfg(not(windows))]
#[no_mangle]
#[allow(non_snake_case)]
#[allow(clippy::not_unsafe_ptr_arg_deref)]
pub extern "system" fn Agent_OnLoad(
    vm: *mut jni_sys::JavaVM,
    options: *const std::ffi::c_char,
    _reserved: *mut std::ffi::c_void,
) -> jni_sys::jint {
    std::panic::catch_unwind(|| launch::on_load(vm, paths_from_options(options))).unwrap_or(0)
}

/// JVMTI entry for loading the agent with the attach API (used by the tests on Linux).
#[cfg(not(windows))]
#[no_mangle]
#[allow(non_snake_case)]
// called by the JVM, which passes a valid C string or null
#[allow(clippy::not_unsafe_ptr_arg_deref)]
pub extern "system" fn Agent_OnAttach(
    vm: *mut jni_sys::JavaVM,
    options: *const std::ffi::c_char,
    _reserved: *mut std::ffi::c_void,
) -> jni_sys::jint {
    let boot::Paths { home, core_jar } = paths_from_options(options);
    log::open(&home.join("logs"));
    log::log("Prism agent loaded (attach)");
    let vm_addr = vm as usize;
    let unload_file = home
        .join("bin")
        .join(format!("unload-{}", std::process::id()));
    let _ = std::fs::remove_file(&unload_file);
    std::thread::spawn(move || {
        let unload = || {
            let hit = unload_file.exists();
            if hit {
                let _ = std::fs::remove_file(&unload_file);
            }
            hit
        };
        let run = || boot::run(vm_addr as *mut jni_sys::JavaVM, boot::Paths { home, core_jar }, unload);
        if std::panic::catch_unwind(std::panic::AssertUnwindSafe(run)).is_err() {
            log::log("agent thread panicked");
        }
    });
    0
}
