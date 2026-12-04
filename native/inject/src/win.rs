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
use windows_sys::Win32::System::SystemInformation::{IMAGE_FILE_MACHINE_AMD64, IMAGE_FILE_MACHINE_UNKNOWN};
use windows_sys::Win32::System::LibraryLoader::{GetModuleHandleA, GetProcAddress};
use windows_sys::Win32::System::Memory::{
    VirtualAllocEx, VirtualFreeEx, MEM_COMMIT, MEM_RELEASE, MEM_RESERVE, PAGE_READWRITE,
};
use windows_sys::Win32::System::ProcessStatus::{
    EnumProcessModulesEx, EnumProcesses, GetModuleBaseNameW, LIST_MODULES_ALL,
};
use windows_sys::Win32::System::Threading::{
    CreateRemoteThread, IsWow64Process, IsWow64Process2, OpenProcess, QueryFullProcessImageNameW, WaitForSingleObject,
    PROCESS_CREATE_THREAD, PROCESS_NAME_WIN32, PROCESS_QUERY_INFORMATION, PROCESS_QUERY_LIMITED_INFORMATION,
    PROCESS_VM_OPERATION, PROCESS_VM_READ, PROCESS_VM_WRITE,
};
use windows_sys::Win32::Graphics::Gdi::{
    CreateCompatibleDC, DeleteDC, DeleteObject, GetDIBits, GetObjectW, BITMAP, BITMAPINFO, BITMAPINFOHEADER, BI_RGB,
    DIB_RGB_COLORS,
};
use windows_sys::Win32::UI::WindowsAndMessaging::{
    EnumWindows, GetClassLongPtrW, GetIconInfo, GetWindowTextLengthW, GetWindowTextW, GetWindowThreadProcessId,
    IsWindowVisible, SendMessageTimeoutW, GCLP_HICON, HICON, ICONINFO, ICON_BIG, SMTO_ABORTIFHUNG, WM_GETICON,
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

unsafe extern "system" fn find_window(hwnd: HWND, lparam: LPARAM) -> BOOL {
    let (pid, out) = &mut *(lparam as *mut (u32, HWND));
    let mut owner = 0u32;
    GetWindowThreadProcessId(hwnd, &mut owner);
    if owner == *pid && IsWindowVisible(hwnd) != 0 && GetWindowTextLengthW(hwnd) > 0 {
        *out = hwnd;
        return 0;
    }
    TRUE
}

/// A game window's icon (its client's logo: Lunar's, Badlion's, Minecraft's grass block) as RGBA.
pub fn window_icon(pid: u32) -> Option<(usize, usize, Vec<u8>)> {
    let mut found: (u32, HWND) = (pid, null_mut());
    unsafe { EnumWindows(Some(find_window), &mut found as *mut _ as LPARAM) };
    let hwnd = found.1;
    if hwnd.is_null() {
        return None;
    }
    let mut icon: usize = 0;
    // a game that hangs mustn't hang the app: give up after 200 ms
    let ok = unsafe { SendMessageTimeoutW(hwnd, WM_GETICON, ICON_BIG as usize, 0, SMTO_ABORTIFHUNG, 200, &mut icon) };
    if ok == 0 || icon == 0 {
        icon = unsafe { GetClassLongPtrW(hwnd, GCLP_HICON) };
    }
    if icon == 0 {
        return None;
    }
    unsafe { icon_pixels(icon as HICON) }
}

unsafe fn icon_pixels(icon: HICON) -> Option<(usize, usize, Vec<u8>)> {
    let mut info: ICONINFO = std::mem::zeroed();
    if GetIconInfo(icon, &mut info) == 0 {
        return None;
    }
    let free = |info: &ICONINFO| {
        if !info.hbmColor.is_null() {
            DeleteObject(info.hbmColor);
        }
        if !info.hbmMask.is_null() {
            DeleteObject(info.hbmMask);
        }
    };
    if info.hbmColor.is_null() {
        free(&info);
        return None;   // a black and white icon: not worth showing
    }
    let mut bm: BITMAP = std::mem::zeroed();
    if GetObjectW(info.hbmColor, std::mem::size_of::<BITMAP>() as i32, &mut bm as *mut _ as *mut c_void) == 0
        || bm.bmWidth <= 0
        || bm.bmHeight <= 0
        || bm.bmWidth > 512
        || bm.bmHeight > 512
    {
        free(&info);
        return None;
    }
    let (w, h) = (bm.bmWidth as usize, bm.bmHeight as usize);
    let mut bi: BITMAPINFO = std::mem::zeroed();
    bi.bmiHeader = BITMAPINFOHEADER {
        biSize: std::mem::size_of::<BITMAPINFOHEADER>() as u32,
        biWidth: w as i32,
        biHeight: -(h as i32),   // top-down rows
        biPlanes: 1,
        biBitCount: 32,
        biCompression: BI_RGB,
        ..std::mem::zeroed()
    };
    let mut px = vec![0u8; w * h * 4];
    let dc = CreateCompatibleDC(null_mut());
    let rows = GetDIBits(dc, info.hbmColor, 0, h as u32, px.as_mut_ptr() as *mut c_void, &mut bi, DIB_RGB_COLORS);
    DeleteDC(dc);
    free(&info);
    if rows == 0 {
        return None;
    }
    let has_alpha = px.chunks(4).any(|p| p[3] != 0);
    for p in px.chunks_mut(4) {
        p.swap(0, 2);   // BGRA -> RGBA
        if !has_alpha {
            p[3] = 255;
        }
    }
    Some((w, h, px))
}

/// The full path of a process's program.
fn exe_path(pid: u32) -> Option<String> {
    let p = open(pid, PROCESS_QUERY_LIMITED_INFORMATION)?;
    let mut buf = vec![0u16; 1024];
    let mut len = buf.len() as u32;
    let ok = unsafe { QueryFullProcessImageNameW(p.0, PROCESS_NAME_WIN32, buf.as_mut_ptr(), &mut len) };
    (ok != 0).then(|| String::from_utf16_lossy(&buf[..len as usize]))
}

/// True unless the process is a native x64 process: the x64 agent can't load into a 32-bit game
/// (WOW64) or an ARM64 one (Windows on ARM).
fn not_x64(pid: u32) -> bool {
    let Some(p) = open(pid, PROCESS_QUERY_LIMITED_INFORMATION) else {
        return true;
    };
    let mut process: u16 = 0;
    let mut native: u16 = 0;
    if unsafe { IsWow64Process2(p.0, &mut process, &mut native) } == 0 {
        // Windows 10 before 1709: no IsWow64Process2, and no ARM64 either
        let mut wow64: BOOL = 0;
        return unsafe { IsWow64Process(p.0, &mut wow64) != 0 && wow64 != 0 };
    }
    // process is IMAGE_FILE_MACHINE_UNKNOWN unless it runs under WOW64
    process != IMAGE_FILE_MACHINE_UNKNOWN || native != IMAGE_FILE_MACHINE_AMD64
}

/// Java's own launchers: Minecraft clients run in java.exe or javaw.exe. Checked from the program's
/// path (limited access) before a process's modules are read, so other programs are never opened
/// for reading, and a Java IDE (which hosts its JVM in its own exe) is never offered.
/// Whether a program (by its full path, any case) is running.
pub fn running(exe: &Path) -> bool {
    let want = exe.to_string_lossy().to_lowercase();
    let mut pids = vec![0u32; 4096];
    let mut bytes = 0u32;
    if unsafe { EnumProcesses(pids.as_mut_ptr(), (pids.len() * 4) as u32, &mut bytes) } == 0 {
        return false;
    }
    pids.truncate(bytes as usize / 4);
    pids.into_iter().any(|pid| pid != 0 && exe_path(pid).is_some_and(|p| p.to_lowercase() == want))
}

fn is_java(exe: &str) -> bool {
    let name = exe.rsplit(['\\', '/']).next().unwrap_or(exe).to_ascii_lowercase();
    name == "java.exe" || name == "javaw.exe"
}

fn has_agent(mods: &[String]) -> bool {
    mods.iter().any(|m| m.starts_with("prism_agent"))
}

/// Every x64 java/javaw process with a visible window and a JVM loaded (Minecraft Java clients).
pub fn list_games() -> Vec<GameProcess> {
    let mut windows: HashMap<u32, String> = HashMap::new();
    unsafe { EnumWindows(Some(collect_window), &mut windows as *mut _ as LPARAM) };
    let mut games: Vec<GameProcess> = windows
        .into_iter()
        .filter_map(|(pid, title)| {
            let exe = exe_path(pid)?;
            if !is_java(&exe) {
                return None;
            }
            let mods = modules(pid);
            // a 1.8.9 game Prism can't go into is still listed, with the reason
            let looks_189 = || GameProcess { pid, title: title.clone(), injected: false, build: None, exe: None, problem: None }.is_189();
            let problem = if mods.is_empty() {
                if !looks_189() {
                    return None;
                }
                Some("Runs as administrator: run Prism as administrator too".to_string())
            } else if !mods.iter().any(|m| m == "jvm.dll") {
                return None;
            } else if not_x64(pid) {
                if !looks_189() {
                    return None;
                }
                Some("32-bit Java: pick a 64-bit Java in your launcher".to_string())
            } else {
                None
            };
            let injected = has_agent(&mods);
            let build = mods.iter().find_map(|m| crate::agent_build(m));
            Some(GameProcess {
                pid,
                title,
                injected,
                build,
                exe: Some(exe),
                problem,
            })
        })
        .collect();
    games.sort_by_key(|g| g.pid);
    games
}

/// Loads `dll` into process `pid`. Refuses when Prism is already loaded there (loading it twice
/// would leave a DLL nothing can unload) and for 32-bit games.
pub fn inject(pid: u32, dll: &Path) -> Result<(), String> {
    // checked again here: the pid comes from a list a few seconds old, and a game that closed since
    // could have handed its pid to another program
    if !exe_path(pid).is_some_and(|e| is_java(&e)) {
        return Err("that game isn't running any more".into());
    }
    let mods = modules(pid);
    if !mods.iter().any(|m| m == "jvm.dll") {
        return Err("that game isn't running any more".into());
    }
    if has_agent(&mods) {
        return Err("Prism is already loaded in this game".into());
    }
    if not_x64(pid) {
        return Err("this game doesn't run on 64-bit (x64) Java, which Prism needs".into());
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
        "can't open the game (if it runs as administrator, run Prism as administrator too)".to_string()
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
                if exe_path(pid).is_none() {
                    return Err(Failed("the game closed".to_string()));
                }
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
            Err(StillLoading) => Err(crate::STILL_LOADING.to_string()),
        }
    }
}

enum InjectError {
    Failed(String),
    StillLoading,
}
use InjectError::{Failed, StillLoading};
