//! The plugin catalog: plugins approved on the website (its plugins page), installed with one
//! click. The website pins each approved release's jar (URL, size, SHA-256); a jar that doesn't
//! match, or that isn't the plugin it claims to be, is never written to the plugins folder.

use crate::files;
use crate::update::{agent_waiting, describe, hex};
use sha2::{Digest, Sha256};
use std::io::Read;
use std::path::Path;
use std::time::Duration;

pub const CATALOG: &str = "https://bedwars-backend.onrender.com/site/plugins/catalog";
/// The same limit the website uses.
const MAX_JAR: u64 = 20 << 20;

#[derive(Clone, Debug, PartialEq)]
pub struct Entry {
    /// plugin id (from its plugin.properties)
    pub id: String,
    pub name: String,
    pub author: String,
    pub description: String,
    pub category: String,
    pub version: String,
    /// oldest Prism version it works with
    pub prism: Option<String>,
    /// the release on GitHub
    pub page: String,
    /// its GitHub project ("owner/name"): the only place its jars may come from
    pub repo: String,
    jar_url: String,
    pub jar_size: u64,
    jar_sha256: String,
}

/// Where the catalog is read from and which jar downloads are allowed (a test server in tests).
pub struct Source {
    pub url: String,
    /// jar URLs must start with this + the plugin's repo + "/releases/download/"
    pub downloads: String,
}

impl Source {
    pub fn website() -> Source {
        Source { url: CATALOG.to_string(), downloads: "https://github.com/".to_string() }
    }
}

/// "1.10.0" vs "1.9.2"; None when either isn't made of numbers.
pub fn compare_versions(a: &str, b: &str) -> Option<std::cmp::Ordering> {
    // same rules as the core's Versions.java: a leading "v" is ignored, a part counts by its
    // leading digits ("2rc" is 2), and "1.2.0-beta" comes before "1.2.0"
    fn split(v: &str) -> (Vec<u64>, Option<String>) {
        let v = v.trim();
        let v = v.strip_prefix(['v', 'V']).unwrap_or(v);
        let (core, pre) = match v.split_once('-') {
            Some((c, p)) => (c, Some(p.to_lowercase())),
            None => (v, None),
        };
        let nums = core
            .split('.')
            .map(|p| p.chars().take_while(char::is_ascii_digit).take(18).collect::<String>().parse().unwrap_or(0))
            .collect();
        (nums, pre)
    }
    let ((mut x, px), (mut y, py)) = (split(a), split(b));
    let n = x.len().max(y.len());
    x.resize(n, 0);
    y.resize(n, 0);
    Some(x.cmp(&y).then_with(|| match (px, py) {
        (None, None) => std::cmp::Ordering::Equal,
        (Some(_), None) => std::cmp::Ordering::Less,
        (None, Some(_)) => std::cmp::Ordering::Greater,
        (Some(p), Some(q)) => p.cmp(&q),
    }))
}

/// True when `entry` needs a newer Prism than this one.
pub fn needs_newer_prism(entry: &Entry) -> bool {
    entry
        .prism
        .as_deref()
        .and_then(|p| compare_versions(p, env!("CARGO_PKG_VERSION")))
        .is_some_and(|o| o.is_gt())
}

/// Reads the catalog's JSON. Entries that don't hold up (bad id, a jar from anywhere but that
/// plugin's GitHub releases, no checksum) are left out.
pub fn parse(json: &serde_json::Value, src: &Source) -> Vec<Entry> {
    let s = |v: &serde_json::Value| v.as_str().unwrap_or_default().trim().to_string();
    let mut out: Vec<Entry> = json["plugins"]
        .as_array()
        .into_iter()
        .flatten()
        .filter_map(|p| {
            let id = s(&p["id"]);
            let repo = s(&p["repo"]);
            let jar_url = s(&p["jar"]["url"]);
            let sha = s(&p["jar"]["sha256"]).to_lowercase();
            let size = p["jar"]["size"].as_u64().unwrap_or(0);
            let allowed = format!("{}{}/releases/download/", src.downloads, repo).to_lowercase();
            // what's left after ".../releases/download/" is exactly "<tag>/<file>.jar"
            let rest = jar_url.get(allowed.len()..).unwrap_or("");
            let ok = files::valid_id(&id)
                && !files::is_builtin_id(&id)
                && valid_repo(&repo)
                && jar_url.to_lowercase().starts_with(&allowed)
                && !jar_url.contains("..")
                && !jar_url.contains(['%', '?', '#', '\\'])
                && rest.split('/').count() == 2
                && rest.split('/').all(|seg| !seg.is_empty())
                && sha.len() == 64
                && sha.chars().all(|c| c.is_ascii_hexdigit())
                && size > 0
                && size <= MAX_JAR;
            ok.then(|| Entry {
                name: Some(s(&p["name"])).filter(|n| !n.is_empty()).unwrap_or_else(|| id.clone()),
                id,
                author: s(&p["author"]),
                description: s(&p["description"]),
                category: s(&p["category"]),
                version: s(&p["version"]),
                prism: Some(s(&p["prism"])).filter(|v| !v.is_empty()),
                page: s(&p["page"]),
                repo: repo.to_lowercase(),
                jar_url,
                jar_size: size,
                jar_sha256: sha,
            })
        })
        .collect();
    out.sort_by_key(|e| e.name.to_lowercase());
    out
}

/// "owner/name" as GitHub allows them.
fn valid_repo(repo: &str) -> bool {
    let Some((owner, name)) = repo.split_once('/') else { return false };
    (1..=39).contains(&owner.len())
        && owner.chars().all(|c| c.is_ascii_alphanumeric() || c == '-')
        && (1..=100).contains(&name.len())
        && name.chars().all(|c| c.is_ascii_alphanumeric() || matches!(c, '.' | '_' | '-'))
        && name != "."
        && name != ".."
}

pub fn fetch(src: &Source) -> Result<Vec<Entry>, String> {
    let text = agent_waiting(Duration::from_secs(90))
        .get(&src.url)
        .call()
        .map_err(|e| format!("can't load plugins: {}", describe(e)))?
        .into_body()
        .with_config()
        .limit(4 << 20)
        .read_to_string()
        .map_err(|e| format!("can't load plugins: {e}"))?;
    let json: serde_json::Value = serde_json::from_str(&text).map_err(|e| format!("can't read the plugin list: {e}"))?;
    Ok(parse(&json, src))
}

/// Downloads `entry`'s jar, checks it and puts it in the plugins folder: over `existing` (the
/// file that holds this plugin now, when updating) or as `<id>.jar`. The running game picks the
/// new jar up by itself.
pub fn install(entry: &Entry, plugins_dir: &Path, existing: Option<&str>) -> Result<(), String> {
    let sources_file = sources_path(plugins_dir);
    let mut sources = read_sources(&sources_file);
    // an update must come from the GitHub project the plugin was first installed from, whatever the
    // website says now (the core checks the same, see Catalog.java)
    if existing.is_some() {
        if let Some(was) = sources.iter().find(|(id, _)| *id == entry.id).map(|(_, r)| r) {
            if *was != entry.repo {
                return Err(format!(
                    "this update comes from another GitHub project ({}) than the one you installed ({was}); remove the plugin first to switch",
                    entry.repo
                ));
            }
        }
    }
    let mut body = agent_waiting(Duration::from_secs(30))
        .get(&entry.jar_url)
        .call()
        .map_err(|e| format!("download failed: {}", describe(e)))?
        .into_body()
        .into_reader()
        .take(MAX_JAR + 1);
    let mut bytes = Vec::new();
    body.read_to_end(&mut bytes).map_err(|e| format!("download failed: {e}"))?;
    if bytes.len() as u64 != entry.jar_size {
        return Err("the download is incomplete".into());
    }
    if hex(&Sha256::digest(&bytes)) != entry.jar_sha256 {
        return Err("the download doesn't match the approved release".into());
    }
    let props = files::jar_properties(std::io::Cursor::new(&bytes))?;
    let id = props.iter().find(|(k, _)| k == "id").map(|(_, v)| v.as_str());
    if id != Some(entry.id.as_str()) {
        return Err("the download isn't the plugin it says".into());
    }
    let name = existing
        .filter(|f| f.ends_with(".jar") && !f.contains(['/', '\\']) && !f.contains(".."))
        .map(str::to_string)
        .unwrap_or_else(|| format!("{}.jar", entry.id));
    std::fs::create_dir_all(plugins_dir).map_err(|e| format!("can't create the plugins folder: {e}"))?;
    trust(plugins_dir, &bytes); // before the core sees the jar, so it starts on
    files::write_atomic(&plugins_dir.join(name), &bytes)?;
    sources.retain(|(id, _)| *id != entry.id);
    sources.push((entry.id.clone(), entry.repo.clone()));
    write_sources(&sources_file, &sources);
    Ok(())
}

/// config\plugin-trust.txt: the SHA-256 of each jar installed from the catalog, one per line. The
/// core starts a jar in the plugins folder only if it's listed here or the player turned it on.
fn trust(plugins_dir: &Path, jar: &[u8]) {
    let file = plugins_dir.parent().unwrap_or(plugins_dir).join("config").join("plugin-trust.txt");
    let sha = hex(&Sha256::digest(jar));
    let mut lines: Vec<String> = std::fs::read_to_string(&file)
        .unwrap_or_default()
        .lines()
        .map(|l| l.trim().to_string())
        .filter(|l| !l.is_empty())
        .collect();
    if lines.iter().any(|l| l.eq_ignore_ascii_case(&sha)) {
        return;
    }
    lines.push(sha);
    let skip = lines.len().saturating_sub(500);
    let text: String = lines[skip..].iter().map(|l| format!("{l}\n")).collect();
    if let Some(dir) = file.parent() {
        let _ = std::fs::create_dir_all(dir);
    }
    let _ = files::write_atomic(&file, text.as_bytes());
}

/// Where each plugin installed from the website came from: config\plugin-sources.txt, "id=owner/repo"
/// per line, shared with the core.
fn sources_path(plugins_dir: &Path) -> std::path::PathBuf {
    plugins_dir.parent().unwrap_or(plugins_dir).join("config").join("plugin-sources.txt")
}

fn read_sources(file: &Path) -> Vec<(String, String)> {
    std::fs::read_to_string(file)
        .unwrap_or_default()
        .lines()
        .filter_map(|l| l.split_once('='))
        .map(|(id, repo)| (id.trim().to_string(), repo.trim().to_lowercase()))
        .filter(|(id, repo)| files::valid_id(id) && !repo.is_empty())
        .collect()
}

fn write_sources(file: &Path, sources: &[(String, String)]) {
    let text: String = sources.iter().map(|(id, repo)| format!("{id}={repo}\n")).collect();
    if let Some(dir) = file.parent() {
        let _ = std::fs::create_dir_all(dir);
    }
    let _ = files::write_atomic(file, text.as_bytes());
}

/// Removes a plugin's jar (the running game unloads it by itself).
pub fn remove(plugins_dir: &Path, file: &str) -> Result<(), String> {
    if !file.ends_with(".jar") || file.contains(['/', '\\']) || file.contains("..") {
        return Err("not a plugin file".into());
    }
    std::fs::remove_file(plugins_dir.join(file)).map_err(|e| format!("can't remove {file}: {e}"))
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;
    use std::io::{BufRead, Write};
    use std::net::TcpListener;

    fn jar(props: &str) -> Vec<u8> {
        let mut buf = std::io::Cursor::new(Vec::new());
        {
            let mut z = zip::ZipWriter::new(&mut buf);
            let opts = zip::write::SimpleFileOptions::default();
            z.start_file("plugin.properties", opts).unwrap();
            z.write_all(props.as_bytes()).unwrap();
            z.start_file("a/Main.class", opts).unwrap();
            z.write_all(&[0xca, 0xfe]).unwrap();
            z.finish().unwrap();
        }
        buf.into_inner()
    }

    fn entry_json(base: &str, id: &str, jar: &[u8]) -> serde_json::Value {
        json!({
            "id": id, "name": "Bed Timer", "author": "someone", "description": "Shows bed timers.", "category": "Overlay",
            "version": "1.2.0", "prism": "0.11.0", "repo": "someone/bed-timer", "page": "https://github.com/someone/bed-timer/releases/tag/v1.2.0",
            "jar": { "url": format!("{base}/someone/bed-timer/releases/download/v1.2.0/bed-timer.jar"), "size": jar.len(), "sha256": hex(&Sha256::digest(jar)) }
        })
    }

    /// Serves each path's body once per request (HTTP/1.1, Connection: close).
    fn serve(routes: Vec<(String, Vec<u8>)>) -> String {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let base = format!("http://{}", listener.local_addr().unwrap());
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
                let (code, body) = routes.iter().find(|(p, _)| *p == path).map(|(_, b)| (200, b.clone())).unwrap_or((404, b"no".to_vec()));
                let _ = stream.write_all(format!("HTTP/1.1 {code} X\r\nContent-Length: {}\r\nConnection: close\r\n\r\n", body.len()).as_bytes());
                let _ = stream.write_all(&body);
            }
        });
        base
    }

    fn temp_dir(name: &str) -> std::path::PathBuf {
        let d = std::env::temp_dir().join(format!("prism-catalog-{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&d);
        std::fs::create_dir_all(&d).unwrap();
        d
    }

    #[test]
    fn versions() {
        use std::cmp::Ordering::*;
        assert_eq!(compare_versions("1.10.0", "1.9.2"), Some(Greater));
        assert_eq!(compare_versions("1.2", "1.2.0"), Some(Equal));
        assert_eq!(compare_versions("1.0.0", "1.0.1"), Some(Less));
        assert_eq!(compare_versions("1.0-beta", "1.0"), Some(Less));
        assert_eq!(compare_versions("v1.2.0", "1.1.9"), Some(Greater));
        assert_eq!(compare_versions("1.1.1-beta", "1.1.0"), Some(Greater));
        let mut e = parse(&json!({"plugins": [entry_json("https://github.com", "x", b"jar")]}), &Source::website()).remove(0);
        assert!(!needs_newer_prism(&e));
        e.prism = Some("99.0.0".into());
        assert!(needs_newer_prism(&e));
    }

    #[test]
    fn parse_keeps_only_sound_entries() {
        let src = Source::website();
        let good = entry_json("https://github.com", "bed-timer", b"jar");
        let mut elsewhere = good.clone();
        elsewhere["jar"]["url"] = json!("https://evil.example/someone/bed-timer/releases/download/v1/x.jar");
        let mut other_repo = good.clone();
        other_repo["jar"]["url"] = json!("https://github.com/thief/bed-timer/releases/download/v1/x.jar");
        let mut bad_id = good.clone();
        bad_id["id"] = json!("Bad Id");
        let mut no_sha = good.clone();
        no_sha["jar"]["sha256"] = json!("abc");
        let list = parse(&json!({"plugins": [good, elsewhere, other_repo, bad_id, no_sha]}), &src);
        assert_eq!(list.len(), 1);
        assert_eq!(list[0].id, "bed-timer");
        assert_eq!(list[0].prism.as_deref(), Some("0.11.0"));
    }

    #[test]
    fn installs_only_the_approved_jar() {
        let good = jar("id=bed-timer\nname=Bed Timer\nversion=1.2.0\nmain=a.Main\n");
        let other = jar("id=something-else\nversion=1.0\nmain=a.Main\n");
        let path = "/someone/bed-timer/releases/download/v1.2.0/bed-timer.jar".to_string();
        let base = serve(vec![(path.clone(), good.clone())]);
        let catalog = json!({"plugins": [entry_json(&base, "bed-timer", &good)]});
        let src = Source { url: format!("{base}/catalog"), downloads: format!("{base}/") };
        let list = parse(&catalog, &src);
        assert_eq!(list.len(), 1);

        let home = temp_dir("install");
        let dir = home.join("plugins");
        install(&list[0], &dir, None).unwrap();
        assert_eq!(std::fs::read_to_string(home.join("config/plugin-sources.txt")).unwrap(), "bed-timer=someone/bed-timer\n");
        assert_eq!(std::fs::read(dir.join("bed-timer.jar")).unwrap(), good);
        // and the core will start it: its hash is on the trust list
        let sha = hex(&Sha256::digest(&good));
        assert_eq!(std::fs::read_to_string(home.join("config/plugin-trust.txt")).unwrap(), format!("{sha}\n"));
        // an update goes over the file that holds the plugin now
        std::fs::write(dir.join("my-timer.jar"), b"old").unwrap();
        install(&list[0], &dir, Some("my-timer.jar")).unwrap();
        assert_eq!(std::fs::read(dir.join("my-timer.jar")).unwrap(), good);
        remove(&dir, "my-timer.jar").unwrap();
        assert!(!dir.join("my-timer.jar").exists());
        assert!(remove(&dir, "../app.properties").is_err());

        // a jar that doesn't match the pinned checksum, or claims another id, is never written
        let mut wrong = list[0].clone();
        wrong.jar_sha256 = "0".repeat(64);
        assert!(install(&wrong, &dir, Some("x.jar")).unwrap_err().contains("approved"));
        let base2 = serve(vec![(path, other.clone())]);
        let lie = parse(&json!({"plugins": [entry_json(&base2, "bed-timer", &other)]}), &Source { url: String::new(), downloads: format!("{base2}/") });
        assert!(install(&lie[0], &dir, Some("y.jar")).unwrap_err().contains("isn't the plugin"));
        assert!(!dir.join("x.jar").exists() && !dir.join("y.jar").exists());

        // an update from another GitHub project than the one it was installed from is refused
        let mut moved = list[0].clone();
        moved.repo = "thief".into();
        assert!(install(&moved, &dir, Some("bed-timer.jar")).unwrap_err().contains("another GitHub project"));
        let _ = std::fs::remove_dir_all(&home);
    }

    #[test]
    fn fetches_the_catalog() {
        let body = json!({"plugins": [entry_json("https://github.com", "bed-timer", b"jar")]}).to_string().into_bytes();
        let base = serve(vec![("/catalog".into(), body)]);
        let list = fetch(&Source { url: format!("{base}/catalog"), downloads: "https://github.com/".into() }).unwrap();
        assert_eq!(list.len(), 1);
    }
}
