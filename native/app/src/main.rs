//! Prism desktop app: finds games, injects Prism (by hand or automatically into 1.8.9 games),
//! lists plugins (on/off and their settings) and shows the log.
#![cfg_attr(windows, windows_subsystem = "windows")]

mod catalog;
mod files;
mod icons;
mod keys;
mod launch;
mod pages;
mod report;
#[path = "../../shared/secret.rs"]
mod secret;
mod settings_ui;
mod theme;
mod update;
mod widgets;

use eframe::egui;
use prism_inject::GameProcess;
use std::collections::{HashMap, HashSet};
use serde_json::{Map, Value};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{mpsc, Arc};
use std::time::{Duration, Instant};

/// Wait after a Lunar window appears before auto-injecting (the agent also waits for the game).
const AUTO_DELAY: Duration = Duration::from_secs(3);
/// How often the app looks for a new release (and once at start).
const UPDATE_EVERY: Duration = Duration::from_secs(60 * 60);
/// Coming back to the window checks again when the last check is older than this.
const UPDATE_ON_FOCUS: Duration = Duration::from_secs(10 * 60);

fn main() -> eframe::Result<()> {
    safe_dll_search();
    if !single_instance() {
        return Ok(());
    }
    if std::env::args().any(|a| a == update::UPDATED_ARG) {
        // the old exe waits for this window before it exits; cleaning up comes after
        JUST_UPDATED.store(true, Ordering::SeqCst);
    } else if let Ok(exe) = std::env::current_exe() {
        update::clean_up(exe);
    }
    let options = eframe::NativeOptions {
        viewport: egui::ViewportBuilder::default()
            .with_title("Prism")
            .with_icon(std::sync::Arc::new(theme::icon()))
            .with_inner_size([940.0, 640.0])
            .with_min_inner_size([720.0, 480.0]),
        ..Default::default()
    };
    // a crash or a window that can't open leaves a line in app.log (there's no console)
    std::panic::set_hook(Box::new(|info| {
        files::app_log(&files::home(), &format!("crashed: {info}"));
    }));
    let r = eframe::run_native("Prism", options, Box::new(|cc| Ok(Box::new(App::new(cc)))));
    if let Err(e) = &r {
        files::app_log(&files::home(), &format!("couldn't open the window: {e}"));
        message_box(&format!("Prism couldn't open its window: {e}\n\nUpdating your graphics driver usually fixes this."));
    }
    r
}

#[cfg(windows)]
fn message_box(text: &str) {
    use windows_sys::Win32::UI::WindowsAndMessaging::{MessageBoxW, MB_ICONERROR, MB_OK};
    let wide = |s: &str| s.encode_utf16().chain(std::iter::once(0)).collect::<Vec<u16>>();
    let (text, title) = (wide(text), wide("Prism"));
    unsafe { MessageBoxW(std::ptr::null_mut(), text.as_ptr(), title.as_ptr(), MB_OK | MB_ICONERROR) };
}

#[cfg(not(windows))]
fn message_box(text: &str) {
    eprintln!("{text}");
}

enum Job {
    Injected(u32, Result<(), String>),
    UpdateChecked(Result<Option<update::Release>, String>),
    /// why the new exe couldn't be put in place
    Updated(update::Release, String),
    /// a line for the status bar while updating
    Status(String),
    /// why the new exe didn't come up (when it did, this one has exited)
    HandedOver(String),
    Catalog(Result<Vec<catalog::Entry>, String>),
    /// plugin id, and whether its jar is in the plugins folder now
    Installed(String, Result<(), String>),
    /// the bug report went (or why not)
    Reported(Result<(), String>),
}

/// What the plugin catalog offers for one plugin.
enum Offer {
    Install,
    Update,
    Installed,
    NeedsPrism(String),
}

/// A click on a plugin from the catalog or in the plugins list.
enum PluginAction {
    Install(Box<catalog::Entry>),
    Remove(String),
}

/// What the refresh thread reads from disk and the system, so the UI never waits on it.
struct Snapshot {
    /// when reading started; dropped if the app wrote a file after this
    taken: Instant,
    games: Vec<GameProcess>,
    plugins: Vec<files::PluginFile>,
    disabled: Vec<String>,
    untrusted: Vec<String>,
    schemas: HashMap<String, Vec<files::SectionSchema>>,
    values: HashMap<String, Map<String, Value>>,
    sources: Option<Vec<files::SourceState>>,
    log: String,
    app_log: String,
    /// each game's line from the agent (bin\status-<pid>): "starting", "started", "failed: …", "stayed loaded"
    agent: HashMap<u32, String>,
    /// each game window's icon (its client's logo), once read
    icons: HashMap<u32, Arc<Icon>>,
}

/// A window icon as RGBA: (width, height, pixels).
type Icon = (usize, usize, Vec<u8>);

/// Window icons already read (None: not set yet, asked again a little later).
type IconCache = HashMap<u32, (Option<Arc<Icon>>, Instant)>;

impl Snapshot {
    fn read(home: &std::path::Path, icon_cache: &mut IconCache) -> Snapshot {
        let taken = Instant::now();
        #[allow(unused_mut)]
        let mut games = prism_inject::list_games();
        // debug builds only: made-up games, for trying the app's pages without Windows
        // ("title|injected|build" separated by ';')
        #[cfg(debug_assertions)]
        if let Ok(fake) = std::env::var("PRISM_PREVIEW_GAMES") {
            games = fake
                .split(';')
                .filter(|g| !g.is_empty())
                .enumerate()
                .map(|(i, g)| {
                    let mut f = g.split('|');
                    let title = f.next().unwrap_or_default().to_string();
                    let injected = f.next() == Some("1");
                    let build = f.next().filter(|b| !b.is_empty()).map(str::to_string);
                    let problem = f.next().filter(|p| !p.is_empty()).map(str::to_string);
                    GameProcess { pid: 1000 + i as u32, title, injected, build, exe: None, problem }
                })
                .collect();
        }
        // built-ins first (they ship inside Prism), then the plugins folder
        let mut plugins = files::builtins();
        plugins.extend(files::plugins(home));
        let disabled = files::disabled(home);
        let untrusted = files::untrusted(home);
        let mut schemas = HashMap::new();
        let mut values = HashMap::new();
        let ids = plugins.iter().filter_map(|p| p.id.clone());
        for id in std::iter::once(files::CORE_SETTINGS.to_string()).chain(ids) {
            if let Some(s) = files::schema(home, &id) {
                values.insert(id.clone(), files::values(home, &id));
                schemas.insert(id, s);
            }
        }
        // prism.log once the core runs; agent.log when it's newer (e.g. the core failed to start)
        let name = match (files::log_modified(home, "prism.log"), files::log_modified(home, "agent.log")) {
            (Some(p), Some(a)) if a > p => "agent.log",
            (None, Some(_)) => "agent.log",
            _ => "prism.log",
        };
        let log = files::log_tail(home, name, 200);
        let sources = files::sources(home);
        let agent = files::agent_status(home, &games.iter().map(|g| g.pid).collect::<Vec<_>>());
        let app_log = files::log_tail(home, "app.log", 200);
        icon_cache.retain(|pid, _| games.iter().any(|g| g.pid == *pid));
        for g in &games {
            let stale = icon_cache.get(&g.pid).is_none_or(|(icon, at)| icon.is_none() && at.elapsed() > Duration::from_secs(5));
            if stale {
                icon_cache.insert(g.pid, (prism_inject::window_icon(g.pid).map(Arc::new), Instant::now()));
            }
        }
        let icons = icon_cache.iter().filter_map(|(pid, (icon, _))| icon.clone().map(|i| (*pid, i))).collect();
        Snapshot { taken, games, plugins, disabled, untrusted, schemas, values, sources, log, app_log, agent, icons }
    }
}

fn update_source() -> update::Source {
    // debug builds only: a local test server instead of GitHub
    #[cfg(debug_assertions)]
    if let (Ok(api), Ok(downloads)) = (std::env::var("PRISM_UPDATE_API"), std::env::var("PRISM_UPDATE_DOWNLOADS")) {
        // a test key (hex) for a local release; the built-in key otherwise
        let key = std::env::var("PRISM_UPDATE_KEY").ok().and_then(|h| {
            let b: Vec<u8> = (0..h.len() / 2).filter_map(|i| u8::from_str_radix(h.get(i * 2..i * 2 + 2)?, 16).ok()).collect();
            b.try_into().ok()
        });
        return update::Source { api, downloads, key: key.unwrap_or(update::UPDATE_KEY) };
    }
    update::Source::github()
}

fn catalog_source() -> catalog::Source {
    // debug builds only: a local test server instead of the website
    #[cfg(debug_assertions)]
    if let (Ok(url), Ok(downloads)) = (std::env::var("PRISM_CATALOG"), std::env::var("PRISM_CATALOG_DOWNLOADS")) {
        return catalog::Source { url, downloads };
    }
    catalog::Source::website()
}

/// Looks for a new release now and every hour while `enabled`; sooner when asked
/// (`true` = asked by a click, which checks even when checks are off).
fn spawn_update_checker(jobs: mpsc::Sender<Job>, enabled: Arc<AtomicBool>, ctx: egui::Context) -> mpsc::Sender<bool> {
    let (ask_tx, ask_rx) = mpsc::channel::<bool>();
    std::thread::spawn(move || {
        let mut forced = false;
        loop {
            if forced || enabled.load(Ordering::Relaxed) {
                let found = update::check(&update_source(), env!("CARGO_PKG_VERSION"));
                if jobs.send(Job::UpdateChecked(found)).is_err() {
                    return;
                }
                ctx.request_repaint();
            }
            forced = match ask_rx.recv_timeout(UPDATE_EVERY) {
                Ok(f) => std::iter::once(f).chain(ask_rx.try_iter()).any(|f| f),
                Err(mpsc::RecvTimeoutError::Timeout) => false,
                Err(mpsc::RecvTimeoutError::Disconnected) => return,
            };
        }
    });
    ask_tx
}

/// Reads a snapshot every 2 seconds, or sooner when asked.
fn spawn_refresher(home: PathBuf, ctx: egui::Context) -> (mpsc::Sender<()>, mpsc::Receiver<Snapshot>) {
    let (ask_tx, ask_rx) = mpsc::channel::<()>();
    let (snap_tx, snap_rx) = mpsc::channel();
    let mut icon_cache = IconCache::new();
    std::thread::spawn(move || loop {
        // a bad jar or file must not end this thread (the app would freeze on a stale list)
        let snap = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| Snapshot::read(&home, &mut icon_cache)));
        if let Ok(snap) = snap {
            if snap_tx.send(snap).is_err() {
                return;
            }
        }
        ctx.request_repaint();
        match ask_rx.recv_timeout(Duration::from_secs(2)) {
            Ok(()) => while ask_rx.try_recv().is_ok() {},
            Err(mpsc::RecvTimeoutError::Timeout) => {}
            Err(mpsc::RecvTimeoutError::Disconnected) => return,
        }
    });
    (ask_tx, snap_rx)
}

struct App {
    home: PathBuf,
    install: Result<files::Install, String>,
    settings: files::Settings,
    games: Vec<GameProcess>,
    /// each game window's icon, and the texture made from it
    icons: HashMap<u32, Arc<Icon>>,
    icon_textures: HashMap<u32, egui::TextureHandle>,
    /// the built-in logos' textures, by client name
    logo_textures: HashMap<String, egui::TextureHandle>,
    /// plugins' own icon pictures' textures, by picture key
    picture_textures: HashMap<String, egui::TextureHandle>,
    plugins: Vec<files::PluginFile>,
    /// plugin ids switched off
    disabled: Vec<String>,
    /// plugin ids kept off since they aren't from the catalog
    untrusted: Vec<String>,
    /// plugin id -> settings layout and values (from config\)
    schemas: HashMap<String, Vec<files::SectionSchema>>,
    values: HashMap<String, Map<String, Value>>,
    /// the sources plugins use (from config\prism.sources.state.json), None before Prism ever ran
    sources: Option<Vec<files::SourceState>>,
    /// source id -> key being pasted (cleared once saved)
    key_edits: HashMap<String, String>,
    /// what's typed in the sidebar's search box; results replace the page while it isn't empty
    search: String,
    /// the page shown, and since when (pages fade in)
    page: pages::Page,
    page_at: Instant,
    /// the menu's theme, which the app follows
    theme: theme::Theme,
    edit: settings_ui::EditState,
    log: String,
    status: Option<(String, bool)>,
    /// the status last drawn, and when it changed (good news fades out)
    status_seen: Option<(String, bool)>,
    status_at: Instant,
    /// last time the app wrote a file the refresher reads
    last_write: Instant,
    refresh_tx: mpsc::Sender<()>,
    snap_rx: mpsc::Receiver<Snapshot>,
    /// games asked to unload, until they show as not injected
    unloading: HashSet<u32>,
    /// pid -> when its window was first seen (for the auto-inject delay)
    first_seen: HashMap<u32, Instant>,
    /// pids we already tried to auto-inject (never retried automatically)
    auto_tried: HashSet<u32>,
    busy: HashSet<u32>,
    /// games being reloaded: unloading, then injected again with this build
    reloading: HashSet<u32>,
    /// the agent's line per game (see Snapshot::agent)
    agent: HashMap<u32, String>,
    /// app.log's tail, and whether the Log page shows it instead of the game's log
    app_log: String,
    log_app: bool,
    jobs_tx: mpsc::Sender<Job>,
    jobs_rx: mpsc::Receiver<Job>,
    /// the running exe (what an update replaces)
    exe: Option<PathBuf>,
    check_updates: Arc<AtomicBool>,
    check_now: mpsc::Sender<bool>,
    /// when the last update check was asked for or finished
    update_at: Instant,
    /// a check asked for by clicking the version is running (its result goes in the status line)
    update_clicked: bool,
    /// the window had focus last frame
    focused: bool,
    /// a newer release
    update: Option<update::Release>,
    /// bytes downloaded while updating
    downloading: Option<Arc<AtomicU64>>,
    /// last check failed (shown on hover only: being offline is normal)
    update_error: Option<String>,
    /// release notes of the version just updated to, until dismissed
    whats_new: Option<Vec<String>>,
    /// plugins approved on the website, once loaded
    catalog: Option<Vec<catalog::Entry>>,
    catalog_error: Option<String>,
    catalog_loading: bool,
    catalog_at: Option<Instant>,
    /// plugin ids being downloaded
    installing: HashSet<String>,
    /// the plugin file whose Remove was clicked once (a second click removes it)
    confirm_remove: Option<String>,
    confirm_reset: Option<String>,
    /// sources with a key saved (the setup shows "Key saved" before the game has seen them)
    saved_keys: HashSet<String>,
    /// the Report a bug window, while open
    report: Option<Report>,
}

/// The Report a bug window: the note being typed, and how sending went.
#[derive(Default)]
struct Report {
    note: String,
    sending: bool,
    error: Option<String>,
}

impl App {
    fn new(cc: &eframe::CreationContext) -> Self {
        theme::install_fonts(&cc.egui_ctx);
        let theme = theme::Theme::named("Classic");
        theme::apply(&cc.egui_ctx, &theme);
        let home = files::home();
        let install = files::install(&home);
        let settings = files::load_settings(&home);
        let (jobs_tx, jobs_rx) = mpsc::channel();
        let (refresh_tx, snap_rx) = spawn_refresher(home.clone(), cc.egui_ctx.clone());
        let check_updates = Arc::new(AtomicBool::new(settings.check_updates));
        let check_now = spawn_update_checker(jobs_tx.clone(), check_updates.clone(), cc.egui_ctx.clone());
        let whats_new = update::whats_new(&home).map(|n| update::note_lines(&n));
        files::app_log(&home, &format!("Prism app {} started", env!("CARGO_PKG_VERSION")));
        let setup_done = settings.setup_done;
        let saved_keys = files::saved_keys(&home).into_iter().collect();
        let mut app = App {
            home,
            install,
            settings,
            games: Vec::new(),
            icons: HashMap::new(),
            icon_textures: HashMap::new(),
            logo_textures: HashMap::new(),
            picture_textures: HashMap::new(),
            plugins: Vec::new(),
            disabled: Vec::new(),
            untrusted: Vec::new(),
            schemas: HashMap::new(),
            values: HashMap::new(),
            sources: None,
            key_edits: HashMap::new(),
            search: String::new(),
            page: if setup_done { pages::Page::Home } else { pages::Page::Setup(0) },
            page_at: Instant::now(),
            theme,
            edit: Default::default(),
            log: String::new(),
            status: None,
            status_seen: None,
            status_at: Instant::now(),
            last_write: Instant::now(),
            refresh_tx,
            snap_rx,
            unloading: HashSet::new(),
            first_seen: HashMap::new(),
            auto_tried: HashSet::new(),
            busy: HashSet::new(),
            reloading: HashSet::new(),
            agent: HashMap::new(),
            app_log: String::new(),
            log_app: false,
            jobs_tx,
            jobs_rx,
            exe: std::env::current_exe().ok(),
            check_updates,
            check_now,
            update_at: Instant::now(),
            update_clicked: false,
            focused: true,
            update: None,
            downloading: None,
            update_error: None,
            whats_new,
            catalog: None,
            catalog_error: None,
            catalog_loading: false,
            catalog_at: None,
            installing: HashSet::new(),
            confirm_remove: None,
            confirm_reset: None,
            saved_keys,
            report: None,
        };
        // so installed plugins can show "Update to …"
        if app.settings.check_updates {
            app.load_catalog();
        }
        app
    }

    fn refresh(&self) {
        let _ = self.refresh_tx.send(());
    }

    /// Loads the plugin catalog on a background thread.
    fn load_catalog(&mut self) {
        if self.catalog_loading {
            return;
        }
        self.catalog_loading = true;
        let tx = self.jobs_tx.clone();
        std::thread::spawn(move || {
            let _ = tx.send(Job::Catalog(catalog::fetch(&catalog_source())));
        });
    }

    /// What the catalog offers for `entry`, given the installed plugins.
    fn offer(&self, entry: &catalog::Entry) -> Offer {
        if catalog::needs_newer_prism(entry) {
            return Offer::NeedsPrism(entry.prism.clone().unwrap_or_default());
        }
        match self.plugins.iter().find(|p| p.id.as_deref() == Some(entry.id.as_str())) {
            None => Offer::Install,
            Some(p) if catalog::compare_versions(&entry.version, &p.version).is_some_and(|o| o.is_gt()) => Offer::Update,
            Some(_) => Offer::Installed,
        }
    }

    fn send_report(&mut self, ctx: &egui::Context) {
        let Some(rep) = self.report.as_mut() else { return };
        rep.sending = true;
        rep.error = None;
        let (home, note, tx, ctx) = (self.home.clone(), rep.note.trim().to_string(), self.jobs_tx.clone(), ctx.clone());
        std::thread::spawn(move || {
            let _ = tx.send(Job::Reported(report::send(&home, &note)));
            ctx.request_repaint();
        });
    }

    fn install_plugin(&mut self, entry: catalog::Entry) {
        let existing = self.plugins.iter().find(|p| p.id.as_deref() == Some(entry.id.as_str())).map(|p| p.file.clone());
        let dir = self.home.join("plugins");
        let tx = self.jobs_tx.clone();
        self.installing.insert(entry.id.clone());
        std::thread::spawn(move || {
            let r = catalog::install(&entry, &dir, existing.as_deref());
            let _ = tx.send(Job::Installed(entry.id, r));
        });
    }

    fn apply(&mut self, snap: Snapshot) {
        if snap.taken < self.last_write {
            // may hold values from before our own write; a newer one is on its way
            self.refresh();
            return;
        }
        let now = Instant::now();
        let live: HashSet<u32> = snap.games.iter().map(|g| g.pid).collect();
        self.first_seen.retain(|pid, _| live.contains(pid));
        for g in &snap.games {
            if !self.first_seen.contains_key(&g.pid) {
                files::app_log(
                    &self.home,
                    &format!(
                        "game {}: \"{}\" exe={} 1.8.9={} injected={}",
                        g.pid,
                        g.title,
                        g.exe.as_deref().unwrap_or("?"),
                        g.is_189(),
                        g.build.as_deref().unwrap_or(if g.injected { "yes" } else { "no" })
                    ),
                );
            }
            self.first_seen.entry(g.pid).or_insert(now);
        }
        let injected: HashSet<u32> = snap.games.iter().filter(|g| g.injected).map(|g| g.pid).collect();
        // auto-inject is for games that never had Prism while the app watched: one unloaded by hand
        // (or injected before an update restarted the app) stays unloaded
        self.auto_tried.extend(injected.iter().copied());
        let before = self.unloading.len();
        let done: Vec<u32> = self.unloading.iter().copied().filter(|pid| !injected.contains(pid)).collect();
        self.unloading.retain(|pid| injected.contains(pid));
        if self.unloading.len() < before && self.unloading.is_empty() {
            self.status = Some(("Unloaded".into(), true));
        }
        self.reloading.retain(|pid| live.contains(pid));
        // a load that outlasted the inject call: done once the DLL is there (or the game is gone)
        self.busy.retain(|pid| live.contains(pid) && !injected.contains(pid));
        // Prism stayed in the game after an unload: nothing more will happen until it restarts
        self.unloading.retain(|pid| snap.agent.get(pid).map(String::as_str) != Some("stayed loaded"));
        self.reloading.retain(|pid| snap.agent.get(pid).map(String::as_str) != Some("stayed loaded"));
        for (pid, line) in &snap.agent {
            if self.agent.get(pid) != Some(line) {
                if let Some(why) = line.strip_prefix("failed: ") {
                    files::app_log(&self.home, &format!("game {pid}: Prism couldn't start: {why}"));
                    self.status = Some((format!("Prism couldn't start: {why}"), false));
                }
            }
        }
        self.agent = snap.agent;
        let reload: Vec<u32> = done.into_iter().filter(|pid| self.reloading.remove(pid) && live.contains(pid)).collect();
        self.games = snap.games;
        self.icons = snap.icons;
        self.plugins = snap.plugins;
        self.disabled = snap.disabled;
        self.untrusted = snap.untrusted;
        self.schemas = snap.schemas;
        self.values = snap.values;
        self.sources = snap.sources;
        self.log = snap.log;
        self.app_log = snap.app_log;
        for pid in reload {
            self.inject(pid);
        }
    }

    /// Unloads the older Prism in a game and injects this one once it's gone.
    fn reload(&mut self, pid: u32) {
        self.reloading.insert(pid);
        self.unload(pid);
        if !self.unloading.contains(&pid) {
            self.reloading.remove(&pid);
        }
    }

    /// Downloads the new release, puts it in place of this exe and starts it, all on a background
    /// thread: this window may be minimised or behind others and not repainting, so it can't be left
    /// to hand over. Once the new window is up this process exits.
    fn start_update(&mut self, ctx: &egui::Context) {
        let (Some(rel), Some(exe)) = (self.update.clone(), self.exe.clone()) else { return };
        let progress = Arc::new(AtomicU64::new(0));
        self.downloading = Some(progress.clone());
        self.status = None;
        let tx = self.jobs_tx.clone();
        let home = self.home.clone();
        let ctx = ctx.clone();
        std::thread::spawn(move || {
            let r = update::download(&rel, &exe, &progress).and_then(|new| {
                if let Err(e) = update::check_signer(&exe, &new) {
                    let _ = std::fs::remove_file(&new);
                    return Err(e);
                }
                update::swap(&exe, &new)
            });
            let job = match r {
                Ok(()) => {
                    files::app_log(&home, &format!("updated to {}, restarting", rel.version));
                    update::save_whats_new(&home, &rel.version, &rel.notes);
                    let _ = tx.send(Job::Status("Starting the new version…".into()));
                    ctx.request_repaint();
                    release_instance();
                    match update::hand_over(&exe, update::START_TIMEOUT) {
                        Ok(()) => std::process::exit(0),
                        Err(e) => Job::HandedOver(e),
                    }
                }
                Err(e) => Job::Updated(rel, e),
            };
            let _ = tx.send(job);
            ctx.request_repaint();
        });
    }

    fn inject(&mut self, pid: u32) {
        let Ok(install) = &self.install else { return };
        if self.busy.contains(&pid) {
            return;   // a second LoadLibrary would leave a DLL that can never unload
        }
        let dll = install.agent.clone();
        let tx = self.jobs_tx.clone();
        self.busy.insert(pid);
        std::thread::spawn(move || {
            let _ = tx.send(Job::Injected(pid, prism_inject::inject(pid, &dll)));
        });
    }

    fn unload(&mut self, pid: u32) {
        match prism_inject::request_unload(&self.home.join("bin"), pid) {
            Ok(()) => {
                self.unloading.insert(pid);
                self.status = Some(("Unloading…".into(), true));
                self.refresh();
            }
            Err(e) => self.status = Some((format!("Unload failed: {e}"), false)),
        }
    }

    fn auto_inject(&mut self) {
        if !self.settings.auto_inject || self.install.is_err() {
            return;
        }
        let due: Vec<u32> = self
            .games
            .iter()
            .filter(|g| g.is_189() && g.problem.is_none() && !g.injected && !self.busy.contains(&g.pid) && !self.auto_tried.contains(&g.pid))
            .filter(|g| {
                self.first_seen
                    .get(&g.pid)
                    .is_some_and(|t| t.elapsed() >= AUTO_DELAY)
            })
            .map(|g| g.pid)
            .collect();
        for pid in due {
            files::app_log(&self.home, &format!("auto-inject {pid}"));
            self.auto_tried.insert(pid);
            self.inject(pid);
        }
    }
}

impl eframe::App for App {
    fn update(&mut self, ctx: &egui::Context, _frame: &mut eframe::Frame) {
        if JUST_UPDATED.swap(false, Ordering::SeqCst) {
            if let Some(exe) = self.exe.clone() {
                update::confirm_started(&exe);
                update::clean_up(exe);
            }
        }
        while let Ok(job) = self.jobs_rx.try_recv() {
            match job {
                Job::Injected(pid, r) => {
                    files::app_log(&self.home, &format!("inject {pid}: {}", r.as_ref().err().map_or("ok", |e| e.as_str())));
                    // still loading (antivirus scan): stays busy until the DLL shows up or the game
                    // closes, so nothing can load it a second time meanwhile
                    if !r.as_ref().is_err_and(|e| e == prism_inject::STILL_LOADING) {
                        self.busy.remove(&pid);
                    }
                    self.status = Some(match r {
                        Ok(()) => ("Injected".into(), true),
                        Err(e) => (format!("Inject failed: {e}"), false),
                    });
                    self.refresh();
                }
                Job::Catalog(r) => {
                    self.catalog_loading = false;
                    self.catalog_at = Some(Instant::now());
                    match r {
                        Ok(list) => {
                            self.catalog = Some(list);
                            self.catalog_error = None;
                        }
                        // only shown on Get plugins (offline is normal)
                        Err(e) => self.catalog_error = Some(e),
                    }
                }
                Job::Reported(r) => {
                    files::app_log(&self.home, &format!("bug report: {}", r.as_ref().err().map_or("sent", |e| e.as_str())));
                    match r {
                        Ok(()) => {
                            self.report = None;
                            self.status = Some(("Sent. Thanks for the report!".into(), true));
                        }
                        Err(e) => {
                            if let Some(rep) = self.report.as_mut() {
                                rep.sending = false;
                                rep.error = Some(e);
                            }
                        }
                    }
                }
                Job::Installed(id, r) => {
                    self.installing.remove(&id);
                    let name = self.catalog.iter().flatten().find(|e| e.id == id).map_or(id.clone(), |e| e.name.clone());
                    files::app_log(&self.home, &format!("install {id}: {}", r.as_ref().err().map_or("ok", |e| e.as_str())));
                    self.status = Some(match r {
                        Ok(()) => (format!("Installed {name}"), true),
                        Err(e) => (format!("Couldn't install {name}: {e}"), false),
                    });
                    self.refresh();
                }
                Job::UpdateChecked(r) => {
                    self.update_at = Instant::now();
                    // the plugins' "Update to" buttons come from the catalog: keep it about as fresh
                    if self.catalog_at.is_none_or(|t| t.elapsed() > Duration::from_secs(300)) {
                        self.load_catalog();
                    }
                    match r {
                        Ok(found) => {
                            self.update_error = None;
                            // never swap the offer while it's downloading
                            if self.downloading.is_none() {
                                self.update = found;
                            }
                        }
                        Err(e) => self.update_error = Some(e),
                    }
                    if std::mem::take(&mut self.update_clicked) {
                        self.status = Some(match (&self.update, &self.update_error) {
                            (Some(r), _) => (format!("Prism {} is available", r.version), true),
                            (None, Some(e)) => (format!("Couldn't check for updates: {e}"), false),
                            (None, None) => ("Prism is up to date".into(), true),
                        });
                    }
                }
                Job::Status(line) => self.status = Some((line, true)),
                Job::HandedOver(e) => {
                    // the new exe didn't come up: put the old one back and keep running
                    let back = self.exe.as_deref().map(update::roll_back);
                    files::app_log(&self.home, &format!("new version didn't start ({e}); rolled back: {back:?}"));
                    single_instance();
                    self.downloading = None;
                    self.status = Some((format!("Update failed: the new version didn't start ({e}). Your antivirus may have blocked it."), false));
                }
                Job::Updated(rel, e) => {
                    files::app_log(&self.home, &format!("update to {} failed: {e}", rel.version));
                    self.downloading = None;
                    self.status = Some((format!("Update failed: {e}"), false));
                }
            }
        }
        let mut fresh = false;
        while let Ok(snap) = self.snap_rx.try_recv() {
            self.apply(snap);
            fresh = true;
        }
        if fresh {
            self.auto_inject();
        }
        // the refresher wakes us on new data; this only keeps the auto-inject delay moving
        let waiting = self.settings.auto_inject
            && self.games.iter().any(|g| g.is_189() && g.problem.is_none() && !g.injected && !self.auto_tried.contains(&g.pid));
        if waiting {
            ctx.request_repaint_after(Duration::from_secs(1));
        }
        // back to the window after a while: look for a release again
        let focused = ctx.input(|i| i.focused);
        if focused && !self.focused && self.settings.check_updates && self.update_at.elapsed() >= UPDATE_ON_FOCUS {
            self.update_at = Instant::now();
            let _ = self.check_now.send(false);
        }
        self.focused = focused;

        self.draw(ctx);
    }
}

enum GameAction {
    Inject,
    Unload,
    Reload,
}

/// The single-instance mutex, closed before restarting so the new app can take it.
/// Started by the old exe after an update: tell it once the window is up.
static JUST_UPDATED: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);
#[cfg(windows)]
static INSTANCE: std::sync::atomic::AtomicPtr<std::ffi::c_void> = std::sync::atomic::AtomicPtr::new(std::ptr::null_mut());

/// Lets go of the single-instance lock, so the new exe can take it.
fn release_instance() {
    #[cfg(windows)]
    {
        let h = INSTANCE.swap(std::ptr::null_mut(), Ordering::SeqCst);
        if !h.is_null() {
            unsafe { windows_sys::Win32::Foundation::CloseHandle(h) };
        }
    }
}

/// False when another Prism window is already open (that one is brought to the front instead).
#[cfg(windows)]
fn single_instance() -> bool {
    use windows_sys::Win32::Foundation::{GetLastError, ERROR_ALREADY_EXISTS};
    use windows_sys::Win32::System::Threading::CreateMutexW;
    use windows_sys::Win32::UI::WindowsAndMessaging::{SetForegroundWindow, ShowWindow, SW_RESTORE};
    let name: Vec<u16> = "Local\\PrismApp".encode_utf16().chain([0]).collect();
    // kept open for the life of the process
    let handle = unsafe { CreateMutexW(std::ptr::null(), 0, name.as_ptr()) };
    if handle.is_null() || unsafe { GetLastError() } != ERROR_ALREADY_EXISTS {
        INSTANCE.store(handle, Ordering::SeqCst);
        return true;
    }
    if let Some(hwnd) = running_window() {
        unsafe {
            ShowWindow(hwnd, SW_RESTORE);
            SetForegroundWindow(hwnd);
        }
    }
    false
}

/// The other Prism's window: titled "Prism" and owned by a process running an exe with our name. A
/// title alone isn't enough (an Explorer window on a folder named Prism has it too).
#[cfg(windows)]
fn running_window() -> Option<windows_sys::Win32::Foundation::HWND> {
    use windows_sys::Win32::Foundation::{CloseHandle, BOOL, HWND, LPARAM};
    use windows_sys::Win32::System::Threading::{OpenProcess, QueryFullProcessImageNameW, PROCESS_QUERY_LIMITED_INFORMATION};
    use windows_sys::Win32::UI::WindowsAndMessaging::{EnumWindows, GetWindowTextW, GetWindowThreadProcessId};

    struct Search {
        exe: String,
        me: u32,
        found: HWND,
    }
    fn file_name(path: &str) -> String {
        path.rsplit(['\\', '/']).next().unwrap_or(path).to_ascii_lowercase()
    }
    unsafe extern "system" fn each(hwnd: HWND, data: LPARAM) -> BOOL {
        let search = &mut *(data as *mut Search);
        let mut title = [0u16; 16];
        let n = GetWindowTextW(hwnd, title.as_mut_ptr(), title.len() as i32);
        if n <= 0 || String::from_utf16_lossy(&title[..n as usize]) != "Prism" {
            return 1;
        }
        let mut pid = 0u32;
        GetWindowThreadProcessId(hwnd, &mut pid);
        if pid == 0 || pid == search.me {
            return 1;
        }
        let process = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, 0, pid);
        if process.is_null() {
            return 1;
        }
        let mut path = [0u16; 1024];
        let mut len = path.len() as u32;
        let ok = QueryFullProcessImageNameW(process, 0, path.as_mut_ptr(), &mut len) != 0;
        CloseHandle(process);
        if ok && file_name(&String::from_utf16_lossy(&path[..len as usize])) == search.exe {
            search.found = hwnd;
            return 0;   // stop
        }
        1
    }
    let exe = std::env::current_exe().ok()?;
    let mut search = Search { exe: file_name(&exe.to_string_lossy()), me: std::process::id(), found: std::ptr::null_mut() };
    unsafe { EnumWindows(Some(each), &mut search as *mut Search as LPARAM) };
    (!search.found.is_null()).then_some(search.found)
}

#[cfg(not(windows))]
fn single_instance() -> bool {
    true
}



/// DLLs loaded while running come from System32 (or a full path) only, never from the exe's folder,
/// which may be Downloads.
fn safe_dll_search() {
    #[cfg(windows)]
    unsafe {
        use windows_sys::Win32::System::LibraryLoader::{SetDefaultDllDirectories, LOAD_LIBRARY_SEARCH_SYSTEM32};
        SetDefaultDllDirectories(LOAD_LIBRARY_SEARCH_SYSTEM32);
    }
}

fn open_folder(path: &std::path::Path) {
    let _ = std::fs::create_dir_all(path);
    // by full path: a bare "explorer" is looked up in the exe's folder first
    #[cfg(windows)]
    let _ = std::process::Command::new(
        std::path::Path::new(&std::env::var_os("SystemRoot").unwrap_or_else(|| "C:\\Windows".into())).join("explorer.exe"),
    )
    .arg(path)
    .spawn();
    #[cfg(not(windows))]
    let _ = std::process::Command::new("xdg-open").arg(path).spawn();
}

