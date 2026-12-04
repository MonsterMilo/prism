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
    std::fs::write(bin.join("launch-build"), build).map_err(|e| format!("Couldn't save: {e}"))?;
    let opts = tool_options(std::env::var("JAVA_TOOL_OPTIONS").ok().as_deref(), dll);
    let mut cmd = std::process::Command::new(&l.exe);
    cmd.env("JAVA_TOOL_OPTIONS", opts);
    if let Some(dir) = l.exe.parent() {
        cmd.current_dir(dir);
    }
    cmd.spawn().map(|_| ()).map_err(|e| format!("Couldn't start {}: {e}", l.name))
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
