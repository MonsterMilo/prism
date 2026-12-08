//! The small "Report a bug" button: the player's note and the end of each log (and the client report), with their own API
//! keys and Windows user name taken out, go to the Prism website's backend, whose bot DMs them to
//! Prism's maker on Discord. Nothing else is sent.

use serde_json::{json, Value};
use std::path::Path;
use std::time::Duration;

const URL: &str = "https://bedwars-backend.onrender.com/prism/bug-report";
/// The end of each log, at most this many bytes.
const LOG_TAIL: usize = 250 * 1024;
pub const NOTE_MAX: usize = 1000;
const LOGS: [&str; 4] = ["app.log", "agent.log", "prism.log", "client.log"];

/// Sends the report; Err is a sentence for the player.
pub fn send(home: &Path, note: &str) -> Result<(), String> {
    let body = serde_json::to_vec(&body(home, note)).map_err(|e| e.to_string())?;
    // a debug build can point at a local backend; a release always sends to the website's
    let url = match std::env::var("PRISM_REPORT_URL") {
        Ok(u) if cfg!(debug_assertions) => u,
        _ => URL.to_string(),
    };
    // the backend can take most of a minute to wake up
    let resp = crate::update::agent_waiting(Duration::from_secs(60))
        .post(&url)
        .config()
        .http_status_as_error(false)
        .build()
        .header("Content-Type", "application/octet-stream")
        .send(&body[..])
        .map_err(|e| format!("Couldn't reach the website: {}", crate::update::describe(e)))?;
    let status = resp.status().as_u16();
    if (200..300).contains(&status) {
        return Ok(());
    }
    let text = resp.into_body().with_config().limit(64 * 1024).read_to_string().unwrap_or_default();
    let said = serde_json::from_str::<Value>(&text)
        .ok()
        .and_then(|v| v.get("error").and_then(Value::as_str).map(String::from));
    Err(said.unwrap_or_else(|| format!("The website answered {status}. Try again later.")))
}

/// What's sent: the note, Prism's version, the system, and each log's end, cleaned.
fn body(home: &Path, note: &str) -> Value {
    let keys = saved_keys(home);
    // the profile folder can differ from the user name (renamed account, Microsoft account)
    let profile = std::env::var("USERPROFILE").unwrap_or_default();
    let folder = profile.rsplit(['\\', '/']).next().unwrap_or_default().to_string();
    let users = [std::env::var("USERNAME").unwrap_or_default(), folder];
    let mut logs = serde_json::Map::new();
    for name in LOGS {
        let Ok(text) = std::fs::read_to_string(home.join("logs").join(name)) else { continue };
        if !text.is_empty() {
            logs.insert(name.into(), Value::String(scrub(tail(&text, LOG_TAIL), &keys, &users)));
        }
    }
    json!({
        "note": note.chars().take(NOTE_MAX).collect::<String>(),
        "version": env!("CARGO_PKG_VERSION"),
        "system": format!("{} {}", std::env::consts::OS, std::env::consts::ARCH),
        "logs": logs,
    })
}

/// The last `max` bytes of `text`, starting at a line.
fn tail(text: &str, max: usize) -> &str {
    if text.len() <= max {
        return text;
    }
    let mut start = text.len() - max;
    while !text.is_char_boundary(start) {
        start += 1;
    }
    let rest = &text[start..];
    rest.find('\n').map_or(rest, |i| &rest[i + 1..])
}

/// Takes the player's keys and Windows user name out (logs never hold keys, but a report must not
/// be how one leaks if a line ever did). `users`: the user name and the profile folder's name.
fn scrub(text: &str, keys: &[String], users: &[String]) -> String {
    let mut out = text.to_string();
    for k in keys {
        out = out.replace(k.as_str(), "[key]");
    }
    let mut users: Vec<&String> = users.iter().filter(|u| u.len() >= 2).collect();
    users.sort_by_key(|u| std::cmp::Reverse(u.len()));   // "alice" before "al"
    for user in users {
        for sep in ['\\', '/'] {
            out = replace_folder(&out, &format!("{sep}users{sep}{user}"), &format!("{sep}Users{sep}you"));
        }
    }
    out
}

/// Replaces `find` ignoring ASCII case (Windows paths do), only where a whole folder name ends.
fn replace_folder(text: &str, find: &str, with: &str) -> String {
    let lower = text.to_ascii_lowercase();
    let find = find.to_ascii_lowercase();
    let mut out = String::with_capacity(text.len());
    let mut at = 0;
    while let Some(i) = lower[at..].find(&find) {
        let start = at + i;
        let end = start + find.len();
        let whole = text[end..].chars().next().is_none_or(|c| !(c.is_alphanumeric() || matches!(c, '.' | '_' | '-')));
        out.push_str(&text[at..start]);
        out.push_str(if whole { with } else { &text[start..end] });
        at = end;
    }
    out.push_str(&text[at..]);
    out
}

/// The player's saved keys, decrypted only to take them out of the logs (never kept).
fn saved_keys(home: &Path) -> Vec<String> {
    let path = home.join("config").join("prism.sources.json");
    let root: Value = std::fs::read(&path).ok().and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or(Value::Null);
    let Some(keys) = root.get("keys").and_then(Value::as_object) else { return Vec::new() };
    keys.values()
        .filter_map(Value::as_str)
        .filter_map(|v| {
            let bytes = if let Some(b) = v.strip_prefix("dpapi:") {
                crate::secret::crypt(&unbase64(b)?, false)?
            } else {
                unbase64(v.strip_prefix("plain:")?)?
            };
            String::from_utf8(bytes).ok()
        })
        .map(|k| k.trim().to_string())
        .filter(|k| k.len() >= 6) // a short one would blank ordinary words
        .collect()
}

fn unbase64(s: &str) -> Option<Vec<u8>> {
    let mut out = Vec::with_capacity(s.len() / 4 * 3);
    let (mut acc, mut bits) = (0u32, 0);
    for c in s.bytes().filter(|c| !c.is_ascii_whitespace() && *c != b'=') {
        let v = match c {
            b'A'..=b'Z' => c - b'A',
            b'a'..=b'z' => c - b'a' + 26,
            b'0'..=b'9' => c - b'0' + 52,
            b'+' | b'-' => 62,
            b'/' | b'_' => 63,
            _ => return None,
        } as u32;
        acc = acc << 6 | v;
        bits += 6;
        if bits >= 8 {
            bits -= 8;
            out.push((acc >> bits) as u8);
            acc &= (1 << bits) - 1;
        }
    }
    Some(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn keys_and_user_name_are_taken_out() {
        let dir = std::env::temp_dir().join(format!("prism-report-{}", std::process::id()));
        std::fs::create_dir_all(dir.join("config")).unwrap();
        std::fs::create_dir_all(dir.join("logs")).unwrap();
        // "plain:" keys are how the app saves them off Windows
        std::fs::write(dir.join("config").join("prism.sources.json"), r#"{"keys": {"hypixel": "plain:c2VjcmV0LWtleS0xMjM="}}"#).unwrap();
        std::fs::write(dir.join("logs").join("prism.log"), "asked with secret-key-123\nC:\\Users\\steve\\AppData\\Roaming\\Prism\n").unwrap();
        let keys = saved_keys(&dir);
        assert_eq!(keys, vec!["secret-key-123".to_string()]);
        let log = std::fs::read_to_string(dir.join("logs").join("prism.log")).unwrap();
        let clean = scrub(&log, &keys, &["steve".into(), String::new()]);
        assert_eq!(clean, "asked with [key]\nC:\\Users\\you\\AppData\\Roaming\\Prism\n");
        // the profile folder's name, in any case, with either slash; a longer name that starts the same stays
        let users = ["Steve".to_string(), "steve.home".to_string()];
        assert_eq!(
            scrub("C:\\USERS\\Steve.Home\\x c:/users/steve/y C:\\Users\\steven\\z", &[], &users),
            "C:\\Users\\you\\x c:/Users/you/y C:\\Users\\steven\\z"
        );
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn tail_starts_at_a_line() {
        assert_eq!(tail("one\ntwo\nthree\n", 8), "three\n");
        assert_eq!(tail("short", 100), "short");
        assert_eq!(tail("ééé\nab", 4), "ab");
    }
}
