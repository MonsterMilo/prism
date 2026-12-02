//! Updates: finds the newest GitHub Release of Prism, downloads its Prism.exe, checks it and swaps
//! it in for the running exe. The agent and core are inside the exe, so one file updates all three.
//!
//! A release is trusted only as far as GitHub is: the download must come from this project's
//! releases and match the SHA-256 published next to it (which catches a broken download, not a
//! hostile GitHub). Code signing will add a real signature check.

use sha2::{Digest, Sha256};
use std::ffi::OsString;
use std::fs;
use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::Duration;

pub const REPO: &str = "MonsterMilo/prism";
const EXE_ASSET: &str = "Prism.exe";
const SHA_ASSET: &str = "Prism.exe.sha256";
/// A Prism.exe is a few MB; anything this big is not one.
const MAX_EXE: u64 = 200 << 20;

/// Where releases are read from (a local test server in the tests).
pub struct Source {
    /// the "latest release" API URL
    pub api: String,
    /// download URLs must start with this
    pub downloads: String,
}

impl Source {
    pub fn github() -> Source {
        Source {
            api: format!("https://api.github.com/repos/{REPO}/releases/latest"),
            downloads: format!("https://github.com/{REPO}/releases/download/"),
        }
    }
}

#[derive(Clone, Debug, PartialEq)]
pub struct Release {
    /// "0.11.1"
    pub version: String,
    /// the release notes, as "- " lines
    pub notes: String,
    exe_url: String,
    /// bytes
    pub exe_size: u64,
    sha_url: String,
}

/// "0.11.1" or "v0.11.1"; None for anything else, pre-releases ("0.12.0-beta") included.
pub fn parse_version(s: &str) -> Option<(u32, u32, u32)> {
    let s = s.trim().strip_prefix('v').unwrap_or(s.trim());
    let mut it = s.split('.');
    let v = (
        it.next()?.parse().ok()?,
        it.next()?.parse().ok()?,
        it.next()?.parse().ok()?,
    );
    it.next().is_none().then_some(v)
}

fn agent() -> ureq::Agent {
    agent_waiting(Duration::from_secs(30))
}

/// An HTTPS client that waits up to `wait` for each read (the website's backend can take most of
/// a minute to wake up).
pub(crate) fn agent_waiting(wait: Duration) -> ureq::Agent {
    let tls = ureq::tls::TlsConfig::builder()
        // the Windows certificate store, like a browser (antivirus HTTPS scanning keeps working)
        .root_certs(ureq::tls::RootCerts::PlatformVerifier)
        .build();
    ureq::Agent::config_builder()
        .user_agent(format!("Prism/{}", env!("CARGO_PKG_VERSION")))
        // https only, so no redirect can go to plain http (the tests serve over http locally)
        .https_only(!cfg!(test))
        .timeout_connect(Some(Duration::from_secs(15)))
        .timeout_per_read(Some(wait))
        .tls_config(tls)
        .build()
        .into()
}

fn get(url: &str) -> Result<ureq::http::Response<ureq::Body>, ureq::Error> {
    agent().get(url).header("Accept", "application/vnd.github+json").call()
}

pub(crate) fn describe(e: ureq::Error) -> String {
    match e {
        ureq::Error::StatusCode(code) => format!("the server answered {code}"),
        e => e.to_string(),
    }
}

/// The newest release, if it's newer than `current`. None when there's nothing newer (or no
/// release at all yet).
pub fn check(src: &Source, current: &str) -> Result<Option<Release>, String> {
    let resp = match get(&src.api) {
        Ok(r) => r,
        // no release published yet
        Err(ureq::Error::StatusCode(404)) => return Ok(None),
        Err(e) => return Err(format!("can't check for updates: {}", describe(e))),
    };
    let text = resp
        .into_body()
        .with_config()
        .limit(1 << 20)
        .read_to_string()
        .map_err(|e| format!("can't check for updates: {e}"))?;
    let json: serde_json::Value =
        serde_json::from_str(&text).map_err(|e| format!("can't read the release: {e}"))?;
    release_from_json(&json, src, current)
}

/// Reads GitHub's release JSON. Drafts, pre-releases and releases without both files are skipped.
pub fn release_from_json(
    json: &serde_json::Value,
    src: &Source,
    current: &str,
) -> Result<Option<Release>, String> {
    if json["draft"].as_bool() == Some(true) || json["prerelease"].as_bool() == Some(true) {
        return Ok(None);
    }
    let tag = json["tag_name"].as_str().unwrap_or_default();
    let (Some(new), Some(cur)) = (parse_version(tag), parse_version(current)) else {
        return Ok(None);
    };
    if new <= cur {
        return Ok(None);
    }
    let asset = |name: &str| {
        json["assets"]
            .as_array()
            .into_iter()
            .flatten()
            .find(|a| a["name"].as_str() == Some(name))
    };
    let (Some(exe), Some(sha)) = (asset(EXE_ASSET), asset(SHA_ASSET)) else {
        return Ok(None);
    };
    let url = |a: &serde_json::Value| -> Result<String, String> {
        let u = a["browser_download_url"].as_str().unwrap_or_default();
        if u.starts_with(&src.downloads) && !u.contains("..") {
            Ok(u.to_string())
        } else {
            Err(format!("the release points somewhere else ({u})"))
        }
    };
    let notes = json["body"].as_str().unwrap_or_default().replace("\r\n", "\n");
    Ok(Some(Release {
        version: format!("{}.{}.{}", new.0, new.1, new.2),
        notes: notes.trim().to_string(),
        exe_url: url(exe)?,
        exe_size: exe["size"].as_u64().unwrap_or(0),
        sha_url: url(sha)?,
    }))
}

/// `path` with `suffix` added to its file name.
pub fn sibling(path: &Path, suffix: &str) -> PathBuf {
    let mut s: OsString = path.as_os_str().to_owned();
    s.push(suffix);
    PathBuf::from(s)
}

pub(crate) fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

/// Downloads the release's exe next to `exe` (as `<exe>.download`) and checks it. `progress` is
/// set to the bytes downloaded so far. Returns the downloaded file.
pub fn download(rel: &Release, exe: &Path, progress: &AtomicU64) -> Result<PathBuf, String> {
    let sha_text = get(&rel.sha_url)
        .map_err(|e| format!("can't download the checksum: {}", describe(e)))?
        .into_body()
        .with_config()
        .limit(4096)
        .read_to_string()
        .map_err(|e| format!("can't download the checksum: {e}"))?;
    let want = sha_text.split_whitespace().next().unwrap_or_default().to_lowercase();
    if want.len() != 64 || !want.chars().all(|c| c.is_ascii_hexdigit()) {
        return Err("the release's checksum file is broken".into());
    }

    let resp = get(&rel.exe_url).map_err(|e| format!("download failed: {}", describe(e)))?;
    let mut body = resp.into_body().into_reader().take(MAX_EXE + 1);
    let path = sibling(exe, ".download");
    let mut out = fs::File::create(&path)
        .map_err(|e| format!("can't write next to Prism.exe ({e}); move it to a folder you own"))?;
    let result = (|| {
        let mut hash = Sha256::new();
        let mut buf = vec![0u8; 64 * 1024];
        let mut total = 0u64;
        let mut head: Vec<u8> = Vec::with_capacity(2);
        loop {
            let n = body.read(&mut buf).map_err(|e| format!("download failed: {e}"))?;
            if n == 0 {
                break;
            }
            if head.len() < 2 {
                head.extend(buf[..n].iter().take(2 - head.len()));
            }
            hash.update(&buf[..n]);
            out.write_all(&buf[..n]).map_err(|e| format!("can't save the download: {e}"))?;
            total += n as u64;
            progress.store(total, Ordering::Relaxed);
        }
        out.sync_all().map_err(|e| format!("can't save the download: {e}"))?;
        if total > MAX_EXE || (rel.exe_size > 0 && total != rel.exe_size) {
            return Err("the download is incomplete".to_string());
        }
        if head.as_slice() != b"MZ" {
            return Err("the download isn't a Windows program".to_string());
        }
        if hex(&hash.finalize()) != want {
            return Err("the download doesn't match its checksum".to_string());
        }
        Ok(())
    })();
    drop(out);
    match result {
        Ok(()) => Ok(path),
        Err(e) => {
            let _ = fs::remove_file(&path);
            Err(e)
        }
    }
}

/// Puts `new` where `exe` is. The running exe can't be overwritten on Windows, but it can be
/// renamed: it becomes `<exe>.old`, which the next start removes.
pub fn swap(exe: &Path, new: &Path) -> Result<(), String> {
    let old = sibling(exe, ".old");
    let _ = fs::remove_file(&old);
    rename_patiently(exe, &old).map_err(|e| format!("can't replace Prism.exe: {e}"))?;
    if let Err(e) = rename_patiently(new, exe) {
        let _ = rename_patiently(&old, exe);
        return Err(format!("can't replace Prism.exe: {e}"));
    }
    Ok(())
}

/// Undoes `swap` when the new exe won't start (an antivirus took it, say): the old one goes back.
pub fn roll_back(exe: &Path) -> Result<(), String> {
    let old = sibling(exe, ".old");
    if exe.exists() {
        rename_patiently(exe, &sibling(exe, ".failed")).map_err(|e| e.to_string())?;
    }
    rename_patiently(&old, exe).map_err(|e| e.to_string())
}

/// A rename that waits out an antivirus or the indexer holding the file for a moment (Windows
/// refuses to rename a file someone has open).
fn rename_patiently(from: &Path, to: &Path) -> std::io::Result<()> {
    let mut wait = Duration::from_millis(100);
    for _ in 0..6 {
        match fs::rename(from, to) {
            Err(e) if e.kind() != std::io::ErrorKind::NotFound => {
                std::thread::sleep(wait);
                wait *= 2;
            }
            r => return r,
        }
    }
    fs::rename(from, to)
}

/// Removes what an update leaves behind. The old exe may still be closing, so this keeps trying
/// for a few seconds (on a background thread).
pub fn clean_up(exe: PathBuf) {
    std::thread::spawn(move || {
        let _ = fs::remove_file(sibling(&exe, ".download"));
        let _ = fs::remove_file(sibling(&exe, ".failed"));
        let old = sibling(&exe, ".old");
        for _ in 0..20 {
            if !old.exists() || fs::remove_file(&old).is_ok() {
                return;
            }
            std::thread::sleep(Duration::from_millis(500));
        }
    });
}

// ------------------------------------------------------------------ what's new

fn whats_new_file(home: &Path) -> PathBuf {
    home.join("whats-new.txt")
}

/// Saved before restarting into `version`, shown once by that version.
pub fn save_whats_new(home: &Path, version: &str, notes: &str) {
    let _ = fs::write(whats_new_file(home), format!("{version}\n{notes}\n"));
}

/// The notes saved for this version, if any.
pub fn whats_new(home: &Path) -> Option<String> {
    let text = fs::read_to_string(whats_new_file(home)).ok()?;
    let (version, notes) = text.split_once('\n')?;
    if version.trim() != env!("CARGO_PKG_VERSION") {
        // left over from another version
        let _ = fs::remove_file(whats_new_file(home));
        return None;
    }
    Some(notes.trim().to_string())
}

pub fn dismiss_whats_new(home: &Path) {
    let _ = fs::remove_file(whats_new_file(home));
}

/// The release notes as plain lines: headings and blank lines dropped, "- " and "* " removed.
pub fn note_lines(notes: &str) -> Vec<String> {
    notes
        .lines()
        .map(str::trim)
        .filter(|l| !l.is_empty() && !l.starts_with('#'))
        .map(|l| {
            l.strip_prefix("- ")
                .or_else(|| l.strip_prefix("* "))
                .unwrap_or(l)
                .replace('`', "")
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;
    use std::io::BufRead;
    use std::net::TcpListener;

    fn src(base: &str) -> Source {
        Source {
            api: format!("{base}/api/latest"),
            downloads: format!("{base}/dl/"),
        }
    }

    fn release_json(base: &str, tag: &str, exe_size: usize) -> serde_json::Value {
        json!({
            "tag_name": tag, "draft": false, "prerelease": false,
            "body": "## What's new\r\n- Faster `menu`\r\n- Fixes\r\n",
            "assets": [
                {"name": "prism-api.jar", "browser_download_url": format!("{base}/dl/v/prism-api.jar"), "size": 10},
                {"name": "Prism.exe", "browser_download_url": format!("{base}/dl/v/Prism.exe"), "size": exe_size},
                {"name": "Prism.exe.sha256", "browser_download_url": format!("{base}/dl/v/Prism.exe.sha256"), "size": 80},
            ]
        })
    }

    #[test]
    fn versions() {
        assert_eq!(parse_version("v0.11.1"), Some((0, 11, 1)));
        assert_eq!(parse_version("0.11.10"), Some((0, 11, 10)));
        assert_eq!(parse_version("0.12.0-beta"), None);
        assert_eq!(parse_version("0.12"), None);
        assert_eq!(parse_version("0.12.0.1"), None);
        assert!(parse_version("0.11.10") > parse_version("0.11.9"));
    }

    #[test]
    fn reads_releases() {
        let s = src("https://h");
        let r = release_from_json(&release_json("https://h", "v0.11.1", 5), &s, "0.11.0")
            .unwrap()
            .unwrap();
        assert_eq!(r.version, "0.11.1");
        assert_eq!(r.exe_url, "https://h/dl/v/Prism.exe");
        assert_eq!(r.exe_size, 5);
        assert_eq!(note_lines(&r.notes), ["Faster menu", "Fixes"]);
        // same, older, pre-release, draft: nothing to do
        for (tag, cur) in [("v0.11.1", "0.11.1"), ("v0.11.0", "0.11.1"), ("v0.12.0-rc1", "0.11.1")] {
            assert_eq!(release_from_json(&release_json("https://h", tag, 5), &s, cur), Ok(None));
        }
        let mut pre = release_json("https://h", "v0.12.0", 5);
        pre["prerelease"] = json!(true);
        assert_eq!(release_from_json(&pre, &s, "0.11.0"), Ok(None));
        // a download from anywhere else is refused
        let elsewhere = release_json("https://evil", "v0.12.0", 5);
        assert!(release_from_json(&elsewhere, &s, "0.11.0").is_err());
        // no exe in the release: nothing to do
        let mut none = release_json("https://h", "v0.12.0", 5);
        none["assets"] = json!([]);
        assert_eq!(release_from_json(&none, &s, "0.11.0"), Ok(None));
    }

    /// A tiny HTTP server answering each path with a fixed body (one request per connection).
    fn serve(routes: Vec<(String, u16, Vec<u8>)>) -> String {
        serve_dynamic(|_| routes)
    }

    fn temp_dir(name: &str) -> PathBuf {
        let d = std::env::temp_dir().join(format!("prism-update-{name}-{}", std::process::id()));
        let _ = fs::remove_dir_all(&d);
        fs::create_dir_all(&d).unwrap();
        d
    }

    #[test]
    fn checks_downloads_and_swaps() {
        let exe_bytes: Vec<u8> = b"MZ new prism".iter().copied().chain(vec![7u8; 200_000]).collect();
        let sha = hex(&Sha256::digest(&exe_bytes));
        let base = serve_dynamic(move |base| {
            vec![
                ("/api/latest".into(), 200, release_json(base, "v9.0.0", exe_bytes.len()).to_string().into_bytes()),
                ("/dl/v/Prism.exe".into(), 200, exe_bytes.clone()),
                ("/dl/v/Prism.exe.sha256".into(), 200, format!("{sha}  Prism.exe\n").into_bytes()),
            ]
        });
        let s = src(&base);
        let rel = check(&s, "0.11.0").unwrap().expect("an update");
        assert_eq!(rel.version, "9.0.0");

        let dir = temp_dir("ok");
        let exe = dir.join("Prism.exe");
        fs::write(&exe, b"MZ old prism").unwrap();
        let progress = AtomicU64::new(0);
        let new = download(&rel, &exe, &progress).unwrap();
        assert_eq!(progress.load(Ordering::Relaxed), 200_012);
        swap(&exe, &new).unwrap();
        assert!(fs::read(&exe).unwrap().starts_with(b"MZ new prism"));
        assert_eq!(fs::read(sibling(&exe, ".old")).unwrap(), b"MZ old prism");
        assert!(!new.exists());
        clean_up(exe.clone());
        for _ in 0..50 {
            if !sibling(&exe, ".old").exists() {
                break;
            }
            std::thread::sleep(Duration::from_millis(20));
        }
        assert!(!sibling(&exe, ".old").exists());
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn refuses_bad_downloads() {
        let good: Vec<u8> = b"MZ prism".to_vec();
        let good_sha = hex(&Sha256::digest(&good));
        let cases: Vec<(&str, Vec<u8>, String, usize)> = vec![
            ("checksum", good.clone(), "0".repeat(64), good.len()),
            ("broken-checksum-file", good.clone(), "nope".into(), good.len()),
            ("not-exe", b"<html>".to_vec(), hex(&Sha256::digest(b"<html>")), 6),
            ("short", good.clone(), good_sha.clone(), good.len() + 5),
        ];
        for (name, body, sha, size) in cases {
            let base = serve_dynamic(move |base| {
                vec![
                    ("/api/latest".into(), 200, release_json(base, "v9.0.0", size).to_string().into_bytes()),
                    ("/dl/v/Prism.exe".into(), 200, body.clone()),
                    ("/dl/v/Prism.exe.sha256".into(), 200, sha.clone().into_bytes()),
                ]
            });
            let rel = check(&src(&base), "0.11.0").unwrap().unwrap();
            let dir = temp_dir(name);
            let exe = dir.join("Prism.exe");
            fs::write(&exe, b"MZ old").unwrap();
            let err = download(&rel, &exe, &AtomicU64::new(0)).expect_err(name);
            assert!(!err.is_empty());
            assert!(!sibling(&exe, ".download").exists(), "{name}: download left behind");
            assert_eq!(fs::read(&exe).unwrap(), b"MZ old");
            let _ = fs::remove_dir_all(&dir);
        }
    }

    /// CI runs this on Windows: TLS with the system's certificates, and GitHub's real JSON.
    #[test]
    #[ignore = "needs the internet"]
    fn live_github() {
        let r = check(&Source::github(), "0.0.1");
        assert!(r.is_ok(), "{r:?}");
        println!("newest release: {:?}", r.unwrap().map(|r| r.version));
    }

    #[test]
    fn no_release_yet_is_not_an_error() {
        let base = serve(vec![]);
        assert_eq!(check(&src(&base), "0.11.0"), Ok(None));
    }

    #[test]
    fn whats_new_is_for_this_version_only() {
        let dir = temp_dir("notes");
        save_whats_new(&dir, env!("CARGO_PKG_VERSION"), "- one\n- two");
        assert_eq!(whats_new(&dir).as_deref(), Some("- one\n- two"));
        dismiss_whats_new(&dir);
        assert_eq!(whats_new(&dir), None);
        save_whats_new(&dir, "0.0.1", "- old");
        assert_eq!(whats_new(&dir), None);
        assert!(!dir.join("whats-new.txt").exists());
        let _ = fs::remove_dir_all(&dir);
    }

    /// Like `serve`, for routes that need the server's own address (the release JSON does).
    fn serve_dynamic(routes: impl FnOnce(&str) -> Vec<(String, u16, Vec<u8>)>) -> String {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let base = format!("http://{}", listener.local_addr().unwrap());
        let routes = routes(&base);
        serve_on(listener, routes);
        base
    }

    fn serve_on(listener: TcpListener, routes: Vec<(String, u16, Vec<u8>)>) {
        std::thread::spawn(move || {
            for stream in listener.incoming() {
                let Ok(mut stream) = stream else { continue };
                let mut reader = std::io::BufReader::new(stream.try_clone().unwrap());
                let mut line = String::new();
                if reader.read_line(&mut line).is_err() {
                    continue;
                }
                let path = line.split_whitespace().nth(1).unwrap_or("").to_string();
                loop {
                    let mut h = String::new();
                    if reader.read_line(&mut h).unwrap_or(0) <= 2 {
                        break;
                    }
                }
                let (code, body) = routes
                    .iter()
                    .find(|(p, _, _)| *p == path)
                    .map(|(_, c, b)| (*c, b.clone()))
                    .unwrap_or((404, b"not found".to_vec()));
                let head = format!(
                    "HTTP/1.1 {code} X\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                    body.len()
                );
                let _ = stream.write_all(head.as_bytes());
                let _ = stream.write_all(&body);
            }
        });
    }
}
