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
    last_refresh: Instant,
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
            last_refresh: Instant::now() - Duration::from_secs(60),
            first_seen: HashMap::new(),
            auto_tried: HashSet::new(),
            busy: HashSet::new(),
            jobs_tx,
            jobs_rx,
        };
        app.refresh();
        app
    }

    fn refresh(&mut self) {
        self.games = prism_inject::list_games();
        let now = Instant::now();
        let live: HashSet<u32> = self.games.iter().map(|g| g.pid).collect();
        self.first_seen.retain(|pid, _| live.contains(pid));
        for g in &self.games {
            self.first_seen.entry(g.pid).or_insert(now);
        }
        self.plugins = files::plugins(&self.home);
        self.disabled = files::disabled(&self.home);
        self.schemas.clear();
        self.values.clear();
        let ids = self.plugins.iter().filter_map(|p| p.id.clone());
        for id in std::iter::once(files::CORE_SETTINGS.to_string()).chain(ids) {
            if let Some(s) = files::schema(&self.home, &id) {
                self.values.insert(id.clone(), files::values(&self.home, &id));
                self.schemas.insert(id, s);
            }
        }
        self.log = files::log_tail(&self.home, 200);
        self.last_refresh = now;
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
            Ok(()) => self.status = Some(("Unloading…".into(), true)),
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
        if self.last_refresh.elapsed() >= Duration::from_secs(2) {
            self.refresh();
            self.auto_inject();
        }
        ctx.request_repaint_after(Duration::from_millis(500));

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
                    files::save_settings(&self.home, &self.settings);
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
