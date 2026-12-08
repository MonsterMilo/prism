//! Starting a launcher (Lunar Client, Badlion Client) with Prism loaded when the game starts,
//! instead of injecting it into a running game. Useful when a client doesn't take injected hooks
//! (Badlion) or Windows blocks injecting.
//!
//! The launcher gets JAVA_TOOL_OPTIONS=-agentpath:<agent dll>, which every Java it starts reads,
//! so the game's Java loads the agent itself before Minecraft's classes (see the agent's launch.rs).

use std::path::{Path, PathBuf};

pub struct Launcher {
    pub name: &'static str,
    pub exe: PathBuf,
}

/// The launchers installed in their usual places.
pub fn find() -> Vec<Launcher> {
    let env = |k: &str| std::env::var_os(k).map(PathBuf::from);
    let mut out = Vec::new();
    let lunar = env("LOCALAPPDATA").map(|d| d.join("Programs").join("Lunar Client").join("Lunar Client.exe"));
    if let Some(p) = lunar.filter(|p| p.is_file()) {
        out.push(Launcher { name: "Lunar Client", exe: p });
    }
    let badlion = [env("LOCALAPPDATA").map(|d| d.join("Programs")), env("ProgramFiles"), env("ProgramFiles(x86)")]
        .into_iter()
        .flatten()
        .map(|d| d.join("Badlion Client").join("Badlion Client.exe"))
        .find(|p| p.is_file());
    if let Some(p) = badlion {
        out.push(Launcher { name: "Badlion Client", exe: p });
    }
    out
}

/// JAVA_TOOL_OPTIONS with the agent added to whatever was there.
pub fn tool_options(existing: Option<&str>, dll: &Path) -> String {
    let path = dll.to_string_lossy();
    let agent = if path.contains(' ') { format!("\"-agentpath:{path}\"") } else { format!("-agentpath:{path}") };
    match existing.map(str::trim).filter(|s| !s.is_empty()) {
        // a Prism agent from before (this app started the launcher that started us): replace it
        Some(old) => {
            let kept: Vec<&str> = old.split_whitespace().filter(|p| !p.contains("prism_agent")).collect();
            if kept.is_empty() { agent } else { format!("{} {agent}", kept.join(" ")) }
        }
        None => agent,
    }
}

/// The build a launcher was started with: its files are kept, since that launcher can start
/// another game with them later.
pub fn launch_build(bin: &Path) -> Option<String> {
    std::fs::read_to_string(bin.join("launch-build")).ok().map(|s| s.trim().to_string()).filter(|s| !s.is_empty())
}

/// Starts the launcher with Prism. It must not be running already: it would keep its old settings.
pub fn start(l: &Launcher, dll: &Path, bin: &Path, build: &str) -> Result<(), String> {
    if prism_inject::running(&l.exe) {
        return Err(format!("Close {} first (also from the tray), then press Start again", l.name));
    }
    let dll = ansi_path(dll)
        .ok_or("Start with Prism doesn't work with this Windows user name. Use Inject instead.")?;
    std::fs::write(bin.join("launch-build"), build).map_err(|e| format!("Couldn't save: {e}"))?;
    let opts = tool_options(std::env::var("JAVA_TOOL_OPTIONS").ok().as_deref(), &dll);
    let mut cmd = std::process::Command::new(&l.exe);
    cmd.env("JAVA_TOOL_OPTIONS", opts);
    if let Some(dir) = l.exe.parent() {
        cmd.current_dir(dir);
    }
    cmd.spawn().map(|_| ()).map_err(|e| format!("Couldn't start {}: {e}", l.name))
}

/// The DLL's path as the game's Java can read it: Java reads JAVA_TOOL_OPTIONS in the ANSI code
/// page, and an -agentpath it can't open stops the game from starting. A path with characters outside
/// that code page goes by its short (8.3) name; None when there's none.
#[cfg(windows)]
fn ansi_path(dll: &Path) -> Option<PathBuf> {
    use std::os::windows::ffi::{OsStrExt, OsStringExt};
    use windows_sys::Win32::Globalization::{GetACP, WideCharToMultiByte, CP_ACP, CP_UTF8, WC_NO_BEST_FIT_CHARS};
    use windows_sys::Win32::Storage::FileSystem::GetShortPathNameW;

    fn fits(p: &Path) -> bool {
        if p.to_string_lossy().is_ascii() || unsafe { GetACP() } == CP_UTF8 {
            return true;
        }
        let wide: Vec<u16> = p.as_os_str().encode_wide().collect();
        let mut lossy = 0;
        let n = unsafe {
            WideCharToMultiByte(
                CP_ACP,
                WC_NO_BEST_FIT_CHARS,
                wide.as_ptr(),
                wide.len() as i32,
                std::ptr::null_mut(),
                0,
                std::ptr::null(),
                &mut lossy,
            )
        };
        n > 0 && lossy == 0
    }

    if fits(dll) {
        return Some(dll.to_path_buf());
    }
    let wide: Vec<u16> = dll.as_os_str().encode_wide().chain(Some(0)).collect();
    let need = unsafe { GetShortPathNameW(wide.as_ptr(), std::ptr::null_mut(), 0) };
    if need == 0 {
        return None;
    }
    let mut buf = vec![0u16; need as usize];
    let n = unsafe { GetShortPathNameW(wide.as_ptr(), buf.as_mut_ptr(), need) };
    if n == 0 || n >= need {
        return None;
    }
    buf.truncate(n as usize);
    let short = PathBuf::from(std::ffi::OsString::from_wide(&buf));
    fits(&short).then_some(short)
}

#[cfg(not(windows))]
fn ansi_path(dll: &Path) -> Option<PathBuf> {
    Some(dll.to_path_buf())
}

#[cfg(test)]
mod tests {
    use std::path::Path;

    #[test]
    fn tool_options() {
        let dll = Path::new(r"C:\Users\a\AppData\Roaming\Prism\bin\prism_agent-0123.dll");
        assert_eq!(super::tool_options(None, dll), r"-agentpath:C:\Users\a\AppData\Roaming\Prism\bin\prism_agent-0123.dll");
        assert_eq!(
            super::tool_options(Some("-Xmx1G"), dll),
            r"-Xmx1G -agentpath:C:\Users\a\AppData\Roaming\Prism\bin\prism_agent-0123.dll"
        );
        assert_eq!(
            super::tool_options(Some(r"-agentpath:C:\old\prism_agent-9.dll"), dll),
            r"-agentpath:C:\Users\a\AppData\Roaming\Prism\bin\prism_agent-0123.dll"
        );
        let spaced = Path::new(r"C:\Users\A B\AppData\Roaming\Prism\bin\prism_agent-0123.dll");
        assert_eq!(super::tool_options(None, spaced), r#""-agentpath:C:\Users\A B\AppData\Roaming\Prism\bin\prism_agent-0123.dll""#);
    }
}
