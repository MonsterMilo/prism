//! The agent's own log: logs/agent.log in the Prism folder (the core keeps logs/prism.log).

use std::fs::{File, OpenOptions};
use std::io::Write;
use std::path::Path;
use std::sync::Mutex;

static FILE: Mutex<Option<File>> = Mutex::new(None);

/// Appends, so two games (or an inject after an unload) keep each other's lines; starts over past 1 MB.
pub fn open(logs_dir: &Path) {
    let _ = std::fs::create_dir_all(logs_dir);
    let path = logs_dir.join("agent.log");
    let big = std::fs::metadata(&path).map(|m| m.len() > 1 << 20).unwrap_or(false);
    let mut f = OpenOptions::new()
        .create(true)
        .append(!big)
        .write(true)
        .truncate(big)
        .open(path)
        .ok();
    if let Some(f) = f.as_mut() {
        let _ = f.write_all(b"\n---\n");
    }
    *FILE.lock().unwrap_or_else(|e| e.into_inner()) = f;
}

/// Lets go of the file (before the DLL is unloaded).
pub fn close() {
    if let Ok(mut g) = FILE.lock() {
        *g = None;
    }
}

pub fn log(line: &str) {
    let secs = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0);
    let text = format!(
        "[{:02}:{:02}:{:02} UTC] {line}\n",
        secs / 3600 % 24,
        secs / 60 % 60,
        secs % 60
    );
    if let Ok(mut g) = FILE.lock() {
        if let Some(f) = g.as_mut() {
            let _ = f.write_all(text.as_bytes());
            let _ = f.flush();
        }
    }
    #[cfg(not(windows))]
    eprint!("[prism-agent] {text}");
}
