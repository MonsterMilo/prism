//! Prism desktop app: finds games, injects Prism (by hand or automatically into Lunar 1.8.9),
//! lists plugins (on/off and their settings) and shows the log.
#![cfg_attr(windows, windows_subsystem = "windows")]

mod files;
mod keys;
mod settings_ui;

use eframe::egui::{self, Color32, RichText};
use prism_inject::GameProcess;
use std::collections::{HashMap, HashSet};
use serde_json::{Map, Value};
use std::path::PathBuf;
use std::sync::mpsc;
use std::time::{Duration, Instant};

const ACCENT: Color32 = Color32::from_rgb(0xb3, 0x7d, 0xff);
const GOOD: Color32 = Color32::from_rgb(0x6d, 0xd6, 0x8c);
const BAD: Color32 = Color32::from_rgb(0xff, 0x6b, 0x6b);
const MUTED: Color32 = Color32::from_rgb(0x9a, 0x94, 0xa8);
/// Wait after a Lunar window appears before auto-injecting (the agent also waits for the game).
const AUTO_DELAY: Duration = Duration::from_secs(3);

fn main() -> eframe::Result<()> {
    if !single_instance() {
        return Ok(());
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

/// Reads a snapshot every 2 seconds, or sooner when asked.
fn spawn_refresher(home: PathBuf, ctx: egui::Context) -> (mpsc::Sender<()>, mpsc::Receiver<Snapshot>) {
    let (ask_tx, ask_rx) = mpsc::channel::<()>();
    let (snap_tx, snap_rx) = mpsc::channel();
    std::thread::spawn(move || loop {
        if snap_tx.send(Snapshot::read(&home)).is_err() {
            return;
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
    jobs_tx: mpsc::Sender<Job>,
    jobs_rx: mpsc::Receiver<Job>,
}

impl App {
    fn new(cc: &eframe::CreationContext) -> Self {
        style(&cc.egui_ctx);
        let home = files::home();
        let install = files::install(&home);
        let settings = files::load_settings(&home);
        let (jobs_tx, jobs_rx) = mpsc::channel();
        let (refresh_tx, snap_rx) = spawn_refresher(home.clone(), cc.egui_ctx.clone());
        App {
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
            jobs_tx,
            jobs_rx,
        }
    }

    fn refresh(&self) {
        let _ = self.refresh_tx.send(());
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
            self.first_seen.entry(g.pid).or_insert(now);
        }
        let injected: HashSet<u32> = snap.games.iter().filter(|g| g.injected).map(|g| g.pid).collect();
        let before = self.unloading.len();
        self.unloading.retain(|pid| injected.contains(pid));
        if self.unloading.len() < before && self.unloading.is_empty() {
            self.status = Some(("Unloaded".into(), true));
        }
        self.games = snap.games;
        self.plugins = snap.plugins;
        self.disabled = snap.disabled;
        self.schemas = snap.schemas;
        self.values = snap.values;
        self.log = snap.log;
    }

    fn inject(&mut self, pid: u32) {
        let Ok(install) = &self.install else { return };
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
            .filter(|g| g.is_lunar_189() && !g.injected && !self.auto_tried.contains(&g.pid))
            .filter(|g| {
                self.first_seen
                    .get(&g.pid)
                    .is_some_and(|t| t.elapsed() >= AUTO_DELAY)
            })
            .map(|g| g.pid)
            .collect();
        for pid in due {
            self.auto_tried.insert(pid);
            self.inject(pid);
        }
    }
}

impl eframe::App for App {
    fn update(&mut self, ctx: &egui::Context, _frame: &mut eframe::Frame) {
        while let Ok(job) = self.jobs_rx.try_recv() {
            match job {
                Job::Injected(pid, r) => {
                    self.busy.remove(&pid);
                    self.status = Some(match r {
                        Ok(()) => ("Injected".into(), true),
                        Err(e) => (format!("Inject failed: {e}"), false),
                    });
                    self.refresh();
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
        ctx.request_repaint_after(Duration::from_secs(1));

        egui::TopBottomPanel::top("header").show(ctx, |ui| {
            ui.add_space(8.0);
            ui.horizontal(|ui| {
                ui.label(RichText::new("Prism").size(22.0).strong().color(ACCENT));
                ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                    let v = match &self.install {
                        Ok(i) => format!("v{} · {}", env!("CARGO_PKG_VERSION"), &i.build[..6]),
                        Err(_) => format!("v{}", env!("CARGO_PKG_VERSION")),
                    };
                    ui.label(RichText::new(v).color(MUTED));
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
                section(ui, "Games");
                if self.games.is_empty() {
                    ui.label(RichText::new("No game running").color(MUTED));
                }
                let mut action: Option<(u32, bool)> = None;
                for g in &self.games {
                    card(ui, |ui| {
                        ui.horizontal(|ui| {
                            ui.vertical(|ui| {
                                ui.label(RichText::new(&g.title).strong());
                                let (txt, col) = if g.injected {
                                    ("Injected", GOOD)
                                } else {
                                    ("Not injected", MUTED)
                                };
                                ui.label(RichText::new(txt).color(col).small());
                            });
                            ui.with_layout(
                                egui::Layout::right_to_left(egui::Align::Center),
                                |ui| {
                                    if self.busy.contains(&g.pid) {
                                        ui.spinner();
                                    } else if g.injected {
                                        if ui.button("Unload").clicked() {
                                            action = Some((g.pid, false));
                                        }
                                    } else if ui
                                        .add_enabled(
                                            self.install.is_ok(),
                                            egui::Button::new(RichText::new("Inject").strong())
                                                .fill(ACCENT.linear_multiply(0.35)),
                                        )
                                        .clicked()
                                    {
                                        action = Some((g.pid, true));
                                    }
                                },
                            );
                        });
                    });
                }
                match action {
                    Some((pid, true)) => self.inject(pid),
                    Some((pid, false)) => self.unload(pid),
                    None => {}
                }
                let before = self.settings.clone();
                ui.checkbox(&mut self.settings.auto_inject, "Auto-inject Lunar 1.8.9");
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
                    });
                });
                if self.plugins.is_empty() {
                    ui.label(
                        RichText::new("No plugins. Drop .jar files in the plugins folder.")
                            .color(MUTED),
                    );
                }
                let mut toggles: Vec<(String, bool)> = Vec::new();
                for p in &self.plugins {
                    let id = p.id.clone().unwrap_or_default();
                    let enabled = !self.disabled.contains(&id);
                    let schema = self.schemas.get(&id);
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
                                    if let Some(e) = &p.error {
                                        ui.label(RichText::new(e).color(BAD).small());
                                    } else if schema.is_some() {
                                        let shown = self.expanded.contains(&id);
                                        if ui.small_button(if shown { "Hide settings" } else { "Settings" }).clicked() {
                                            open = Some(id.clone());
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

fn open_folder(path: &std::path::Path) {
    let _ = std::fs::create_dir_all(path);
    #[cfg(windows)]
    let _ = std::process::Command::new("explorer").arg(path).spawn();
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
