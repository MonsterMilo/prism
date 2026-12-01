//! The Prism folder (%APPDATA%\Prism): installing the agent + core, app settings, plugins,
//! plugin settings (config\), log.

use std::fs;
use std::io::Read;
use std::path::{Path, PathBuf};

static AGENT: &[u8] = include_bytes!(concat!(env!("OUT_DIR"), "/agent.bin"));
static CORE: &[u8] = include_bytes!(concat!(env!("OUT_DIR"), "/core.bin"));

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
        fs::write(&agent_path, &agent)
            .map_err(|e| format!("can't write {}: {e}", agent_path.display()))?;
    }
    if fs::read(&core_path).map(|d| d != core).unwrap_or(true) {
        fs::write(&core_path, &core)
            .map_err(|e| format!("can't write {}: {e}", core_path.display()))?;
    }
    // remove older builds (files still in use by a running game just stay until next time)
    if let Ok(rd) = fs::read_dir(&bin) {
        for e in rd.flatten() {
            let name = e.file_name().to_string_lossy().into_owned();
            let old = (name.starts_with("prism_agent-") || name.starts_with("prism-core-"))
                && !name.contains(&build);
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

// ------------------------------------------------------------------ settings

#[derive(Clone, PartialEq)]
pub struct Settings {
    pub auto_inject: bool,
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
    }
}

pub fn save_settings(home: &Path, s: &Settings) {
    let _ = fs::write(
        home.join("app.properties"),
        format!("auto_inject={}\n", s.auto_inject),
    );
}

// ------------------------------------------------------------------ plugins

pub struct PluginFile {
    pub file: String,
    /// From plugin.properties; None if the jar couldn't be read.
    pub id: Option<String>,
    pub name: String,
    pub version: String,
    pub error: Option<String>,
}

fn read_properties(jar: &Path) -> Result<Vec<(String, String)>, String> {
    let f = fs::File::open(jar).map_err(|e| e.to_string())?;
    let mut zip = zip::ZipArchive::new(f).map_err(|_| "not a valid jar".to_string())?;
    let mut entry = zip
        .by_name("plugin.properties")
        .map_err(|_| "no plugin.properties".to_string())?;
    let mut text = String::new();
    entry.read_to_string(&mut text).map_err(|e| e.to_string())?;
    Ok(text
        .lines()
        .filter(|l| !l.trim_start().starts_with('#'))
        .filter_map(|l| {
            l.split_once('=')
                .map(|(k, v)| (k.trim().to_string(), v.trim().to_string()))
        })
        .collect())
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
                out.push(PluginFile {
                    id: get("id"),
                    name: get("name")
                        .or_else(|| get("id"))
                        .unwrap_or_else(|| file.clone()),
                    version: get("version").unwrap_or_default(),
                    file,
                    error: None,
                });
            }
            Err(err) => out.push(PluginFile {
                id: None,
                name: file.clone(),
                version: String::new(),
                file,
                error: Some(err),
            }),
        }
    }
    out.sort_by(|a, b| a.name.to_lowercase().cmp(&b.name.to_lowercase()));
    out
}

/// The last `n` lines of the core's log.
pub fn log_tail(home: &Path, n: usize) -> String {
    let text = fs::read_to_string(home.join("logs").join("prism.log")).unwrap_or_default();
    let lines: Vec<&str> = text.lines().collect();
    lines[lines.len().saturating_sub(n)..].join("\n")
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

fn read_json(path: &Path) -> Map<String, Value> {
    fs::read_to_string(path)
        .ok()
        .and_then(|t| serde_json::from_str::<Value>(&t).ok())
        .and_then(|v| match v {
            Value::Object(m) => Some(m),
            _ => None,
        })
        .unwrap_or_default()
}

fn write_json(path: &Path, map: &Map<String, Value>) -> Result<(), String> {
    let dir = path.parent().ok_or("bad path")?;
    fs::create_dir_all(dir).map_err(|e| e.to_string())?;
    let mut text = serde_json::to_string_pretty(map).map_err(|e| e.to_string())?;
    text.push('\n');
    let tmp = path.with_extension("json.app-tmp");
    fs::write(&tmp, text).map_err(|e| format!("can't write {}: {e}", tmp.display()))?;
    fs::rename(&tmp, path).map_err(|e| format!("can't replace {}: {e}", path.display()))
}

/// Ids of plugins the player switched off.
pub fn disabled(home: &Path) -> Vec<String> {
    read_json(&config_dir(home).join("prism.json"))
        .get("disabled")
        .and_then(Value::as_array)
        .map(|a| a.iter().filter_map(|v| v.as_str().map(String::from)).collect())
        .unwrap_or_default()
}

pub fn set_enabled(home: &Path, id: &str, on: bool) -> Result<(), String> {
    let path = config_dir(home).join("prism.json");
    let mut map = read_json(&path);
    let mut list = disabled(home);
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
}

#[derive(Clone)]
pub struct SectionSchema {
    pub label: String,
    pub description: String,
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
                options: strings(st, "options"),
                labels: strings(st, "labels"),
            });
        }
        if settings.is_empty() {
            continue;
        }
        out.push(SectionSchema {
            label: str_of(sec, "label"),
            description: str_of(sec, "description"),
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
    let path = config_dir(home).join(format!("{id}.json"));
    let mut map = read_json(&path);
    map.insert(key.to_string(), value);
    write_json(&path, &map)
}

/// Asks the running game to press a button setting.
pub fn press(home: &Path, id: &str, key: &str) -> Result<(), String> {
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
