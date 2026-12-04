//! Finding games and loading the agent DLL into them.
//!
//! Injection is the classic, documented way: allocate the DLL path in the game process,
//! then start a thread there at LoadLibraryW. The agent does the rest from DllMain.

use std::path::Path;

/// What `inject` returns when the game hasn't finished loading the DLL in time (an antivirus scan,
/// say). The load still finishes on its own, so the game must not be injected again meanwhile.
pub const STILL_LOADING: &str = "the game is still loading Prism; check again in a moment";

#[derive(Clone, Debug)]
pub struct GameProcess {
    pub pid: u32,
    /// Window title, e.g. "Lunar Client 1.8.9 (...)".
    pub title: String,
    /// True when a prism_agent DLL is loaded in it.
    pub injected: bool,
    /// The build of the loaded agent (from its file name, prism_agent-<build>.dll), if known.
    pub build: Option<String>,
    /// Full path of the process's program (e.g. Lunar's javaw.exe), if readable.
    pub exe: Option<String>,
    /// Why Prism can't go into this game (32-bit Java, runs as administrator), shown instead of Inject.
    pub problem: Option<String>,
}

/// The build in an agent DLL's file name: "prism_agent-0123abcd4567.dll" -> "0123abcd4567".
pub fn agent_build(module: &str) -> Option<String> {
    let b = module.strip_prefix("prism_agent-")?.strip_suffix(".dll")?;
    (!b.is_empty() && b.chars().all(|c| c.is_ascii_hexdigit())).then(|| b.to_lowercase())
}

impl GameProcess {
    /// A 1.8.9 client (what auto-inject targets): Lunar ("Lunar Client 1.8.9 (...)"), or vanilla
    /// and Forge ("Minecraft 1.8.9").
    pub fn is_189(&self) -> bool {
        let t = self.title.to_lowercase();
        (t.starts_with("lunar client") && t.contains("1.8.9")) || t.starts_with("minecraft 1.8.9")
    }
}

#[cfg(windows)]
mod win;
#[cfg(windows)]
pub use win::{inject, list_games, running};

/// Whether a program (by its full path) is running.
#[cfg(not(windows))]
pub fn running(_exe: &Path) -> bool {
    false
}

#[cfg(not(windows))]
pub fn list_games() -> Vec<GameProcess> {
    Vec::new()
}

#[cfg(not(windows))]
pub fn inject(_pid: u32, _dll: &Path) -> Result<(), String> {
    Err("injection is only supported on Windows".into())
}

/// Asks the agent in `pid` to unload (it polls for this file next to its core jar).
pub fn request_unload(bin_dir: &Path, pid: u32) -> std::io::Result<()> {
    std::fs::write(bin_dir.join(format!("unload-{pid}")), b"")
}

#[cfg(test)]
mod tests {
    #[test]
    fn is_189() {
        let g = |title: &str| super::GameProcess { pid: 1, title: title.into(), injected: false, build: None, exe: None, problem: None };
        assert!(g("Lunar Client 1.8.9 (v2.18.3-2451)").is_189());
        assert!(g("Minecraft 1.8.9").is_189());
        assert!(!g("Lunar Client 1.21.4").is_189());
        assert!(!g("Minecraft 1.20.1").is_189());
        assert!(!g("Some app 1.8.9").is_189());
        assert!(!g("minecraft-1.8.9-hud - IntelliJ IDEA").is_189());
        assert!(!g("Badlion Minecraft Client v4 (1.8.9)").is_189());
    }

    #[test]
    fn agent_build() {
        assert_eq!(super::agent_build("prism_agent-0123abcd4567.dll").as_deref(), Some("0123abcd4567"));
        assert_eq!(super::agent_build("prism_agent.dll"), None);
        assert_eq!(super::agent_build("prism_agent-.dll"), None);
        assert_eq!(super::agent_build("jvm.dll"), None);
    }
}
