use crate::GameProcess;
use std::collections::HashMap;
use std::ffi::c_void;
use std::os::windows::ffi::OsStrExt;
use std::path::Path;
use std::ptr::null_mut;
use windows_sys::Win32::Foundation::{
    CloseHandle, BOOL, HANDLE, HMODULE, HWND, LPARAM, TRUE, WAIT_OBJECT_0,
};
use windows_sys::Win32::System::Diagnostics::Debug::WriteProcessMemory;
use windows_sys::Win32::System::LibraryLoader::{GetModuleHandleA, GetProcAddress};
use windows_sys::Win32::System::Memory::{
    VirtualAllocEx, VirtualFreeEx, MEM_COMMIT, MEM_RELEASE, MEM_RESERVE, PAGE_READWRITE,
};
use windows_sys::Win32::System::ProcessStatus::{
    EnumProcessModulesEx, GetModuleBaseNameW, LIST_MODULES_ALL,
};
use windows_sys::Win32::System::Threading::{
    CreateRemoteThread, IsWow64Process, OpenProcess, QueryFullProcessImageNameW, WaitForSingleObject,
    PROCESS_CREATE_THREAD, PROCESS_NAME_WIN32, PROCESS_QUERY_INFORMATION, PROCESS_QUERY_LIMITED_INFORMATION,
    PROCESS_VM_OPERATION, PROCESS_VM_READ, PROCESS_VM_WRITE,
};
use windows_sys::Win32::UI::WindowsAndMessaging::{
    EnumWindows, GetWindowTextLengthW, GetWindowTextW, GetWindowThreadProcessId, IsWindowVisible,
};

struct Handle(HANDLE);
impl Drop for Handle {
    fn drop(&mut self) {
        unsafe { CloseHandle(self.0) };
    }
}

fn open(pid: u32, access: u32) -> Option<Handle> {
    let h = unsafe { OpenProcess(access, 0, pid) };
    (!h.is_null()).then(|| Handle(h))
}

/// Lower-case names of the modules loaded in a process.
fn modules(pid: u32) -> Vec<String> {
    let Some(p) = open(pid, PROCESS_QUERY_INFORMATION | PROCESS_VM_READ) else {
        return Vec::new();
    };
    let mut mods: Vec<HMODULE> = vec![null_mut(); 1024];
    let mut needed = 0u32;
    let size = (mods.len() * std::mem::size_of::<HMODULE>()) as u32;
    if unsafe { EnumProcessModulesEx(p.0, mods.as_mut_ptr(), size, &mut needed, LIST_MODULES_ALL) }
        == 0
    {
        return Vec::new();
    }
    let n = (needed as usize / std::mem::size_of::<HMODULE>()).min(mods.len());
    mods[..n]
        .iter()
        .filter_map(|&m| {
            let mut buf = [0u16; 260];
            let len =
                unsafe { GetModuleBaseNameW(p.0, m, buf.as_mut_ptr(), buf.len() as u32) } as usize;
            (len > 0).then(|| String::from_utf16_lossy(&buf[..len]).to_lowercase())
        })
        .collect()
}

unsafe extern "system" fn collect_window(hwnd: HWND, lparam: LPARAM) -> BOOL {
    let out = &mut *(lparam as *mut HashMap<u32, String>);
    if IsWindowVisible(hwnd) == 0 {
        return TRUE;
    }
    let len = GetWindowTextLengthW(hwnd);
    if len <= 0 {
        return TRUE;
    }
    let mut buf = vec![0u16; len as usize + 1];
    let n = GetWindowTextW(hwnd, buf.as_mut_ptr(), buf.len() as i32) as usize;
    let mut pid = 0u32;
    GetWindowThreadProcessId(hwnd, &mut pid);
    out.entry(pid)
        .or_insert_with(|| String::from_utf16_lossy(&buf[..n]));
    TRUE
}

/// The full path of a process's program.
fn exe_path(pid: u32) -> Option<String> {
    let p = open(pid, PROCESS_QUERY_LIMITED_INFORMATION)?;
    let mut buf = vec![0u16; 1024];
    let mut len = buf.len() as u32;
    let ok = unsafe { QueryFullProcessImageNameW(p.0, PROCESS_NAME_WIN32, buf.as_mut_ptr(), &mut len) };
    (ok != 0).then(|| String::from_utf16_lossy(&buf[..len as usize]))
}

/// True for a 32-bit process on 64-bit Windows: the 64-bit agent can't load there.
fn is_32_bit(pid: u32) -> bool {
    let Some(p) = open(pid, PROCESS_QUERY_INFORMATION) else {
        return false;
    };
    let mut wow64: BOOL = 0;
    unsafe { IsWow64Process(p.0, &mut wow64) != 0 && wow64 != 0 }
}

fn has_agent(mods: &[String]) -> bool {
    mods.iter().any(|m| m.starts_with("prism_agent"))
}

/// Every 64-bit process with a visible window that has a JVM loaded (Minecraft Java clients).
pub fn list_games() -> Vec<GameProcess> {
    let mut windows: HashMap<u32, String> = HashMap::new();
    unsafe { EnumWindows(Some(collect_window), &mut windows as *mut _ as LPARAM) };
    let mut games: Vec<GameProcess> = windows
        .into_iter()
        .filter_map(|(pid, title)| {
            let mods = modules(pid);
            if !mods.iter().any(|m| m == "jvm.dll") || is_32_bit(pid) {
                return None;
            }
            let injected = has_agent(&mods);
            let build = mods.iter().find_map(|m| crate::agent_build(m));
            Some(GameProcess {
                pid,
                title,
                injected,
                build,
                exe: exe_path(pid),
            })
        })
        .collect();
    games.sort_by_key(|g| g.pid);
    games
}

/// Loads `dll` into process `pid`. Refuses when Prism is already loaded there (loading it twice
/// would leave a DLL nothing can unload) and for 32-bit games.
pub fn inject(pid: u32, dll: &Path) -> Result<(), String> {
    if has_agent(&modules(pid)) {
        return Err("Prism is already loaded in this game".into());
    }
    if is_32_bit(pid) {
        return Err("this game runs on 32-bit Java; Prism needs 64-bit Java".into());
    }
    let wide: Vec<u16> = dll
        .as_os_str()
        .encode_wide()
        .chain(std::iter::once(0))
        .collect();
    let bytes = wide.len() * 2;
    let p = open(
        pid,
        PROCESS_CREATE_THREAD
            | PROCESS_QUERY_INFORMATION
            | PROCESS_VM_OPERATION
            | PROCESS_VM_WRITE
            | PROCESS_VM_READ,
    )
    .ok_or_else(|| {
        format!("can't open process {pid} (try running Prism as the same user as the game)")
    })?;
    unsafe {
        let mem = VirtualAllocEx(
            p.0,
            null_mut(),
            bytes,
            MEM_COMMIT | MEM_RESERVE,
            PAGE_READWRITE,
        );
        if mem.is_null() {
            return Err("VirtualAllocEx failed".into());
        }
        let result = (|| {
            if WriteProcessMemory(p.0, mem, wide.as_ptr() as *const c_void, bytes, null_mut()) == 0
            {
                return Err(Failed("WriteProcessMemory failed".to_string()));
            }
            // kernel32 is mapped at the same address in every process of a boot session
            let k32 = GetModuleHandleA(c"kernel32.dll".as_ptr().cast());
            let load = GetProcAddress(k32, c"LoadLibraryW".as_ptr().cast())
                .ok_or_else(|| Failed("LoadLibraryW not found".to_string()))?;
            let thread = CreateRemoteThread(
                p.0,
                null_mut(),
                0,
                Some(std::mem::transmute::<
                    unsafe extern "system" fn() -> isize,
                    unsafe extern "system" fn(*mut c_void) -> u32,
                >(load)),
                mem,
                0,
                null_mut(),
            );
            if thread.is_null() {
                return Err(Failed("CreateRemoteThread failed".to_string()));
            }
            let t = Handle(thread);
            if WaitForSingleObject(t.0, 15_000) != WAIT_OBJECT_0 {
                // still loading (antivirus scan, loader lock): the game still reads the path, so it
                // must not be freed; the few bytes are left behind
                return Err(StillLoading);
            }
            // the thread's exit code only holds half of the module address, so look for the module
            if !has_agent(&modules(pid)) {
                return Err(Failed(
                    "the game didn't load the DLL (antivirus or missing file?)".to_string(),
                ));
            }
            Ok(())
        })();
        match result {
            Ok(()) => {
                VirtualFreeEx(p.0, mem, 0, MEM_RELEASE);
                Ok(())
            }
            Err(Failed(m)) => {
                VirtualFreeEx(p.0, mem, 0, MEM_RELEASE);
                Err(m)
            }
            Err(StillLoading) => {
                Err("the game is still loading Prism; check again in a moment".to_string())
            }
        }
    }
}

enum InjectError {
    Failed(String),
    StillLoading,
}
use InjectError::{Failed, StillLoading};
