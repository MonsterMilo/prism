//! Updates: finds the newest GitHub Release of Prism, downloads its Prism.exe, checks it and swaps
//! it in for the running exe. The agent and core are inside the exe, so one file updates all three.
//!
//! Every update must carry an Ed25519 signature (Prism.exe.sig) from the key only the release job
//! holds, over its version, SHA-256 and size. The public half is built in (UPDATE_KEY, the same as
//! tools/update-key.pub.pem), so a changed release, a hostile GitHub or a TLS-inspecting proxy
//! can't get another exe in. A release without a signature isn't offered.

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
const SIG_ASSET: &str = "Prism.exe.sig";
/// The public key updates are signed with (tools/update-key.pub.pem).
pub const UPDATE_KEY: [u8; 32] = [
    0xb4, 0xc7, 0xf0, 0x21, 0x74, 0x65, 0xf9, 0x62, 0x77, 0x6b, 0xd6, 0x06, 0x49, 0x5c, 0x09, 0x63,
    0x40, 0xc5, 0xd2, 0xa0, 0x11, 0x5b, 0x57, 0x2b, 0x91, 0xb0, 0x55, 0x33, 0x85, 0x6d, 0xc8, 0xa7,
];
/// A Prism.exe is a few MB; anything this big is not one.
const MAX_EXE: u64 = 200 << 20;

/// Where releases are read from (a local test server in the tests).
pub struct Source {
    /// the "latest release" API URL
    pub api: String,
    /// download URLs must start with this
    pub downloads: String,
    /// the Ed25519 public key a release's signature must verify with
    pub key: [u8; 32],
}

impl Source {
    pub fn github() -> Source {
        Source {
            api: format!("https://api.github.com/repos/{REPO}/releases/latest"),
            downloads: format!("https://github.com/{REPO}/releases/download/"),
            key: UPDATE_KEY,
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
    sig_url: String,
    key: [u8; 32],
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

/// A debug build pointed at a local test server (PRISM_UPDATE_API / PRISM_CATALOG). Never in a release.
fn local_test_server() -> bool {
    cfg!(debug_assertions) && (std::env::var_os("PRISM_UPDATE_API").is_some() || std::env::var_os("PRISM_CATALOG").is_some())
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
        // https only, so no redirect can go to plain http (the tests serve over http locally, and
        // so may a debug build pointed at a local server)
        .https_only(!cfg!(test) && !local_test_server())
        .timeout_connect(Some(Duration::from_secs(15)))
        .timeout_per_read(Some(wait))
        .tls_config(tls)
        .build()
        .into()
}

fn get(url: &str) -> Result<ureq::http::Response<ureq::Body>, ureq::Error> {
    let req = agent().get(url).header("Accept", "application/vnd.github+json");
    // CI's live test runs from shared addresses that use up GitHub's anonymous limit; players never send one
    #[cfg(test)]
    let req = match std::env::var("GITHUB_TOKEN") {
        Ok(t) if url.starts_with("https://api.github.com/") => req.header("Authorization", format!("Bearer {t}")),
        _ => req,
    };
    req.call()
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
    // no signature (yet): not offered
    let (Some(exe), Some(sha), Some(sig)) = (asset(EXE_ASSET), asset(SHA_ASSET), asset(SIG_ASSET)) else {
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
        sig_url: url(sig)?,
        key: src.key,
    }))
}

/// What a release's signature covers: its version, the exe's SHA-256 (hex) and size, so an old
/// signed exe can't be passed off as a newer version.
pub fn signed_message(version: &str, sha256_hex: &str, size: u64) -> String {
    format!("prism-update\n{version}\n{sha256_hex}\n{size}\n")
}

/// Whether `sig_hex` (128 hex digits) is `key`'s signature of `message`.
pub fn signature_ok(key: &[u8; 32], message: &[u8], sig_hex: &str) -> bool {
    let sig_hex = sig_hex.trim();
    if sig_hex.len() != 128 || !sig_hex.chars().all(|c| c.is_ascii_hexdigit()) {
        return false;
    }
    let sig: Vec<u8> = (0..64).filter_map(|i| u8::from_str_radix(&sig_hex[i * 2..i * 2 + 2], 16).ok()).collect();
    ring::signature::UnparsedPublicKey::new(&ring::signature::ED25519, key).verify(message, &sig).is_ok()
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
    let sig = get(&rel.sig_url)
        .map_err(|e| format!("can't download the signature: {}", describe(e)))?
        .into_body()
        .with_config()
        .limit(1024)
        .read_to_string()
        .map_err(|e| format!("can't download the signature: {e}"))?;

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
        let got = hex(&hash.finalize());
        if got != want {
            return Err("the download doesn't match its checksum".to_string());
        }
        if !signature_ok(&rel.key, signed_message(&rel.version, &got, total).as_bytes(), &sig) {
            return Err("the download isn't signed by Prism's release key".to_string());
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

/// The publisher Prism's releases are code signed as, once they are (set it here then). Until
/// then only the Ed25519 signature above vouches for an update.
pub const PUBLISHER: Option<&str> = None;

/// Once Prism is code signed, an update must be signed by that publisher: someone who could change
/// a release on GitHub still can't get a build through the signing service. The publisher is the
/// one built in (`PUBLISHER`), never whoever signed the running exe or the first signed update
/// to come along (that would let one bad update decide who signs the next ones).
pub fn check_signer(_exe: &Path, new: &Path) -> Result<(), String> {
    check_signer_as(PUBLISHER.map(String::from), signer(new))
}

fn check_signer_as(want: Option<String>, theirs: Option<String>) -> Result<(), String> {
    let Some(mine) = want else { return Ok(()) };
    match theirs {
        Some(theirs) if theirs == mine => Ok(()),
        Some(theirs) => Err(format!("the new version is signed by {theirs}, not {mine}")),
        None => Err(format!("the new version isn't signed by {mine}")),
    }
}

/// Who signed `file`, when its Authenticode signature is valid and trusted on this PC.
#[cfg(windows)]
pub fn signer(file: &Path) -> Option<String> {
    use std::os::windows::ffi::OsStrExt;
    use windows_sys::Win32::Security::Cryptography::{CertGetNameStringW, CERT_NAME_SIMPLE_DISPLAY_TYPE};
    use windows_sys::Win32::Security::WinTrust::*;
    let path: Vec<u16> = file.as_os_str().encode_wide().chain([0]).collect();
    let mut info = WINTRUST_FILE_INFO {
        cbStruct: std::mem::size_of::<WINTRUST_FILE_INFO>() as u32,
        pcwszFilePath: path.as_ptr(),
        hFile: std::ptr::null_mut(),
        pgKnownSubject: std::ptr::null_mut(),
    };
    let mut data: WINTRUST_DATA = unsafe { std::mem::zeroed() };
    data.cbStruct = std::mem::size_of::<WINTRUST_DATA>() as u32;
    data.dwUIChoice = WTD_UI_NONE;
    data.fdwRevocationChecks = WTD_REVOKE_NONE;
    data.dwUnionChoice = WTD_CHOICE_FILE;
    data.Anonymous.pFile = &mut info;
    data.dwStateAction = WTD_STATEACTION_VERIFY;
    // no network: revocation lists and certificate downloads could stall the update
    data.dwProvFlags = WTD_CACHE_ONLY_URL_RETRIEVAL | WTD_REVOCATION_CHECK_NONE;
    let mut action = WINTRUST_ACTION_GENERIC_VERIFY_V2;
    let hwnd = -1isize as windows_sys::Win32::Foundation::HWND; // INVALID_HANDLE_VALUE: no UI
    let ok = unsafe { WinVerifyTrust(hwnd, &mut action, (&mut data as *mut WINTRUST_DATA).cast()) } == 0;
    let mut name = None;
    if ok {
        unsafe {
            let prov = WTHelperProvDataFromStateData(data.hWVTStateData);
            let sgnr = if prov.is_null() { std::ptr::null_mut() } else { WTHelperGetProvSignerFromChain(prov, 0, 0, 0) };
            if !sgnr.is_null() && (*sgnr).csCertChain > 0 && !(*sgnr).pasCertChain.is_null() {
                let cert = (*(*sgnr).pasCertChain).pCert;
                let mut buf = [0u16; 256];
                let n = CertGetNameStringW(cert, CERT_NAME_SIMPLE_DISPLAY_TYPE, 0, std::ptr::null(), buf.as_mut_ptr(), buf.len() as u32);
                if n > 1 {
                    name = Some(String::from_utf16_lossy(&buf[..n as usize - 1]));
                }
            }
        }
    }
    data.dwStateAction = WTD_STATEACTION_CLOSE;
    unsafe { WinVerifyTrust(hwnd, &mut action, (&mut data as *mut WINTRUST_DATA).cast()) };
    name
}

#[cfg(not(windows))]
pub fn signer(_file: &Path) -> Option<String> {
    None
}

/// Undoes `swap` when the new exe won't start (an antivirus took it, say): the old one goes back.
pub fn roll_back(exe: &Path) -> Result<(), String> {
    let old = sibling(exe, ".old");
    if exe.exists() {
        rename_patiently(exe, &sibling(exe, ".failed")).map_err(|e| e.to_string())?;
    }
    rename_patiently(&old, exe).map_err(|e| e.to_string())
}

/// The argument the old exe starts the new one with, so the new one confirms it came up.
pub const UPDATED_ARG: &str = "--updated";
/// How long the new exe gets to show its window (a first scan by an antivirus can take a while).
pub const START_TIMEOUT: Duration = Duration::from_secs(30);

/// Starts the new `exe` and waits until it says it is up (`confirm_started`). When it exits first,
/// can't be started or takes longer than `timeout`, it is stopped and the error comes back, so the
/// caller can roll back. On `Ok` the caller exits.
pub fn hand_over(exe: &Path, timeout: Duration) -> Result<(), String> {
    let marker = sibling(exe, ".started");
    let _ = fs::remove_file(&marker);
    let mut child = std::process::Command::new(exe)
        .arg(UPDATED_ARG)
        .spawn()
        .map_err(|e| e.to_string())?;
    let started = std::time::Instant::now();
    loop {
        if marker.exists() {
            let _ = fs::remove_file(&marker);
            return Ok(());
        }
        if let Ok(Some(status)) = child.try_wait() {
            return Err(format!("it closed right away ({status})"));
        }
        if started.elapsed() > timeout {
            let _ = child.kill();
            let _ = child.wait();
            return Err("it didn't open in time".into());
        }
        std::thread::sleep(Duration::from_millis(100));
    }
}

/// Called by the new exe once its window is up: the old one then exits.
pub fn confirm_started(exe: &Path) {
    let _ = fs::write(sibling(exe, ".started"), b"");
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
        // the old exe takes the ".started" marker as its cue to exit (and removes it): only once
        // it's gone (its file can be deleted) is a marker left over
        let old = sibling(&exe, ".old");
        for _ in 0..60 {
            if !old.exists() || fs::remove_file(&old).is_ok() {
                std::thread::sleep(Duration::from_millis(500));
                let _ = fs::remove_file(sibling(&exe, ".started"));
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
            key: test_key().1,
        }
    }

    /// A key pair for the tests (the real private key is only in the release job).
    fn test_key() -> (ring::signature::Ed25519KeyPair, [u8; 32]) {
        use ring::signature::KeyPair;
        let pair = ring::signature::Ed25519KeyPair::from_seed_unchecked(&[7u8; 32]).unwrap();
        let public: [u8; 32] = pair.public_key().as_ref().try_into().unwrap();
        (pair, public)
    }

    fn sign(version: &str, body: &[u8]) -> String {
        let msg = signed_message(version, &hex(&Sha256::digest(body)), body.len() as u64);
        hex(test_key().0.sign(msg.as_bytes()).as_ref())
    }

    #[test]
    fn built_in_key_is_the_release_key() {
        // tools/update-key.pub.pem is what the release job checks its signature with
        let pem = include_str!("../../../tools/update-key.pub.pem");
        let b64: String = pem.lines().filter(|l| !l.starts_with("-----")).collect();
        let table = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        let mut bits = 0u32;
        let mut n = 0;
        let mut der = Vec::new();
        for c in b64.chars().filter(|c| *c != '=') {
            bits = bits << 6 | table.find(c).unwrap() as u32;
            n += 6;
            if n >= 8 {
                n -= 8;
                der.push((bits >> n) as u8);
            }
        }
        assert_eq!(der.len(), 44);
        assert_eq!(der[12..], UPDATE_KEY);
    }

    #[test]
    fn signatures() {
        let body = b"MZ prism";
        let sig = sign("1.2.3", body);
        let key = test_key().1;
        let msg = |v: &str, size: u64| signed_message(v, &hex(&Sha256::digest(body)), size);
        assert!(signature_ok(&key, msg("1.2.3", 8).as_bytes(), &sig));
        // another version, size or key: refused
        assert!(!signature_ok(&key, msg("1.2.4", 8).as_bytes(), &sig));
        assert!(!signature_ok(&key, msg("1.2.3", 9).as_bytes(), &sig));
        assert!(!signature_ok(&UPDATE_KEY, msg("1.2.3", 8).as_bytes(), &sig));
        assert!(!signature_ok(&key, msg("1.2.3", 8).as_bytes(), "nope"));
    }

    fn release_json(base: &str, tag: &str, exe_size: usize) -> serde_json::Value {
        json!({
            "tag_name": tag, "draft": false, "prerelease": false,
            "body": "## What's new\r\n- Faster `menu`\r\n- Fixes\r\n",
            "assets": [
                {"name": "prism-api.jar", "browser_download_url": format!("{base}/dl/v/prism-api.jar"), "size": 10},
                {"name": "Prism.exe", "browser_download_url": format!("{base}/dl/v/Prism.exe"), "size": exe_size},
                {"name": "Prism.exe.sha256", "browser_download_url": format!("{base}/dl/v/Prism.exe.sha256"), "size": 80},
                {"name": "Prism.exe.sig", "browser_download_url": format!("{base}/dl/v/Prism.exe.sig"), "size": 129},
            ]
        })
    }

    #[cfg(unix)]
    fn script(name: &str, body: &str) -> PathBuf {
        use std::os::unix::fs::PermissionsExt;
        let dir = temp_dir(name);
        let exe = dir.join("Prism");
        fs::write(&exe, format!("#!/bin/sh\n{body}\n")).unwrap();
        fs::set_permissions(&exe, fs::Permissions::from_mode(0o755)).unwrap();
        exe
    }

    #[cfg(unix)]
    #[test]
    fn hand_over_waits_for_the_new_exe() {
        // confirms (and gets the argument)
        let ok = script("hand-ok", "[ \"$1\" = --updated ] && touch \"$0.started\"; sleep 5");
        assert_eq!(hand_over(&ok, Duration::from_secs(5)), Ok(()));
        // the marker is used up, so a later update can't take a stale one for the new window
        assert!(!sibling(&ok, ".started").exists());
        // crashes at start
        let crash = script("hand-crash", "exit 3");
        assert!(hand_over(&crash, Duration::from_secs(5)).unwrap_err().contains("closed"));
        // hangs: stopped after the timeout
        let hang = script("hand-hang", "sleep 30");
        let t = std::time::Instant::now();
        assert!(hand_over(&hang, Duration::from_millis(500)).unwrap_err().contains("in time"));
        assert!(t.elapsed() < Duration::from_secs(5));
        // missing (taken by an antivirus)
        let gone = temp_dir("hand-gone").join("Prism");
        assert!(hand_over(&gone, Duration::from_secs(1)).is_err());
        for e in [ok, crash, hang] {
            let _ = fs::remove_dir_all(e.parent().unwrap());
        }
    }

    #[test]
    fn signer_is_the_built_in_publisher() {
        // not signed yet: nothing to match
        assert_eq!(check_signer_as(None, Some("Someone".into())), Ok(()));
        assert_eq!(check_signer_as(None, None), Ok(()));
        // signed: only that publisher
        assert_eq!(check_signer_as(Some("Prism".into()), Some("Prism".into())), Ok(()));
        assert!(check_signer_as(Some("Prism".into()), Some("Someone".into())).is_err());
        assert!(check_signer_as(Some("Prism".into()), None).is_err());
    }

    /// Windows only, run by CI: a signed file names its publisher, a fresh build has none.
    #[test]
    #[ignore]
    #[cfg(windows)]
    fn live_signer() {
        let git = Path::new(r"C:\Program Files\Git\bin\git.exe");
        let edge = Path::new(r"C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe");
        let signed: Vec<_> = [git, edge].into_iter().filter(|p| p.exists()).collect();
        assert!(!signed.is_empty(), "no signed file to check");
        for p in signed {
            let who = signer(p);
            println!("{} signed by {who:?}", p.display());
            assert!(who.is_some());
        }
        let me = std::env::current_exe().unwrap();
        assert_eq!(signer(&me), None);
        assert_eq!(check_signer(&me, &me), Ok(()));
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
        // no signature (yet): not offered
        let mut unsigned = release_json("https://h", "v0.12.0", 5);
        unsigned["assets"].as_array_mut().unwrap().retain(|a| a["name"] != "Prism.exe.sig");
        assert_eq!(release_from_json(&unsigned, &s, "0.11.0"), Ok(None));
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
        let sig = sign("9.0.0", &exe_bytes);
        let base = serve_dynamic(move |base| {
            vec![
                ("/api/latest".into(), 200, release_json(base, "v9.0.0", exe_bytes.len()).to_string().into_bytes()),
                ("/dl/v/Prism.exe".into(), 200, exe_bytes.clone()),
                ("/dl/v/Prism.exe.sha256".into(), 200, format!("{sha}  Prism.exe\n").into_bytes()),
                ("/dl/v/Prism.exe.sig".into(), 200, format!("{sig}\n").into_bytes()),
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
        let good_sig = sign("9.0.0", &good);
        let cases: Vec<(&str, Vec<u8>, String, usize, String)> = vec![
            ("checksum", good.clone(), "0".repeat(64), good.len(), good_sig.clone()),
            ("broken-checksum-file", good.clone(), "nope".into(), good.len(), good_sig.clone()),
            ("not-exe", b"<html>".to_vec(), hex(&Sha256::digest(b"<html>")), 6, sign("9.0.0", b"<html>")),
            ("short", good.clone(), good_sha.clone(), good.len() + 5, good_sig.clone()),
            // signed for another version (an old release passed off as new), or not signed right
            ("old-signature", good.clone(), good_sha.clone(), good.len(), sign("8.0.0", &good)),
            ("bad-signature", good.clone(), good_sha.clone(), good.len(), "0".repeat(128)),
        ];
        for (name, body, sha, size, sig) in cases {
            let base = serve_dynamic(move |base| {
                vec![
                    ("/api/latest".into(), 200, release_json(base, "v9.0.0", size).to_string().into_bytes()),
                    ("/dl/v/Prism.exe".into(), 200, body.clone()),
                    ("/dl/v/Prism.exe.sha256".into(), 200, sha.clone().into_bytes()),
                    ("/dl/v/Prism.exe.sig".into(), 200, sig.clone().into_bytes()),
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
