//! The Prism folder (%APPDATA%\Prism): installing the agent + core, app settings, plugins,
//! plugin settings (config\), log.

use std::collections::HashMap;
use std::fs;
use std::io::Read;
use std::path::{Path, PathBuf};

static AGENT: &[u8] = include_bytes!(concat!(env!("OUT_DIR"), "/agent.bin"));
static CORE: &[u8] = include_bytes!(concat!(env!("OUT_DIR"), "/core.bin"));

/// Writes a file by writing a temporary file next to it and renaming it over, so a reader never
/// sees half a file.
pub fn write_atomic(path: &Path, data: &[u8]) -> Result<(), String> {
    let mut tmp = path.as_os_str().to_owned();
    tmp.push(".app-tmp");
    let tmp = PathBuf::from(tmp);
    let written = (|| {
        use std::io::Write;
        let mut f = fs::File::create(&tmp)?;
        f.write_all(data)?;
        f.sync_all() // on disk before the rename: a power cut can't leave an empty file
    })();
    if let Err(e) = written {
        let _ = fs::remove_file(&tmp);
        return Err(format!("can't write {}: {e}", tmp.display()));
    }
    // an antivirus or indexer may hold the file for a moment
    let mut wait = std::time::Duration::from_millis(50);
    let mut r = fs::rename(&tmp, path);
    for _ in 0..5 {
        if r.is_ok() {
            break;
        }
        std::thread::sleep(wait);
        wait *= 2;
        r = fs::rename(&tmp, path);
    }
    r.map_err(|e| {
        let _ = fs::remove_file(&tmp);
        format!("can't replace {}: {e}", path.display())
    })
}

/// Plugin ids the core accepts (`[a-z0-9][a-z0-9_-]*`); anything else is never used in a path.
/// Windows device names (con, nul, com1...) are refused too: "con.jar" can't be a file there.
pub fn valid_id(id: &str) -> bool {
    let mut chars = id.chars();
    let device = matches!(id, "con" | "prn" | "aux" | "nul")
        || (id.len() == 4 && (id.starts_with("com") || id.starts_with("lpt")) && id.as_bytes()[3].is_ascii_digit());
    !device
        && matches!(chars.next(), Some(c) if c.is_ascii_lowercase() || c.is_ascii_digit())
        && chars.all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == '_' || c == '-')
}

pub fn home() -> PathBuf {
    if let Some(appdata) = std::env::var_os("APPDATA") {
        return PathBuf::from(appdata).join("Prism");
    }
    let base = std::env::var_os("HOME")
        .map(PathBuf::from)
        .unwrap_or_else(|| PathBuf::from("."));
    base.join(".prism")
}

/// Files of this build, ready to inject.
pub struct Install {
    pub agent: PathBuf,
    pub build: String,
}

fn fnv(data: &[&[u8]]) -> u64 {
    let mut h: u64 = 0xcbf2_9ce4_8422_2325;
    for d in data {
        for b in d.iter() {
            h ^= *b as u64;
            h = h.wrapping_mul(0x100_0000_01b3);
        }
    }
    h
}

/// Writes bin\prism_agent-<build>.dll and bin\prism-core-<build>.jar (once per build).
/// Files are named by build so an update never has to overwrite a file a running game holds.
pub fn install(home: &Path) -> Result<Install, String> {
    let bin = home.join("bin");
    for d in ["bin", "plugins", "logs", "data", "config"] {
        fs::create_dir_all(home.join(d))
            .map_err(|e| format!("can't create {}: {e}", home.join(d).display()))?;
    }
    let (agent, core) = if AGENT.is_empty() || CORE.is_empty() {
        // development build: files next to the exe
        let dir = std::env::current_exe()
            .ok()
            .and_then(|p| p.parent().map(PathBuf::from))
            .unwrap_or_default();
        let a = fs::read(dir.join("prism_agent.dll"))
            .map_err(|_| "prism_agent.dll not found next to Prism.exe")?;
        let c = fs::read(dir.join("prism-core.jar"))
            .map_err(|_| "prism-core.jar not found next to Prism.exe")?;
        (a, c)
    } else {
        (AGENT.to_vec(), CORE.to_vec())
    };
    let build = format!("{:012x}", fnv(&[&agent, &core]) & 0xffff_ffff_ffff);
    let agent_path = bin.join(format!("prism_agent-{build}.dll"));
    let core_path = bin.join(format!("prism-core-{build}.jar"));
    if fs::read(&agent_path).map(|d| d != agent).unwrap_or(true) {
        write_atomic(&agent_path, &agent)?;
    }
    if fs::read(&core_path).map(|d| d != core).unwrap_or(true) {
        write_atomic(&core_path, &core)?;
    }
    // remove older builds (files still in use by a running game just stay until next time), but
    // not the one a launcher was started with: it may start another game with it
    let launched = crate::launch::launch_build(&bin);
    if let Ok(rd) = fs::read_dir(&bin) {
        for e in rd.flatten() {
            let name = e.file_name().to_string_lossy().into_owned();
            let old = (name.starts_with("prism_agent-") || name.starts_with("prism-core-"))
                && !name.contains(&build)
                && !launched.as_ref().is_some_and(|b| name.contains(b.as_str()));
            if old {
                let _ = fs::remove_file(e.path());
            }
        }
    }
    Ok(Install {
        agent: agent_path,
        build,
    })
}

// ------------------------------------------------------------------ app log

/// Adds a line to logs\app.log (what the app saw and did: games, injects, updates). Past 256 KB
/// the log moves to app.old.log.
pub fn app_log(home: &Path, line: &str) {
    use std::io::Write;
    let path = home.join("logs").join("app.log");
    if fs::metadata(&path).map(|m| m.len() > 256 * 1024).unwrap_or(false) {
        let _ = fs::rename(&path, home.join("logs").join("app.old.log"));
    }
    let secs = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0);
    let (h, m, s) = (secs / 3600 % 24, secs / 60 % 60, secs % 60);
    // players paste this log publicly: no Windows user name in paths
    let line = match std::env::var("USERPROFILE") {
        Ok(p) if p.len() > 3 => line.replace(&p, "%USERPROFILE%"),
        _ => line.to_string(),
    };
    if let Ok(mut f) = fs::OpenOptions::new().create(true).append(true).open(&path) {
        let _ = writeln!(f, "[{h:02}:{m:02}:{s:02} UTC] {line}");
    }
}

// ------------------------------------------------------------------ settings

#[derive(Clone, PartialEq)]
pub struct Settings {
    pub auto_inject: bool,
    pub check_updates: bool,
    /// the first-run setup was finished or skipped
    pub setup_done: bool,
}

pub fn load_settings(home: &Path) -> Settings {
    let text = fs::read_to_string(home.join("app.properties")).unwrap_or_default();
    let get = |k: &str| {
        text.lines().find_map(|l| {
            l.strip_prefix(&format!("{k}="))
                .map(str::trim)
                .map(String::from)
        })
    };
    Settings {
        auto_inject: get("auto_inject").map(|v| v == "true").unwrap_or(true),
        check_updates: get("check_updates").map(|v| v == "true").unwrap_or(true),
        // someone who used Prism before the setup existed already has files: no setup for them
        setup_done: get("setup_done").map(|v| v == "true").unwrap_or_else(|| {
            home.join("app.properties").exists() || config_dir(home).join("prism.json").exists()
        }),
    }
}

pub fn save_settings(home: &Path, s: &Settings) -> Result<(), String> {
    write_atomic(
        &home.join("app.properties"),
        format!(
            "auto_inject={}\ncheck_updates={}\nsetup_done={}\n",
            s.auto_inject, s.check_updates, s.setup_done
        )
        .as_bytes(),
    )
}

// ------------------------------------------------------------------ plugins

#[derive(Clone)]
pub struct PluginFile {
    pub file: String,
    /// From plugin.properties; None if the jar couldn't be read.
    pub id: Option<String>,
    pub name: String,
    pub version: String,
    /// One line from plugin.properties (may be empty).
    pub description: String,
    pub error: Option<String>,
    /// Shipped inside Prism (a category like Stats): can be switched off, not removed.
    pub builtin: bool,
    /// icon= from plugin.properties: a name from Prism's icon set ("" or unknown = the default icon)
    pub icon: String,
    /// icon=<file>.png: the picture from the jar, drawn in place of a named icon
    pub picture: Option<std::sync::Arc<crate::icons::Picture>>,
}

/// Menu order of Prism's built-in categories (the core's PluginManager.BUILTINS). Any other
/// builtin/<name>.plugin in the core jar is still listed, after these.
const BUILTINS: &[&str] = &["stats", "nicks", "tags", "lobby", "anticheat", "helpers", "visuals"];

/// Whether `id` is a built-in plugin's (the website can't offer one in its place).
pub fn is_builtin_id(id: &str) -> bool {
    BUILTINS.contains(&id) || builtins().iter().any(|p| p.id.as_deref() == Some(id))
}

/// The built-in categories inside this build's core jar (builtin/<name>.plugin, each a plugin jar).
/// The built-in plugins (read once: they ship inside this exe).
pub fn builtins() -> Vec<PluginFile> {
    static ONCE: std::sync::OnceLock<Vec<PluginFile>> = std::sync::OnceLock::new();
    ONCE.get_or_init(read_builtins).clone()
}

fn read_builtins() -> Vec<PluginFile> {
    let mut out = Vec::new();
    let Ok(mut core) = zip::ZipArchive::new(std::io::Cursor::new(CORE)) else {
        return out;
    };
    let mut names = builtin_names(core.file_names());
    names.sort_by_key(|n| BUILTINS.iter().position(|b| b == n).unwrap_or(BUILTINS.len()));
    for name in &names {
        let mut bytes = Vec::new();
        let Ok(mut entry) = core.by_name(&format!("builtin/{name}.plugin")) else {
            continue;
        };
        if (&mut entry).take(16 << 20).read_to_end(&mut bytes).is_err() {
            continue;
        }
        let Ok(props) = jar_properties(std::io::Cursor::new(bytes)) else {
            continue;
        };
        let get = |k: &str| props.iter().find(|(pk, _)| pk == k).map(|(_, v)| v.clone());
        out.push(PluginFile {
            file: format!("builtin/{name}.jar"),
            id: get("id").filter(|id| valid_id(id)),
            name: get("name").unwrap_or_else(|| name.to_string()),
            version: get("version").unwrap_or_default(),
            description: get("description").unwrap_or_default(),
            error: None,
            builtin: true,
            icon: get("icon").unwrap_or_default(),
            picture: None,
        });
    }
    out
}

/// The <name> of every builtin/<name>.plugin entry.
fn builtin_names<'a>(entries: impl Iterator<Item = &'a str>) -> Vec<String> {
    entries.filter_map(|n| n.strip_prefix("builtin/")?.strip_suffix(".plugin")).filter(|n| !n.is_empty() && !n.contains('/')).map(str::to_string).collect()
}

fn read_properties(jar: &Path) -> Result<Vec<(String, String)>, String> {
    let f = fs::File::open(jar).map_err(|e| e.to_string())?;
    jar_properties(f)
}

/// plugin.properties of a jar (a file or bytes in memory).
pub fn jar_properties(jar: impl Read + std::io::Seek) -> Result<Vec<(String, String)>, String> {
    let mut zip = zip::ZipArchive::new(jar).map_err(|_| "not a valid jar".to_string())?;
    let mut entry = zip
        .by_name("plugin.properties")
        .map_err(|_| "no plugin.properties".to_string())?;
    let mut text = String::new();
    // a few KB at most; the limit keeps a "zip bomb" from filling memory
    (&mut entry).take(64 << 10).read_to_string(&mut text).map_err(|e| e.to_string())?;
    Ok(text
        .lines()
        .filter(|l| !l.trim_start().starts_with('#'))
        .filter_map(|l| {
            l.split_once('=')
                .map(|(k, v)| (k.trim().to_string(), v.trim().to_string()))
        })
        .collect())
}

/// A plugin's icon=<file>.png from its jar, decoded once per jar version (the list is read often).
fn jar_picture(jar: &Path, entry: &str) -> Option<std::sync::Arc<crate::icons::Picture>> {
    use std::sync::{Arc, Mutex, OnceLock};
    type Cache = Mutex<std::collections::HashMap<String, Option<Arc<crate::icons::Picture>>>>;
    static CACHE: OnceLock<Cache> = OnceLock::new();
    let meta = fs::metadata(jar).ok()?;
    let time = meta.modified().ok().and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok()).map(|d| d.as_millis()).unwrap_or(0);
    let key = format!("{}|{}|{}|{}", jar.display(), meta.len(), time, entry);
    let cache = CACHE.get_or_init(Default::default);
    if let Some(hit) = cache.lock().unwrap().get(&key) {
        return hit.clone();
    }
    let read = || -> Option<Arc<crate::icons::Picture>> {
        let mut zip = zip::ZipArchive::new(fs::File::open(jar).ok()?).ok()?;
        let mut f = zip.by_name(entry.trim_start_matches('/')).ok()?;
        let mut bytes = Vec::new();
        (&mut f).take(crate::icons::MAX_BYTES + 1).read_to_end(&mut bytes).ok()?;
        if bytes.len() as u64 > crate::icons::MAX_BYTES {
            return None;
        }
        crate::icons::decode(key.clone(), &bytes).map(Arc::new)
    };
    let pic = read();
    let mut c = cache.lock().unwrap();
    c.retain(|k, _| !k.starts_with(&format!("{}|", jar.display())));   // older versions of this jar
    c.insert(key, pic.clone());
    pic
}

pub fn plugins(home: &Path) -> Vec<PluginFile> {
    let mut out = Vec::new();
    let Ok(rd) = fs::read_dir(home.join("plugins")) else {
        return out;
    };
    for e in rd.flatten() {
        let path = e.path();
        if path.extension().and_then(|x| x.to_str()) != Some("jar") {
            continue;
        }
        let file = e.file_name().to_string_lossy().into_owned();
        match read_properties(&path) {
            Ok(props) => {
                let get = |k: &str| props.iter().find(|(pk, _)| pk == k).map(|(_, v)| v.clone());
                let id = get("id");
                let error = match &id {
                    Some(id) if valid_id(id) => None,
                    Some(id) => Some(format!("invalid id \"{id}\" (use a-z, 0-9, _ and -)")),
                    None => Some("no id in plugin.properties".to_string()),
                };
                let icon = get("icon").unwrap_or_default();
                let picture = if icon.to_ascii_lowercase().ends_with(".png") { jar_picture(&path, &icon) } else { None };
                out.push(PluginFile {
                    icon,
                    picture,
                    id: id.filter(|_| error.is_none()),
                    name: get("name")
                        .or_else(|| get("id"))
                        .unwrap_or_else(|| file.clone()),
                    version: get("version").unwrap_or_default(),
                    description: get("description").unwrap_or_default(),
                    file,
                    error,
                    builtin: false,
                });
            }
            Err(err) => out.push(PluginFile {
                id: None,
                name: file.clone(),
                version: String::new(),
                description: String::new(),
                file,
                error: Some(err),
                builtin: false,
                icon: String::new(),
                picture: None,
            }),
        }
    }
    out.sort_by_key(|a| a.name.to_lowercase());
    out
}

/// The last `n` lines of a log in logs\ (reads only the end of the file).
pub fn log_tail(home: &Path, name: &str, n: usize) -> String {
    use std::io::{Seek, SeekFrom};
    let Ok(mut f) = fs::File::open(home.join("logs").join(name)) else {
        return String::new();
    };
    let len = f.metadata().map(|m| m.len()).unwrap_or(0);
    let start = len.saturating_sub(64 * 1024);
    let mut bytes = Vec::new();
    if f.seek(SeekFrom::Start(start)).is_err() || f.read_to_end(&mut bytes).is_err() {
        return String::new();
    }
    let text = String::from_utf8_lossy(&bytes);
    let mut lines: Vec<&str> = text.lines().collect();
    if start > 0 && !lines.is_empty() {
        lines.remove(0); // probably cut in the middle
    }
    lines[lines.len().saturating_sub(n)..].join("\n")
}

/// The agent's status line for each running game; files of games that are gone are removed.
pub fn agent_status(home: &Path, pids: &[u32]) -> HashMap<u32, String> {
    let mut out = HashMap::new();
    let Ok(dir) = std::fs::read_dir(home.join("bin")) else { return out };
    for e in dir.flatten() {
        let name = e.file_name().to_string_lossy().to_string();
        let Some(pid) = name.strip_prefix("status-").and_then(|p| p.parse::<u32>().ok()) else { continue };
        if !pids.contains(&pid) {
            let _ = std::fs::remove_file(e.path());
            continue;
        }
        if let Ok(text) = std::fs::read_to_string(e.path()) {
            let line: String = text.lines().next().unwrap_or("").chars().take(300).collect();
            if !line.is_empty() {
                out.insert(pid, line);
            }
        }
    }
    out
}

/// When a log in logs\ was last written, if it exists.
pub fn log_modified(home: &Path, name: &str) -> Option<std::time::SystemTime> {
    fs::metadata(home.join("logs").join(name)).and_then(|m| m.modified()).ok()
}

// ------------------------------------------------------------------ plugin settings
//
// Shared with the core (Java): config\prism.json {"disabled": [ids]}, config\<id>.json (values),
// config\<id>.schema.json (written by the core: sections and settings), and
// config\actions\<id>@<key> (a button press the core picks up). All writes are atomic.

use serde_json::{Map, Value};

/// Id (file base) of Prism's own settings: config\prism.settings.json. Never a plugin id (no dots allowed).
pub const CORE_SETTINGS: &str = "prism.settings";

fn config_dir(home: &Path) -> PathBuf {
    home.join("config")
}

/// For showing: an empty map when the file is missing or unreadable.
fn read_json(path: &Path) -> Map<String, Value> {
    read_json_strict(path).unwrap_or_default()
}

/// For changing a file: empty only when it doesn't exist yet. Any other problem is an error, so a
/// file we can't read (locked, half written, edited by hand) is never replaced with one value.
fn read_json_strict(path: &Path) -> Result<Map<String, Value>, String> {
    let text = match fs::read_to_string(path) {
        Ok(t) => t,
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => return Ok(Map::new()),
        Err(e) => return Err(format!("can't read {}: {e}", path.display())),
    };
    match serde_json::from_str::<Value>(&text) {
        Ok(Value::Object(m)) => Ok(m),
        _ => Err(format!("{} isn't valid settings; fix or delete it", path.display())),
    }
}

fn write_json(path: &Path, map: &Map<String, Value>) -> Result<(), String> {
    let dir = path.parent().ok_or("bad path")?;
    fs::create_dir_all(dir).map_err(|e| e.to_string())?;
    let mut text = serde_json::to_string_pretty(map).map_err(|e| e.to_string())?;
    text.push('\n');
    write_atomic(path, text.as_bytes())
}

/// Ids of plugins the player switched off.
pub fn disabled(home: &Path) -> Vec<String> {
    id_list(home, "disabled")
}

/// Ids of plugins kept off because they aren't from the Prism catalog and the player hasn't
/// turned them on yet (the core keeps this list).
pub fn untrusted(home: &Path) -> Vec<String> {
    id_list(home, "untrusted")
}

fn id_list(home: &Path, key: &str) -> Vec<String> {
    read_json(&config_dir(home).join("prism.json"))
        .get(key)
        .and_then(Value::as_array)
        .map(|a| a.iter().filter_map(|v| v.as_str().map(String::from)).collect())
        .unwrap_or_default()
}

pub fn set_enabled(home: &Path, id: &str, on: bool) -> Result<(), String> {
    if !valid_id(id) {
        return Err(format!("invalid plugin id {id}"));
    }
    let path = config_dir(home).join("prism.json");
    let mut map = read_json_strict(&path)?;
    let mut list: Vec<String> = map
        .get("disabled")
        .and_then(Value::as_array)
        .map(|a| a.iter().filter_map(|v| v.as_str().map(String::from)).collect())
        .unwrap_or_default();
    list.retain(|x| x != id);
    if !on {
        list.push(id.to_string());
    }
    map.insert(
        "disabled".into(),
        Value::Array(list.into_iter().map(Value::String).collect()),
    );
    write_json(&path, &map)
}

#[derive(Clone, Copy, PartialEq, Debug)]
pub enum Kind {
    Toggle,
    Slider,
    Choice,
    Text,
    Key,
    Color,
    Button,
    /// several of the options, in the order picked (a list of strings)
    Picks,
    /// tab list columns: picks shown as an example tab list to drag around
    Columns,
    /// a web source's switch and key box, the same as on Sources and keys
    Source,
    /// the player's own sources: a box to paste a URL into (each URL added shows as a Source row)
    Sources,
}

/// One option of a columns setting: its heading, the group it's listed under, its cells for the
/// example players (with § colours), and a warning to confirm before adding ("" for none).
#[derive(Clone, Default)]
pub struct ColumnSchema {
    pub heading: String,
    pub group: String,
    pub samples: Vec<String>,
    pub warning: String,
}

#[derive(Clone)]
pub struct SettingSchema {
    pub key: String,
    pub kind: Kind,
    pub label: String,
    pub description: String,
    pub default: Value,
    pub min: f64,
    pub max: f64,
    pub step: f64,
    pub decimal: bool,
    pub options: Vec<String>,
    pub labels: Vec<String>,
    /// columns settings: one per option
    pub columns: Vec<ColumnSchema>,
    /// source settings: the source's id
    pub source: String,
    /// a source the player added: the key of the list it's in ("" for others) and its URL
    pub removes: String,
    pub url: String,
    /// greyed out while this toggle (a key of the same plugin) is off; "" for none
    pub needs: String,
    /// greyed out while this source is turned off; "" for none
    pub needs_source: String,
}

#[derive(Clone)]
pub struct SectionSchema {
    pub label: String,
    pub description: String,
    /// starts folded: only the title shows, with a button to show the settings
    pub folded: bool,
    /// A table of toggles (alert routes): the column names, row by row; empty for a normal section.
    pub columns: Vec<String>,
    /// "list" (a row each), "compact" (one line each, description on hover) or "tiles" (toggles side by side)
    pub layout: String,
    pub settings: Vec<SettingSchema>,
}

/// The layout the core saved for a plugin (None if the plugin never ran or has no settings).
pub fn schema(home: &Path, id: &str) -> Option<Vec<SectionSchema>> {
    let root = read_json(&config_dir(home).join(format!("{id}.schema.json")));
    let str_of = |v: &Value, k: &str| v.get(k).and_then(Value::as_str).unwrap_or("").to_string();
    let strings = |v: &Value, k: &str| -> Vec<String> {
        v.get(k)
            .and_then(Value::as_array)
            .map(|a| a.iter().filter_map(|x| x.as_str().map(String::from)).collect())
            .unwrap_or_default()
    };
    let mut out = Vec::new();
    for sec in root.get("sections")?.as_array()? {
        let mut settings = Vec::new();
        for st in sec.get("settings").and_then(Value::as_array).into_iter().flatten() {
            let kind = match str_of(st, "type").as_str() {
                "toggle" => Kind::Toggle,
                "slider" => Kind::Slider,
                "choice" => Kind::Choice,
                "text" => Kind::Text,
                "key" => Kind::Key,
                "color" => Kind::Color,
                "button" => Kind::Button,
                "picks" => Kind::Picks,
                "columns" => Kind::Columns,
                "source" => Kind::Source,
                "sources" => Kind::Sources,
                _ => continue, // from a newer Prism: skip what we can't show
            };
            let num = |k: &str| st.get(k).and_then(Value::as_f64).unwrap_or(0.0);
            settings.push(SettingSchema {
                key: str_of(st, "key"),
                kind,
                label: str_of(st, "label"),
                description: str_of(st, "description"),
                default: st.get("default").cloned().unwrap_or(Value::Null),
                min: num("min"),
                max: num("max"),
                step: num("step"),
                decimal: st.get("decimal").and_then(Value::as_bool).unwrap_or(false),
                options: if kind == Kind::Sources { strings(st, "placeholders") } else { strings(st, "options") },
                labels: strings(st, "labels"),
                columns: st
                    .get("columns")
                    .and_then(Value::as_array)
                    .map(|a| {
                        a.iter()
                            .map(|c| ColumnSchema {
                                heading: str_of(c, "heading"),
                                group: str_of(c, "group"),
                                samples: strings(c, "samples"),
                                warning: str_of(c, "warning"),
                            })
                            .collect()
                    })
                    .unwrap_or_default(),
                source: str_of(st, "source"),
                removes: str_of(st, "removes"),
                url: str_of(st, "url"),
                needs: str_of(st, "needs"),
                needs_source: str_of(st, "needsSource"),
            });
        }
        if settings.is_empty() {
            continue;
        }
        out.push(SectionSchema {
            label: str_of(sec, "label"),
            description: str_of(sec, "description"),
            folded: sec.get("folded").and_then(Value::as_bool).unwrap_or(false),
            columns: strings(sec, "columns"),
            layout: sec.get("layout").and_then(Value::as_str).unwrap_or("list").to_string(),
            settings,
        });
    }
    if out.is_empty() {
        None
    } else {
        Some(out)
    }
}

pub fn values(home: &Path, id: &str) -> Map<String, Value> {
    read_json(&config_dir(home).join(format!("{id}.json")))
}

/// Saves one value, keeping everything else in the file as it is on disk now.
pub fn save_value(home: &Path, id: &str, key: &str, value: Value) -> Result<(), String> {
    if id != CORE_SETTINGS && !valid_id(id) {
        return Err(format!("invalid plugin id {id}"));
    }
    let path = config_dir(home).join(format!("{id}.json"));
    let mut map = read_json_strict(&path)?;
    map.insert(key.to_string(), value);
    write_json(&path, &map)
}

/// Puts a plugin's settings back to their defaults: an empty values file (keys are kept
/// elsewhere, in prism.sources.json, so they stay).
pub fn reset_values(home: &Path, id: &str) -> Result<(), String> {
    if id != CORE_SETTINGS && !valid_id(id) {
        return Err(format!("invalid plugin id {id}"));
    }
    write_json(&config_dir(home).join(format!("{id}.json")), &Map::new())
}

/// Asks the running game to press a button setting.
pub fn press(home: &Path, id: &str, key: &str) -> Result<(), String> {
    if id != CORE_SETTINGS && !valid_id(id) {
        return Err(format!("invalid plugin id {id}"));
    }
    if key.contains(['/', '\\', '.']) {
        return Err(format!("invalid setting key {key}"));
    }
    let dir = config_dir(home).join("actions");
    fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
    fs::write(dir.join(format!("{id}@{key}")), b"").map_err(|e| e.to_string())
}

/// "#AARRGGBB" or a number -> 0xAARRGGBB.
pub fn parse_color(v: &Value) -> Option<u32> {
    if let Some(n) = v.as_i64() {
        return Some(n as u32);
    }
    let s = v.as_str()?.trim().trim_start_matches('#');
    let s = if s.len() == 6 { format!("FF{s}") } else { s.to_string() };
    u32::from_str_radix(&s, 16).ok().filter(|_| s.len() == 8)
}

pub fn color_string(argb: u32) -> String {
    format!("#{argb:08X}")
}

// ------------------------------------------------------------------ sources and keys
//
// config\prism.sources.json {"keys": {id: "dpapi:<base64>"}, "off": [ids]} holds the player's API
// keys, encrypted for this Windows user (the agent decrypts them inside the game the same way).
// config\prism.sources.state.json is written by the core: the sources plugins use and how each
// key's last test went. Keys are never read back here.

/// One source, as the core last saw it.
#[derive(Clone, Debug, Default)]
pub struct SourceState {
    pub id: String,
    pub label: String,
    pub what: String,
    /// what each plugin uses it for (plugin name, what), when they say
    pub whats: Vec<(String, String)>,
    pub host: String,
    pub needs_key: bool,
    pub has_key: bool,
    pub enabled: bool,
    pub can_test: bool,
    /// the plugins that use it
    pub users: Vec<String>,
    /// last test: Some(true) works, Some(false) failed, None not tested
    pub ok: Option<bool>,
    pub status: String,
}

fn source_id(id: &str) -> bool {
    !id.is_empty()
        && id.len() <= 64
        && id.chars().all(|c| c.is_ascii_alphanumeric() || c == '_' || c == '-')
        && !id.starts_with(['-', '_'])
}

/// The sources the core wrote (None before Prism ever ran in a game).
pub fn sources(home: &Path) -> Option<Vec<SourceState>> {
    let path = config_dir(home).join("prism.sources.state.json");
    if !path.exists() {
        return None;
    }
    let root = read_json(&path);
    let list = root.get("sources").and_then(Value::as_array).cloned().unwrap_or_default();
    let s = |v: &Value, k: &str| v.get(k).and_then(Value::as_str).unwrap_or("").to_string();
    let b = |v: &Value, k: &str| v.get(k).and_then(Value::as_bool).unwrap_or(false);
    Some(
        list.iter()
            .filter(|v| source_id(&s(v, "id")))
            .map(|v| SourceState {
                id: s(v, "id"),
                label: s(v, "label"),
                what: s(v, "what"),
                whats: v
                    .get("whats")
                    .and_then(Value::as_object)
                    .map(|m| m.iter().filter_map(|(k, x)| Some((k.clone(), x.as_str()?.to_string()))).collect())
                    .unwrap_or_default(),
                host: s(v, "host"),
                needs_key: b(v, "needsKey"),
                has_key: b(v, "hasKey"),
                enabled: v.get("enabled").and_then(Value::as_bool).unwrap_or(true),
                can_test: b(v, "canTest"),
                users: v
                    .get("users")
                    .and_then(Value::as_array)
                    .map(|a| a.iter().filter_map(|x| x.as_str().map(String::from)).collect())
                    .unwrap_or_default(),
                ok: v.get("ok").and_then(Value::as_bool),
                status: s(v, "status"),
            })
            .collect(),
    )
}

fn sources_path(home: &Path) -> PathBuf {
    config_dir(home).join("prism.sources.json")
}

/// Saves a key (encrypted; "" removes it). The game picks it up and tests it.
pub fn save_key(home: &Path, id: &str, key: &str) -> Result<(), String> {
    if !source_id(id) {
        return Err(format!("invalid source {id}"));
    }
    let key = key.trim();
    let path = sources_path(home);
    let mut map = read_json_strict(&path)?;
    let mut keys = map.get("keys").and_then(Value::as_object).cloned().unwrap_or_default();
    if key.is_empty() {
        keys.remove(id);
    } else {
        keys.insert(id.to_string(), Value::String(hide_key(key)?));
    }
    map.insert("keys".into(), Value::Object(keys));
    write_json(&path, &map)
}

/// Ids of the sources with a key saved (whether or not the game has seen them yet).
pub fn saved_keys(home: &Path) -> Vec<String> {
    read_json(&sources_path(home))
        .get("keys")
        .and_then(Value::as_object)
        .map(|m| m.keys().cloned().collect())
        .unwrap_or_default()
}

/// Turns a source on or off for every plugin.
pub fn set_source_enabled(home: &Path, id: &str, on: bool) -> Result<(), String> {
    if !source_id(id) {
        return Err(format!("invalid source {id}"));
    }
    let path = sources_path(home);
    let mut map = read_json_strict(&path)?;
    let mut off: Vec<Value> = map.get("off").and_then(Value::as_array).cloned().unwrap_or_default();
    off.retain(|v| v.as_str() != Some(id));
    if !on {
        off.push(Value::String(id.to_string()));
    }
    map.insert("off".into(), Value::Array(off));
    write_json(&path, &map)
}

/// Asks the running game to test one key (`Some(id)`) or all of them.
pub fn test_keys(home: &Path, id: Option<&str>) -> Result<(), String> {
    let name = match id {
        Some(id) if source_id(id) => format!("test.{id}"),
        Some(id) => return Err(format!("invalid source {id}")),
        None => "test".into(),
    };
    let dir = config_dir(home).join("actions");
    fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
    fs::write(dir.join(format!("prism.sources@{name}")), b"").map_err(|e| e.to_string())
}

/// "dpapi:<base64>" on Windows; "plain:<base64>" elsewhere (only for trying the app on Linux).
fn hide_key(key: &str) -> Result<String, String> {
    if cfg!(windows) {
        crate::secret::crypt(key.as_bytes(), true)
            .map(|b| format!("dpapi:{}", base64(&b)))
            .ok_or_else(|| "Windows couldn't encrypt the key".to_string())
    } else {
        Ok(format!("plain:{}", base64(key.as_bytes())))
    }
}

fn base64(data: &[u8]) -> String {
    const T: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut out = String::with_capacity(data.len().div_ceil(3) * 4);
    for chunk in data.chunks(3) {
        let n = (chunk[0] as u32) << 16 | (*chunk.get(1).unwrap_or(&0) as u32) << 8 | *chunk.get(2).unwrap_or(&0) as u32;
        for i in 0..4 {
            if i <= chunk.len() {
                out.push(T[(n >> (18 - 6 * i) & 63) as usize] as char);
            } else {
                out.push('=');
            }
        }
    }
    out
}

#[cfg(test)]
mod source_tests {
    #[test]
    fn builtins_found_in_the_jar() {
        let names = super::builtin_names(["prism/x.class", "builtin/stats.plugin", "builtin/nicks.plugin", "builtin/a/b.plugin", "builtin/.plugin"].into_iter());
        assert_eq!(names, ["stats", "nicks"]);
    }

    #[test]
    fn base64_matches_java() {
        assert_eq!(super::base64(b"key"), "a2V5");
        assert_eq!(super::base64(b"ke"), "a2U=");
        assert_eq!(super::base64(b"k"), "aw==");
    }

    #[test]
    fn keys_saved_removed_and_switched_off() {
        let home = std::env::temp_dir().join(format!("prism-keys-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&home);
        super::save_key(&home, "hypixel", " abc ").unwrap();
        super::set_source_enabled(&home, "urchin", false).unwrap();
        let text = std::fs::read_to_string(home.join("config").join("prism.sources.json")).unwrap();
        let stored = if cfg!(windows) { "\"hypixel\": \"dpapi:" } else { "\"hypixel\": \"plain:YWJj\"" };
        assert!(text.contains(stored), "{text}");
        assert!(text.contains("\"urchin\""), "{text}");
        assert_eq!(super::saved_keys(&home), ["hypixel"]);
        super::save_key(&home, "hypixel", "").unwrap();
        assert!(super::saved_keys(&home).is_empty());
        super::set_source_enabled(&home, "urchin", true).unwrap();
        let text = std::fs::read_to_string(home.join("config").join("prism.sources.json")).unwrap();
        assert!(!text.contains("hypixel") && !text.contains("urchin"), "{text}");
        assert!(super::save_key(&home, "../x", "k").is_err());
        super::test_keys(&home, Some("hypixel")).unwrap();
        assert!(home.join("config").join("actions").join("prism.sources@test.hypixel").exists());
        let _ = std::fs::remove_dir_all(&home);
    }

    #[test]
    fn setup_only_for_new_players() {
        let home = std::env::temp_dir().join(format!("prism-setup-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&home);
        assert!(!super::load_settings(&home).setup_done, "a new player gets the setup");
        std::fs::create_dir_all(home.join("config")).unwrap();
        std::fs::write(home.join("config").join("prism.json"), "{}").unwrap();
        assert!(super::load_settings(&home).setup_done, "someone who used Prism before doesn't");
        let mut s = super::load_settings(&home);
        s.setup_done = false;
        super::save_settings(&home, &s).unwrap();
        assert!(!super::load_settings(&home).setup_done, "Run setup again sticks until it's done");
        let _ = std::fs::remove_dir_all(&home);
    }
}
