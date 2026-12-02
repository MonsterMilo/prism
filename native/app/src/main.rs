//! Prism desktop app: finds games, injects Prism (by hand or automatically into 1.8.9 games),
//! lists plugins (on/off and their settings) and shows the log.
#![cfg_attr(windows, windows_subsystem = "windows")]

mod catalog;
mod files;
mod keys;
mod settings_ui;
mod update;

use eframe::egui::{self, Color32, RichText};
use prism_inject::GameProcess;
use std::collections::{HashMap, HashSet};
use serde_json::{Map, Value};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{mpsc, Arc};
use std::time::{Duration, Instant};

const ACCENT: Color32 = Color32::from_rgb(0xb3, 0x7d, 0xff);
const GOOD: Color32 = Color32::from_rgb(0x6d, 0xd6, 0x8c);
const BAD: Color32 = Color32::from_rgb(0xff, 0x6b, 0x6b);
const MUTED: Color32 = Color32::from_rgb(0x9a, 0x94, 0xa8);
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
            .with_inner_size([520.0, 600.0])
            .with_min_inner_size([420.0, 420.0]),
        ..Default::default()
    };
    eframe::run_native("Prism", options, Box::new(|cc| Ok(Box::new(App::new(cc)))))
}

enum Job {
    Injected(u32, Result<(), String>),
    UpdateChecked(Result<Option<update::Release>, String>),
    /// the new exe is in place (or why not)
    Updated(update::Release, Result<(), String>),
    /// the new exe is up (this one exits), or why it didn't come up
    HandedOver(Result<(), String>),
    Catalog(Result<Vec<catalog::Entry>, String>),
    /// plugin id, and whether its jar is in the plugins folder now
    Installed(String, Result<(), String>),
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
    schemas: HashMap<String, Vec<files::SectionSchema>>,
    values: HashMap<String, Map<String, Value>>,
    log: String,
}

impl Snapshot {
    fn read(home: &std::path::Path) -> Snapshot {
        let taken = Instant::now();
        let games = prism_inject::list_games();
        let plugins = files::plugins(home);
        let disabled = files::disabled(home);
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
        Snapshot { taken, games, plugins, disabled, schemas, values, log }
    }
}

fn update_source() -> update::Source {
    // debug builds only: a local test server instead of GitHub
    #[cfg(debug_assertions)]
    if let (Ok(api), Ok(downloads)) = (std::env::var("PRISM_UPDATE_API"), std::env::var("PRISM_UPDATE_DOWNLOADS")) {
        return update::Source { api, downloads };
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
    std::thread::spawn(move || loop {
        // a bad jar or file must not end this thread (the app would freeze on a stale list)
        let snap = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| Snapshot::read(&home)));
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
    plugins: Vec<files::PluginFile>,
    /// plugin ids switched off
    disabled: Vec<String>,
    /// plugin id -> settings layout and values (from config\)
    schemas: HashMap<String, Vec<files::SectionSchema>>,
    values: HashMap<String, Map<String, Value>>,
    /// plugins whose settings are open
    expanded: HashSet<String>,
    edit: settings_ui::EditState,
    log: String,
    status: Option<(String, bool)>,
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
    /// the catalog is shown above the plugins list
    browsing: bool,
    /// plugin ids being downloaded
    installing: HashSet<String>,
    /// the plugin file whose Remove was clicked once (a second click removes it)
    confirm_remove: Option<String>,
}

impl App {
    fn new(cc: &eframe::CreationContext) -> Self {
        style(&cc.egui_ctx);
        let home = files::home();
        let install = files::install(&home);
        let settings = files::load_settings(&home);
        let (jobs_tx, jobs_rx) = mpsc::channel();
        let (refresh_tx, snap_rx) = spawn_refresher(home.clone(), cc.egui_ctx.clone());
        let check_updates = Arc::new(AtomicBool::new(settings.check_updates));
        let check_now = spawn_update_checker(jobs_tx.clone(), check_updates.clone(), cc.egui_ctx.clone());
        let whats_new = update::whats_new(&home).map(|n| update::note_lines(&n));
        files::app_log(&home, &format!("Prism app {} started", env!("CARGO_PKG_VERSION")));
        let mut app = App {
            home,
            install,
            settings,
            games: Vec::new(),
            plugins: Vec::new(),
            disabled: Vec::new(),
            schemas: HashMap::new(),
            values: HashMap::new(),
            expanded: HashSet::new(),
            edit: Default::default(),
            log: String::new(),
            status: None,
            last_write: Instant::now(),
            refresh_tx,
            snap_rx,
            unloading: HashSet::new(),
            first_seen: HashMap::new(),
            auto_tried: HashSet::new(),
            busy: HashSet::new(),
            reloading: HashSet::new(),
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
            browsing: false,
            installing: HashSet::new(),
            confirm_remove: None,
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

    /// The catalog: plugins approved on the website, each with Install, Update or why not.
    fn show_catalog(&mut self, ui: &mut egui::Ui) -> Option<PluginAction> {
        let mut action = None;
        if self.catalog_loading && self.catalog.is_none() {
            ui.horizontal(|ui| {
                ui.spinner();
                ui.label(RichText::new("Loading plugins…").color(MUTED));
            });
            return None;
        }
        if let Some(e) = self.catalog_error.clone() {
            let retry = ui
                .horizontal(|ui| {
                    ui.label(RichText::new(e).color(BAD));
                    ui.small_button("Retry").clicked()
                })
                .inner;
            if retry {
                self.catalog_error = None;
                self.load_catalog();
            }
        }
        let Some(list) = &self.catalog else { return None };
        if list.is_empty() {
            ui.label(RichText::new("No plugins on the website yet.").color(MUTED));
        }
        for e in list {
            let offer = self.offer(e);
            card(ui, |ui| {
                ui.horizontal(|ui| {
                    ui.label(RichText::new(&e.name).strong());
                    ui.label(RichText::new(&e.version).color(MUTED));
                    ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                        if self.installing.contains(&e.id) {
                            ui.spinner();
                            return;
                        }
                        let primary = |text: &str| egui::Button::new(RichText::new(text).strong()).fill(ACCENT.linear_multiply(0.35));
                        match offer {
                            Offer::Install => {
                                if ui.add(primary("Install")).clicked() {
                                    action = Some(PluginAction::Install(Box::new(e.clone())));
                                }
                            }
                            Offer::Update => {
                                if ui.add(primary("Update")).clicked() {
                                    action = Some(PluginAction::Install(Box::new(e.clone())));
                                }
                            }
                            Offer::Installed => {
                                ui.label(RichText::new("Installed").color(GOOD).small());
                            }
                            Offer::NeedsPrism(v) => {
                                ui.label(RichText::new(format!("Needs Prism {v}")).color(MUTED).small());
                            }
                        }
                    });
                });
                if !e.description.is_empty() {
                    ui.label(&e.description);
                }
                ui.horizontal(|ui| {
                    let by = [e.author.as_str(), e.category.as_str()].iter().filter(|s| !s.is_empty()).copied().collect::<Vec<_>>().join(" · ");
                    ui.label(RichText::new(format!("by {by}")).color(MUTED).small());
                    if e.page.starts_with("https://github.com/") {
                        ui.hyperlink_to(RichText::new("Source").small(), &e.page);
                    }
                });
            });
        }
        action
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
        let reload: Vec<u32> = done.into_iter().filter(|pid| self.reloading.remove(pid) && live.contains(pid)).collect();
        self.games = snap.games;
        self.plugins = snap.plugins;
        self.disabled = snap.disabled;
        self.schemas = snap.schemas;
        self.values = snap.values;
        self.log = snap.log;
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

    /// Downloads the new release and puts it in place of this exe, on a background thread.
    fn start_update(&mut self) {
        let (Some(rel), Some(exe)) = (self.update.clone(), self.exe.clone()) else { return };
        let progress = Arc::new(AtomicU64::new(0));
        self.downloading = Some(progress.clone());
        self.status = None;
        let tx = self.jobs_tx.clone();
        std::thread::spawn(move || {
            let r = update::download(&rel, &exe, &progress).and_then(|new| {
                if let Err(e) = update::check_signer(&exe, &new) {
                    let _ = std::fs::remove_file(&new);
                    return Err(e);
                }
                update::swap(&exe, &new)
            });
            let _ = tx.send(Job::Updated(rel, r));
        });
    }

    /// The update section at the top: what's new after an update, or the update on offer.
    fn show_update(&mut self, ui: &mut egui::Ui) {
        if let Some(lines) = &self.whats_new {
            let mut dismiss = false;
            card(ui, |ui| {
                ui.horizontal(|ui| {
                    ui.label(RichText::new(format!("Updated to v{}", env!("CARGO_PKG_VERSION"))).strong().color(GOOD));
                    ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                        dismiss = ui.small_button("OK").clicked();
                    });
                });
                for l in lines {
                    ui.label(format!("• {l}"));
                }
            });
            if dismiss {
                update::dismiss_whats_new(&self.home);
                self.whats_new = None;
            }
            ui.add_space(6.0);
        }
        let Some(rel) = &self.update else { return };
        let mut go = false;
        card(ui, |ui| {
            ui.horizontal(|ui| {
                ui.label(RichText::new(format!("Prism {} is available", rel.version)).strong().color(ACCENT));
                ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                    if self.downloading.is_none() {
                        go = ui
                            .add(egui::Button::new(RichText::new("Update").strong()).fill(ACCENT.linear_multiply(0.35)))
                            .on_hover_text("Downloads it, then restarts the app")
                            .clicked();
                    }
                });
            });
            if let Some(p) = &self.downloading {
                let done = p.load(Ordering::Relaxed) as f32;
                let total = rel.exe_size.max(1) as f32;
                ui.add(egui::ProgressBar::new((done / total).min(1.0)).show_percentage());
            }
            let lines = update::note_lines(&rel.notes);
            if !lines.is_empty() {
                egui::CollapsingHeader::new("What's new").id_salt("update-notes").show(ui, |ui| {
                    for l in &lines {
                        ui.label(format!("• {l}"));
                    }
                });
            }
        });
        if go {
            self.start_update();
        }
        ui.add_space(6.0);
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
            .filter(|g| g.is_189() && !g.injected && !self.busy.contains(&g.pid) && !self.auto_tried.contains(&g.pid))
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
                        // only shown while browsing (offline is normal)
                        Err(e) => self.catalog_error = Some(e),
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
                Job::HandedOver(Ok(())) => std::process::exit(0),
                Job::HandedOver(Err(e)) => {
                    // the new exe didn't come up: put the old one back and keep running
                    let back = self.exe.as_deref().map(update::roll_back);
                    files::app_log(&self.home, &format!("new version didn't start ({e}); rolled back: {back:?}"));
                    single_instance();
                    self.downloading = None;
                    self.status = Some((format!("Update failed: the new version didn't start ({e}). Your antivirus may have blocked it."), false));
                }
                Job::Updated(rel, r) => match r {
                    Ok(()) => {
                        files::app_log(&self.home, &format!("updated to {}, restarting", rel.version));
                        update::save_whats_new(&self.home, &rel.version, &rel.notes);
                        if let Some(exe) = self.exe.clone() {
                            self.status = Some(("Starting the new version…".into(), true));
                            release_instance();
                            let tx = self.jobs_tx.clone();
                            std::thread::spawn(move || {
                                let _ = tx.send(Job::HandedOver(update::hand_over(&exe, update::START_TIMEOUT)));
                            });
                        }
                    }
                    Err(e) => {
                        files::app_log(&self.home, &format!("update to {} failed: {e}", rel.version));
                        self.downloading = None;
                        self.status = Some((format!("Update failed: {e}"), false));
                    }
                },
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
        ctx.request_repaint_after(Duration::from_secs(1));
        // back to the window after a while: look for a release again
        let focused = ctx.input(|i| i.focused);
        if focused && !self.focused && self.settings.check_updates && self.update_at.elapsed() >= UPDATE_ON_FOCUS {
            self.update_at = Instant::now();
            let _ = self.check_now.send(false);
        }
        self.focused = focused;

        egui::TopBottomPanel::top("header").show(ctx, |ui| {
            ui.add_space(8.0);
            ui.horizontal(|ui| {
                ui.label(RichText::new("Prism").size(22.0).strong().color(ACCENT));
                ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                    let v = match &self.install {
                        Ok(i) => format!("v{} · {}", env!("CARGO_PKG_VERSION"), &i.build[..6]),
                        Err(_) => format!("v{}", env!("CARGO_PKG_VERSION")),
                    };
                    let hover = match (&self.update, &self.update_error) {
                        _ if self.update_clicked => "Checking…".to_string(),
                        (Some(r), _) => format!("Prism {} is available", r.version),
                        (None, Some(e)) => e.clone(),
                        _ if !self.settings.check_updates => "Click to check for updates".to_string(),
                        (None, None) => "Up to date · click to check again".to_string(),
                    };
                    let label = ui
                        .add(egui::Label::new(RichText::new(v).color(MUTED)).sense(egui::Sense::click()))
                        .on_hover_cursor(egui::CursorIcon::PointingHand)
                        .on_hover_text(hover);
                    if label.clicked() && !self.update_clicked && self.downloading.is_none() {
                        self.update_clicked = true;
                        self.update_at = Instant::now();
                        self.status = Some(("Checking for updates…".into(), true));
                        let _ = self.check_now.send(true);
                    }
                });
            });
            ui.add_space(6.0);
        });

        egui::TopBottomPanel::bottom("status").show(ctx, |ui| {
            ui.add_space(4.0);
            match (&self.install, &self.status) {
                (Err(e), _) => {
                    ui.label(RichText::new(e).color(BAD));
                }
                (_, Some((msg, ok))) => {
                    ui.label(RichText::new(msg).color(if *ok { GOOD } else { BAD }));
                }
                _ => {
                    ui.label(RichText::new(self.home.display().to_string()).color(MUTED));
                }
            }
            ui.add_space(4.0);
        });

        egui::CentralPanel::default().show(ctx, |ui| {
            egui::ScrollArea::vertical().show(ui, |ui| {
                self.show_update(ui);
                section(ui, "Games");
                if self.games.is_empty() {
                    ui.label(RichText::new("No game running").color(MUTED));
                }
                let mut action: Option<(u32, GameAction)> = None;
                let build = self.install.as_ref().ok().map(|i| i.build.as_str());
                for g in &self.games {
                    // injected with another build of Prism (from before an update)
                    let older = g.injected && build.is_some() && g.build.is_some() && g.build.as_deref() != build;
                    card(ui, |ui| {
                        ui.horizontal(|ui| {
                            ui.vertical(|ui| {
                                ui.label(RichText::new(&g.title).strong());
                                let (txt, col) = if older {
                                    ("Injected · older version", ACCENT)
                                } else if g.injected {
                                    ("Injected", GOOD)
                                } else {
                                    ("Not injected", MUTED)
                                };
                                ui.label(RichText::new(txt).color(col).small());
                            });
                            ui.with_layout(
                                egui::Layout::right_to_left(egui::Align::Center),
                                |ui| {
                                    if self.busy.contains(&g.pid) || self.reloading.contains(&g.pid) {
                                        ui.spinner();
                                    } else if g.injected {
                                        if ui.button("Unload").clicked() {
                                            action = Some((g.pid, GameAction::Unload));
                                        }
                                        if older
                                            && ui
                                                .add(egui::Button::new(RichText::new("Reload").strong()).fill(ACCENT.linear_multiply(0.35)))
                                                .on_hover_text("Switches this game to the new version")
                                                .clicked()
                                        {
                                            action = Some((g.pid, GameAction::Reload));
                                        }
                                    } else if ui
                                        .add_enabled(
                                            self.install.is_ok(),
                                            egui::Button::new(RichText::new("Inject").strong())
                                                .fill(ACCENT.linear_multiply(0.35)),
                                        )
                                        .clicked()
                                    {
                                        action = Some((g.pid, GameAction::Inject));
                                    }
                                },
                            );
                        });
                    });
                }
                match action {
                    Some((pid, GameAction::Inject)) => self.inject(pid),
                    Some((pid, GameAction::Unload)) => self.unload(pid),
                    Some((pid, GameAction::Reload)) => self.reload(pid),
                    None => {}
                }
                let before = self.settings.clone();
                ui.checkbox(&mut self.settings.auto_inject, "Auto-inject 1.8.9 games");
                ui.checkbox(&mut self.settings.check_updates, "Check for updates");
                if self.settings.check_updates != before.check_updates {
                    self.check_updates.store(self.settings.check_updates, Ordering::Relaxed);
                    if self.settings.check_updates {
                        let _ = self.check_now.send(false);
                    } else if self.downloading.is_none() {
                        self.update = None;
                    }
                }
                if self.settings != before {
                    if let Err(e) = files::save_settings(&self.home, &self.settings) {
                        self.status = Some((format!("Couldn't save: {e}"), false));
                    }
                }

                let game_running = self.games.iter().any(|g| g.injected);
                let mut actions = Vec::new();
                let mut open: Option<String> = None;

                // Prism's own settings (written by the game once Prism has run)
                let core = files::CORE_SETTINGS.to_string();
                if let Some(sections) = self.schemas.get(&core) {
                    ui.add_space(10.0);
                    section(ui, "Prism");
                    card(ui, |ui| {
                        ui.horizontal(|ui| {
                            ui.label(RichText::new("Menu and chat").strong());
                            ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                                let shown = self.expanded.contains(&core);
                                if ui.small_button(if shown { "Hide settings" } else { "Settings" }).clicked() {
                                    open = Some(core.clone());
                                }
                            });
                        });
                        if self.expanded.contains(&core) {
                            ui.separator();
                            let empty = Map::new();
                            let values = self.values.get(&core).unwrap_or(&empty);
                            actions.extend(settings_ui::show(ui, &mut self.edit, &core, sections, values, game_running));
                        }
                    });
                }

                ui.add_space(10.0);
                ui.horizontal(|ui| {
                    section(ui, "Plugins");
                    ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                        if ui.small_button("Open folder").clicked() {
                            open_folder(&self.home.join("plugins"));
                        }
                        let browse = ui
                            .small_button(if self.browsing { "Done" } else { "Browse" })
                            .on_hover_text("Plugins approved on the Prism website");
                        if browse.clicked() {
                            self.browsing = !self.browsing;
                            if self.browsing {
                                self.load_catalog();
                            }
                        }
                    });
                });
                let mut plugin_action = None;
                if self.browsing {
                    plugin_action = self.show_catalog(ui);
                    ui.add_space(6.0);
                    ui.label(RichText::new("Installed").strong());
                }
                if self.plugins.is_empty() {
                    ui.label(
                        RichText::new("No plugins. Drop .jar files in the plugins folder.")
                            .color(MUTED),
                    );
                }
                let mut toggles: Vec<(String, bool)> = Vec::new();
                let mut confirm: Option<Option<String>> = None;
                for p in &self.plugins {
                    let id = p.id.clone().unwrap_or_default();
                    let enabled = !self.disabled.contains(&id);
                    let schema = self.schemas.get(&id);
                    // a newer version on the website
                    let newer = self.catalog.iter().flatten().find(|e| {
                        e.id == id && !catalog::needs_newer_prism(e)
                            && catalog::compare_versions(&e.version, &p.version).is_some_and(|o| o.is_gt())
                    });
                    card(ui, |ui| {
                        ui.horizontal(|ui| {
                            if p.id.is_some() {
                                let mut on = enabled;
                                if settings_ui::switch(ui, &mut on)
                                    .on_hover_text(if on { "On: click to turn off" } else { "Off: click to turn on" })
                                    .changed()
                                {
                                    toggles.push((id.clone(), on));
                                }
                            }
                            let name = RichText::new(&p.name).strong();
                            ui.label(if enabled { name } else { name.color(MUTED) })
                                .on_hover_text(&p.file);
                            ui.label(RichText::new(&p.version).color(MUTED));
                            ui.with_layout(
                                egui::Layout::right_to_left(egui::Align::Center),
                                |ui| {
                                    let asked = self.confirm_remove.as_deref() == Some(p.file.as_str());
                                    let remove = if asked {
                                        ui.small_button(RichText::new("Remove?").color(BAD)).on_hover_text("Click again to delete the plugin's file")
                                    } else {
                                        ui.small_button("Remove")
                                    };
                                    if remove.clicked() {
                                        if asked {
                                            plugin_action = Some(PluginAction::Remove(p.file.clone()));
                                            confirm = Some(None);
                                        } else {
                                            confirm = Some(Some(p.file.clone()));
                                        }
                                    }
                                    if let Some(e) = &p.error {
                                        ui.label(RichText::new(e).color(BAD).small());
                                    } else if schema.is_some() {
                                        let shown = self.expanded.contains(&id);
                                        if ui.small_button(if shown { "Hide settings" } else { "Settings" }).clicked() {
                                            open = Some(id.clone());
                                        }
                                    }
                                    if self.installing.contains(&id) {
                                        ui.spinner();
                                    } else if let Some(e) = newer {
                                        if ui
                                            .add(egui::Button::new(RichText::new(format!("Update to {}", e.version)).strong()).fill(ACCENT.linear_multiply(0.35)))
                                            .clicked()
                                        {
                                            plugin_action = Some(PluginAction::Install(Box::new(e.clone())));
                                        }
                                    }
                                },
                            );
                        });
                        if let (Some(sections), true) = (schema, self.expanded.contains(&id)) {
                            ui.separator();
                            let empty = Map::new();
                            let values = self.values.get(&id).unwrap_or(&empty);
                            actions.extend(settings_ui::show(ui, &mut self.edit, &id, sections, values, game_running));
                        }
                    });
                }
                if let Some(id) = open {
                    if !self.expanded.remove(&id) {
                        self.expanded.insert(id);
                    }
                }
                if let Some(c) = confirm {
                    self.confirm_remove = c;
                }
                match plugin_action {
                    Some(PluginAction::Install(e)) => self.install_plugin(*e),
                    Some(PluginAction::Remove(file)) => {
                        let r = catalog::remove(&self.home.join("plugins"), &file);
                        files::app_log(&self.home, &format!("remove {file}: {}", r.as_ref().err().map_or("ok", |e| e.as_str())));
                        self.status = Some(match r {
                            Ok(()) => (format!("Removed {file}"), true),
                            Err(e) => (format!("Couldn't remove: {e}"), false),
                        });
                        self.refresh();
                    }
                    None => {}
                }
                if !toggles.is_empty() || !actions.is_empty() {
                    self.last_write = Instant::now();
                }
                for (id, on) in toggles {
                    match files::set_enabled(&self.home, &id, on) {
                        Ok(()) => {
                            self.disabled.retain(|x| x != &id);
                            if !on {
                                self.disabled.push(id);
                            }
                        }
                        Err(e) => self.status = Some((format!("Couldn't save: {e}"), false)),
                    }
                }
                for a in actions {
                    match a {
                        settings_ui::Action::Save { id, key, value } => {
                            match files::save_value(&self.home, &id, &key, value.clone()) {
                                Ok(()) => {
                                    self.values.entry(id).or_default().insert(key, value);
                                }
                                Err(e) => self.status = Some((format!("Couldn't save: {e}"), false)),
                            }
                        }
                        settings_ui::Action::Press { id, key, label } => {
                            self.status = Some(match files::press(&self.home, &id, &key) {
                                Ok(()) => (format!("Pressed {label}"), true),
                                Err(e) => (format!("Couldn't press {label}: {e}"), false),
                            });
                        }
                    }
                }

                ui.add_space(10.0);
                egui::CollapsingHeader::new(RichText::new("Log").strong())
                    .default_open(false)
                    .show(ui, |ui| {
                        ui.horizontal(|ui| {
                            if ui.small_button("Open logs folder").clicked() {
                                open_folder(&self.home.join("logs"));
                            }
                        });
                        egui::ScrollArea::vertical()
                            .max_height(220.0)
                            .stick_to_bottom(true)
                            .show(ui, |ui| {
                                ui.add(
                                    egui::Label::new(
                                        RichText::new(if self.log.is_empty() {
                                            "(empty)"
                                        } else {
                                            &self.log
                                        })
                                        .monospace()
                                        .small(),
                                    )
                                    .wrap(),
                                );
                            });
                    });
            });
        });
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
    use windows_sys::Win32::UI::WindowsAndMessaging::{FindWindowW, SetForegroundWindow, ShowWindow, SW_RESTORE};
    let name: Vec<u16> = "Local\\PrismApp".encode_utf16().chain([0]).collect();
    // kept open for the life of the process
    let handle = unsafe { CreateMutexW(std::ptr::null(), 0, name.as_ptr()) };
    if handle.is_null() || unsafe { GetLastError() } != ERROR_ALREADY_EXISTS {
        INSTANCE.store(handle, Ordering::SeqCst);
        return true;
    }
    let title: Vec<u16> = "Prism".encode_utf16().chain([0]).collect();
    let hwnd = unsafe { FindWindowW(std::ptr::null(), title.as_ptr()) };
    if !hwnd.is_null() {
        unsafe {
            ShowWindow(hwnd, SW_RESTORE);
            SetForegroundWindow(hwnd);
        }
    }
    false
}

#[cfg(not(windows))]
fn single_instance() -> bool {
    true
}

fn section(ui: &mut egui::Ui, title: &str) {
    ui.label(RichText::new(title).size(15.0).strong());
    ui.add_space(2.0);
}

fn card(ui: &mut egui::Ui, add: impl FnOnce(&mut egui::Ui)) {
    egui::Frame::none()
        .fill(Color32::from_rgb(0x1d, 0x1a, 0x26))
        .rounding(8.0)
        .inner_margin(egui::Margin::symmetric(10.0, 8.0))
        .show(ui, |ui| {
            ui.set_width(ui.available_width());
            add(ui)
        });
    ui.add_space(4.0);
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

fn style(ctx: &egui::Context) {
    let mut v = egui::Visuals::dark();
    v.panel_fill = Color32::from_rgb(0x13, 0x11, 0x1a);
    v.window_fill = v.panel_fill;
    v.selection.bg_fill = ACCENT.linear_multiply(0.5);
    v.hyperlink_color = ACCENT;
    v.widgets.inactive.rounding = 6.0.into();
    v.widgets.hovered.rounding = 6.0.into();
    v.widgets.active.rounding = 6.0.into();
    ctx.set_visuals(v);
    let mut s = (*ctx.style()).clone();
    s.spacing.item_spacing = egui::vec2(8.0, 6.0);
    s.spacing.button_padding = egui::vec2(12.0, 5.0);
    ctx.set_style(s);
}
