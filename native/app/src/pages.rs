//! What the app draws: a sidebar like the in-game menu's (Home, Prism, each plugin, Get plugins,
//! Log), the page picked there, and a footer with the latest news.

use crate::theme::{self, Theme};
use crate::widgets::{self, semi, Btn, Icon, Look};
use crate::{
    catalog, files, open_folder, settings_ui, update, App, GameAction, Offer, PluginAction,
};
use eframe::egui::{self, pos2, vec2, Align, Color32, Layout, Margin, Rect, RichText, Sense, Ui};
use serde_json::Map;
use std::collections::HashMap;
use std::sync::atomic::Ordering;
use std::time::{Duration, Instant};

/// A page in the sidebar.
#[derive(Clone, PartialEq, Debug)]
pub enum Page {
    Home,
    /// Prism's own settings
    Prism,
    /// Sources and keys: API keys for the web sources plugins use
    Sources,
    /// an installed plugin, by its file name
    Plugin(String),
    Catalog,
    Log,
    /// the first-run setup, at this step
    Setup(u8),
}

/// The keys the setup asks for: (source id, name, what it's for, where to get one).
const SETUP_KEYS: &[(&str, &str, &str, &str)] = &[
    ("hypixel", "Hypixel", "Stats in the tab list, above names and in /player", "https://developer.hypixel.net/"),
    ("urchin", "Urchin", "Blacklist tags and monthly stats", "https://urchin.ws/"),
    ("aurora", "Aurora", "Monthly stats and the number denicker; tags need no key", "https://api.bordic.xyz/"),
];

/// Good news stays this long in the footer, then fades.
const STATUS_FOR: Duration = Duration::from_secs(5);

/// What was clicked while drawing, done once drawing is over.
#[derive(Default)]
struct Clicks {
    game: Option<(u32, GameAction)>,
    plugin: Option<PluginAction>,
    toggles: Vec<(String, bool)>,
    settings: Vec<settings_ui::Action>,
    confirm: Option<Option<String>>,
    page: Option<Page>,
    update: bool,
    check: bool,
    /// (source id, key to save; "" removes it)
    keys: Vec<(String, String)>,
    source_toggles: Vec<(String, bool)>,
    /// Some(id) tests one key, None all of them
    tests: Vec<Option<String>>,
    /// a page's settings to put back to their defaults (its id)
    reset: Option<String>,
    /// Some(Some(id)) asks "click again", Some(None) stops asking
    confirm_reset: Option<Option<String>>,
    /// the setup ended: Some(true) finished, Some(false) skipped
    setup: Option<bool>,
    /// a launcher to start with Prism (its index in launch::find())
    launch: Option<usize>,
}

impl App {
    pub(crate) fn draw(&mut self, ctx: &egui::Context) {
        self.follow_menu_theme(ctx);
        if let Page::Plugin(file) = &self.page {
            if !self.plugins.iter().any(|p| &p.file == file) {
                self.page = Page::Home; // removed
            }
        }
        if self.status != self.status_seen {
            self.status_seen = self.status.clone();
            self.status_at = Instant::now();
        }
        let mut clicks = Clicks::default();
        self.backdrop(ctx);
        self.report_window(ctx);
        let setup = matches!(self.page, Page::Setup(_));
        if !setup {
            self.sidebar(ctx, &mut clicks);
        }
        egui::CentralPanel::default()
            .frame(egui::Frame::none().inner_margin(Margin {
                left: if setup { 48.0 } else { 30.0 },
                right: 0.0,
                top: 24.0,
                bottom: 0.0,
            }))
            .show(ctx, |ui| {
                // a new page slides up a little as it fades in
                let k = (self.page_at.elapsed().as_secs_f32() / 0.22).min(1.0);
                let k = 1.0 - (1.0 - k).powi(3);
                if k < 1.0 {
                    ui.ctx().request_repaint();
                }
                ui.set_opacity(k);
                ui.add_space((1.0 - k) * 10.0);
                if !setup && !self.search.trim().is_empty() {
                    self.search_page(ui, &mut clicks);
                    return;
                }
                match self.page.clone() {
                    Page::Home => self.home(ui, &mut clicks),
                    Page::Prism => self.prism(ui, &mut clicks),
                    Page::Sources => self.sources_page(ui, &mut clicks),
                    Page::Plugin(file) => self.plugin(ui, &file, &mut clicks),
                    Page::Catalog => self.catalog_page(ui, &mut clicks),
                    Page::Log => self.log_page(ui),
                    Page::Setup(step) => self.setup(ui, step, &mut clicks),
                }
            });
        self.toast(ctx);
        self.act(ctx, clicks);
    }

    /// The app uses the theme picked for the in-game menu.
    fn follow_menu_theme(&mut self, ctx: &egui::Context) {
        let name = self
            .values
            .get(files::CORE_SETTINGS)
            .and_then(|v| v.get("menu.theme"))
            .and_then(|v| v.as_str())
            .unwrap_or("Classic");
        if !name.eq_ignore_ascii_case(self.theme.name) {
            self.theme = Theme::named(name);
            theme::apply(ctx, &self.theme);
        }
    }

    // -----------------------------------------------------------------------------------------
    // Frame

    /// The window's background: the theme's colour with two soft glows of its accent.
    fn backdrop(&self, ctx: &egui::Context) {
        let t = &self.theme;
        let screen = ctx.screen_rect();
        let p = ctx.layer_painter(egui::LayerId::background());
        // top to bottom: a touch of the accent fading into the window colour
        let base = t.solid_window();
        let top = theme::mix(
            base,
            Color32::from_rgb(t.accent.r(), t.accent.g(), t.accent.b()),
            if t.light { 0.07 } else { 0.05 },
        );
        let mut mesh = egui::Mesh::default();
        mesh.colored_vertex(screen.left_top(), top);
        mesh.colored_vertex(screen.right_top(), top);
        mesh.colored_vertex(screen.left_bottom(), base);
        mesh.colored_vertex(screen.right_bottom(), base);
        mesh.add_triangle(0, 1, 2);
        mesh.add_triangle(1, 3, 2);
        p.add(egui::Shape::mesh(mesh));
        let gem = t.gem();
        let (a, b) = if t.light { (0.10, 0.07) } else { (0.12, 0.07) };
        glow(
            &p,
            pos2(screen.left() + screen.width() * 0.12, screen.top() - 40.0),
            screen.width() * 0.6,
            gem[1].gamma_multiply(a),
        );
        glow(
            &p,
            pos2(screen.right() + 20.0, screen.bottom() + 60.0),
            screen.width() * 0.5,
            gem[3].gamma_multiply(b),
        );
        if let Some(line) = t.top_line {
            let mut mesh = egui::Mesh::default();
            let r = Rect::from_min_size(screen.min, vec2(screen.width(), 2.0));
            for (i, c) in line.iter().enumerate() {
                let x = r.left() + r.width() * i as f32 / 2.0;
                mesh.colored_vertex(pos2(x, r.top()), *c);
                mesh.colored_vertex(pos2(x, r.bottom()), *c);
            }
            for i in 0..2u32 {
                let k = i * 2;
                mesh.add_triangle(k, k + 1, k + 2);
                mesh.add_triangle(k + 1, k + 3, k + 2);
            }
            p.add(egui::Shape::mesh(mesh));
        }
    }

    fn sidebar(&mut self, ctx: &egui::Context, clicks: &mut Clicks) {
        let t = self.theme;
        self.sync_pictures(ctx);
        let panel = egui::SidePanel::left("nav")
            .exact_width(228.0)
            .resizable(false)
            .show_separator_line(false)
            .frame(egui::Frame::none().fill(t.sidebar).inner_margin(Margin {
                left: 12.0,
                right: 12.0,
                top: 20.0,
                bottom: 14.0,
            }))
            .show(ctx, |ui| {
                self.brand(ui, clicks);
                ui.add_space(14.0);
                search_box(ui, &t, &mut self.search);
                ui.add_space(10.0);
                let searching = !self.search.trim().is_empty();
                let updates = self.plugin_updates();
                let current = if searching { None } else { Some(self.page.clone()) };
                let nav = |ui: &mut Ui,
                           clicks: &mut Clicks,
                           page: Page,
                           lead: Lead,
                           label: &str,
                           badge: Option<String>| {
                    let on = current.as_ref() == Some(&page);
                    if nav_item(ui, &t, on, lead, label, badge).clicked() && !on {
                        clicks.page = Some(page);
                    }
                };
                let group = |ui: &mut Ui, title: &str, count: usize| {
                    ui.add_space(14.0);
                    ui.horizontal(|ui| {
                        ui.add_space(12.0);
                        ui.label(semi(title, 11.0).color(t.faint).extra_letter_spacing(0.8));
                        ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                            ui.add_space(12.0);
                            if count > 0 {
                                ui.label(semi(count.to_string(), 11.0).color(t.faint));
                            }
                        });
                    });
                };
                let dot_of = |p: &files::PluginFile| {
                    let id = p.id.clone().unwrap_or_default();
                    if p.error.is_some() {
                        t.bad
                    } else if self.disabled.contains(&id) {
                        t.faint
                    } else {
                        t.good
                    }
                };
                // Home down to your plugins scroll; Get plugins, the update and Log stay at the bottom
                // (their height is known from the last frame)
                let id = egui::Id::new("nav-bottom");
                let h = ui.ctx().data(|d| d.get_temp::<f32>(id)).unwrap_or(80.0);
                let own = self.plugins.iter().filter(|p| !p.builtin).count();
                let sp = ui.spacing().item_spacing.y;
                let scroll = egui::ScrollArea::vertical()
                    .max_height((ui.available_height() - h - FOOT_GAP - sp).max(60.0))
                    .auto_shrink([false, true])
                    .show(ui, |ui| {
                        nav(ui, clicks, Page::Home, Lead::Icon(Icon::Home), "Home", None);
                        nav(ui, clicks, Page::Prism, Lead::Icon(Icon::Sliders), "Prism", None);
                        nav(ui, clicks, Page::Sources, Lead::Icon(Icon::Key), "Sources and keys", None);
                        let builtins: Vec<&files::PluginFile> = self.plugins.iter().filter(|p| p.builtin).collect();
                        if !builtins.is_empty() {
                            group(ui, "BUILT-IN", 0);
                            ui.add_space(4.0);
                            for p in builtins {
                                let page = Page::Plugin(p.file.clone());
                                let on = !searching && self.page == page;
                                if nav_item(ui, &t, on, Lead::Plugin(self.look(p), dot_of(p)), &p.name, None).clicked() && !on {
                                    clicks.page = Some(page);
                                }
                            }
                        }
                        group(ui, "PLUGINS", own);
                        ui.add_space(4.0);
                        for p in self.plugins.iter().filter(|p| !p.builtin) {
                            let id = p.id.clone().unwrap_or_default();
                            let dot = dot_of(p);
                            let page = Page::Plugin(p.file.clone());
                            let on = !searching && self.page == page;
                            let badge = updates
                                .iter()
                                .any(|(pid, _)| pid == &id)
                                .then(|| "↑".to_string());
                            let r = nav_item(ui, &t, on, Lead::Plugin(self.look(p), dot), &p.name, badge)
                                .on_hover_text(&p.file);
                            if r.clicked() && !on {
                                clicks.page = Some(page);
                            }
                        }
                        if own == 0 {
                            ui.horizontal(|ui| {
                                ui.add_space(12.0);
                                ui.label(RichText::new("None yet").size(13.0).color(t.faint));
                            });
                        }
                    });
                // the list scrolls; the footer below it stays put, so a line splits them and a soft
                // shade at the list's foot says there is more under it
                // (the list draws a little past its rect: egui's clip margin)
                let list = scroll.inner_rect.expand2(vec2(0.0, ui.visuals().clip_rect_margin));
                let full = ui.max_rect().expand2(vec2(12.0, 0.0));
                let more = scroll.content_size.y - scroll.state.offset.y - scroll.inner_rect.height() > 1.0;
                if more {
                    // what the sidebar looks like there: its colour over the window's
                    let shade = over(t.sidebar, t.window);
                    fade_up(ui.painter(), Rect::from_x_y_ranges(full.x_range(), (list.bottom() - 28.0)..=list.bottom()), shade);
                }
                ui.add_space((ui.available_height() - h).max(FOOT_GAP));
                let top = ui.cursor().top();
                let y = ui.painter().round_to_pixel(top - (FOOT_GAP + sp) / 2.0);
                ui.painter().hline(full.x_range(), y, theme::stroke(widgets::hairline(ui.ctx()), t.text.gamma_multiply(0.1)));
                let n = updates.len();
                nav(
                    ui,
                    clicks,
                    Page::Catalog,
                    Lead::Icon(Icon::Download),
                    "Get plugins",
                    (n > 0).then(|| n.to_string()),
                );
                if let (Some(rel), true) = (&self.update, self.page != Page::Home) {
                    ui.add_space(4.0);
                    let go = update_nudge(ui, &t, &rel.version, self.downloading.is_some());
                    if go {
                        clicks.update = true;
                        clicks.page = Some(Page::Home);
                    }
                    ui.add_space(4.0);
                }
                nav(ui, clicks, Page::Log, Lead::Icon(Icon::Log), "Log", None);
                ui.add_space(2.0);
                ui.horizontal(|ui| {
                    ui.add_space(12.0);
                    let r = ui
                        .add(egui::Label::new(RichText::new("Report a bug").size(12.0).color(t.faint)).sense(Sense::click()))
                        .on_hover_cursor(egui::CursorIcon::PointingHand)
                        .on_hover_text("Sends a note and Prism's logs to its maker");
                    if r.clicked() && self.report.is_none() {
                        self.report = Some(crate::Report::default());
                    }
                });
                let used = ui.min_rect().bottom() - top;
                if (used - h).abs() > 0.5 {
                    ui.ctx().data_mut(|d| d.insert_temp(id, used));
                    ui.ctx().request_repaint();
                }
            });
        // a hairline between the sidebar and the page
        let r = panel.response.rect;
        let p = ctx.layer_painter(egui::LayerId::background());
        p.vline(p.round_to_pixel(r.right()), r.y_range(), theme::stroke(widgets::hairline(ctx), divider(&t)));
    }

    /// Gem, name and version (click the version to look for an update).
    fn brand(&mut self, ui: &mut Ui, clicks: &mut Clicks) {
        let t = self.theme;
        ui.horizontal(|ui| {
            ui.add_space(8.0);
            let (rect, _) = ui.allocate_exact_size(vec2(28.0, 36.0), Sense::hover());
            widgets::gem(ui.painter(), rect.center(), 24.0, t.gem());
            ui.add_space(4.0);
            ui.vertical(|ui| {
                ui.spacing_mut().item_spacing.y = 0.0;
                ui.label(semi("Prism", 18.0).color(t.text));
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
                    .add(
                        egui::Label::new(RichText::new(v).size(12.0).color(t.muted))
                            .sense(Sense::click()),
                    )
                    .on_hover_cursor(egui::CursorIcon::PointingHand)
                    .on_hover_text(hover);
                if label.clicked() {
                    clicks.check = true;
                }
            });
        });
    }

    /// The latest news, in a small card that slides in at the bottom right. Good news fades out by
    /// itself; a problem stays until it's dismissed or replaced.
    fn toast(&mut self, ctx: &egui::Context) {
        let t = self.theme;
        let Some((msg, ok)) = self.status.clone() else {
            return;
        };
        let age = self.status_at.elapsed().as_secs_f32();
        let fade = if ok {
            1.0 - ((age - STATUS_FOR.as_secs_f32()) / 0.4).clamp(0.0, 1.0)
        } else {
            1.0
        };
        if fade <= 0.0 {
            return;
        }
        let k = (age / 0.22).min(1.0);
        let k = 1.0 - (1.0 - k).powi(3);
        if k < 1.0 || (ok && fade < 1.0) {
            ctx.request_repaint();
        } else if ok {
            ctx.request_repaint_after(Duration::from_secs_f32(
                (STATUS_FOR.as_secs_f32() - age).max(0.0),
            ));
        }
        let mut clear = false;
        egui::Area::new(egui::Id::new("toast"))
            .order(egui::Order::Foreground)
            .anchor(
                egui::Align2::RIGHT_BOTTOM,
                vec2(-24.0, -20.0 + (1.0 - k) * 14.0),
            )
            .interactable(true)
            .show(ctx, |ui| {
                ui.set_opacity(k * fade);
                let v = ui.visuals().clone();
                let frame = egui::Frame::none()
                    .fill(v.window_fill)
                    .rounding(12.0)
                    .shadow(v.popup_shadow)
                    .inner_margin(Margin {
                        left: 12.0,
                        right: if ok { 16.0 } else { 6.0 },
                        top: 9.0,
                        bottom: 9.0,
                    })
                    .show(ui, |ui| {
                        ui.horizontal(|ui| {
                            let col = if ok { t.good } else { t.bad };
                            let (r, _) = ui.allocate_exact_size(vec2(22.0, 22.0), Sense::hover());
                            ui.painter()
                                .circle_filled(r.center(), 11.0, col.gamma_multiply(0.16));
                            widgets::paint_icon(
                                ui.painter(),
                                r.shrink(6.0),
                                if ok { Icon::Check } else { Icon::Close },
                                col,
                            );
                            ui.add_space(2.0);
                            // laid out here: a wrapping label in a fresh area starts out squeezed
                            let text = ui.painter().layout(
                                msg.clone(),
                                widgets::font(13.0),
                                t.text,
                                460.0,
                            );
                            ui.add(egui::Label::new(text));
                            if !ok
                                && Btn::ghost("")
                                    .icon(Icon::Close)
                                    .small()
                                    .show(ui)
                                    .on_hover_text("Dismiss")
                                    .clicked()
                            {
                                clear = true;
                            }
                        });
                    });
                widgets::outline(ui.painter(), frame.response.rect, 12.0, v.window_stroke.color);
            });
        if clear {
            self.status = None;
        }
    }

    /// Big title and a line under it, with buttons on the right.
    fn header(&self, ui: &mut Ui, title: &str, subtitle: &str, right: impl FnOnce(&mut Ui)) {
        let t = self.theme;
        // the buttons on the right get what they used last frame; the title and subtitle the rest
        let id = egui::Id::new("header-right").with(title);
        let right_w = ui.ctx().data(|d| d.get_temp::<f32>(id)).unwrap_or(260.0);
        ui.horizontal(|ui| {
            ui.set_max_width(ui.available_width() - 30.0);
            ui.vertical(|ui| {
                ui.set_max_width((ui.available_width() - right_w - 24.0).max(120.0));
                ui.spacing_mut().item_spacing.y = 2.0;
                ui.add(egui::Label::new(semi(title, 26.0).color(t.text)).truncate());
                if !subtitle.is_empty() {
                    ui.add(egui::Label::new(RichText::new(subtitle).size(13.5).color(t.muted)).wrap());
                }
            });
            let used = ui
                .with_layout(Layout::right_to_left(Align::Center), |ui| {
                    let right_edge = ui.max_rect().right();
                    right(ui);
                    if ui.min_rect().width() > 0.0 { right_edge - ui.min_rect().left() } else { 0.0 }
                })
                .inner;
            if (used - right_w).abs() > 0.5 {
                ui.ctx().data_mut(|d| d.insert_temp(id, used));
                ui.ctx().request_repaint();
            }
        });
        ui.add_space(16.0);
    }

    /// The page's scrolling content, leaving room for the scroll bar on the right. Each page
    /// keeps its own scroll position.
    fn body(ui: &mut Ui, page: impl std::hash::Hash, add: impl FnOnce(&mut Ui)) {
        egui::ScrollArea::vertical()
            .id_salt(("body", page))
            .auto_shrink([false, false])
            .show(ui, |ui| {
                ui.set_max_width(ui.available_width() - 30.0);
                ui.add_space(2.0);
                add(ui);
                ui.add_space(24.0);
            });
    }

    // -----------------------------------------------------------------------------------------
    // Pages

    fn home(&mut self, ui: &mut Ui, clicks: &mut Clicks) {
        let t = self.theme;
        let running = self.games.len();
        let sub = match running {
            0 => "Lunar Client, Forge and vanilla 1.8.9".to_string(),
            1 => "1 game running".to_string(),
            n => format!("{n} games running"),
        };
        self.header(ui, "Home", &sub, |_| {});
        Self::body(ui, "home", |ui| {
            if let Err(e) = &self.install {
                notice(ui, &t, Icon::Close, t.bad, "Prism can't run", e);
            }
            self.updates(ui, clicks);
            if self.games.is_empty() {
                widgets::card(ui, |ui| {
                    widgets::empty(
                        ui,
                        Icon::Cube,
                        "No game running",
                        "Open Minecraft 1.8.9 and it shows up here.",
                    );
                });
            }
            let build = self.install.as_ref().ok().map(|i| i.build.clone());
            self.icon_textures.retain(|pid, _| self.icons.contains_key(pid));
            for (pid, icon) in &self.icons {
                if !self.icon_textures.contains_key(pid) {
                    let (w, h, px) = icon.as_ref();
                    let img = egui::ColorImage::from_rgba_unmultiplied([*w, *h], px);
                    let tex = ui.ctx().load_texture(format!("game-icon-{pid}"), img, egui::TextureOptions::LINEAR);
                    self.icon_textures.insert(*pid, tex);
                }
            }
            for g in &self.games {
                let name = g.client().0;
                if let (std::collections::hash_map::Entry::Vacant(slot), Some(px)) = (self.logo_textures.entry(name.clone()), client_logo(&name)) {
                    let img = egui::ColorImage::from_rgba_unmultiplied([LOGO, LOGO], px);
                    slot.insert(ui.ctx().load_texture(format!("logo-{name}"), img, egui::TextureOptions::LINEAR));
                }
            }
            for g in &self.games {
                // injected with another build of Prism (from before an update)
                let older = g.injected && build.is_some() && g.build.is_some() && g.build != build;
                let working = self.busy.contains(&g.pid) || self.reloading.contains(&g.pid);
                let agent = self.agent.get(&g.pid).map(String::as_str).unwrap_or("");
                let stuck = g.injected && agent == "stayed loaded";
                let failed = agent.strip_prefix("failed: ").filter(|_| !g.injected && !working);
                let failed_word = failed.map(|why| format!("Couldn't start: {why}"));
                let (word, col) = if working && !g.injected {
                    ("Injecting…", t.accent)
                } else if stuck {
                    ("Off: restart the game to load Prism again", t.muted)
                } else if self.unloading.contains(&g.pid) {
                    ("Unloading…", t.muted)
                } else if g.injected && agent == "starting" {
                    ("Starting…", t.accent)
                } else if older {
                    ("Older version", t.accent)
                } else if g.injected {
                    ("Injected", t.good)
                } else if let Some(p) = &g.problem {
                    (p.as_str(), t.bad)
                } else if let Some(w) = &failed_word {
                    (w.as_str(), t.bad)
                } else if !g.is_189() {
                    ("Doesn't look like 1.8.9", t.faint)
                } else {
                    ("Not injected", t.faint)
                };
                widgets::card(ui, |ui| {
                    ui.horizontal(|ui| {
                        let tint = if col == t.faint { t.muted } else { col };
                        let logo = self.logo_textures.get(&g.client().0).or_else(|| self.icon_textures.get(&g.pid));
                        match logo {
                            Some(tex) => widgets::image_tile(ui, tex, tint, 44.0),
                            None => widgets::icon_tile(ui, Icon::Cube, tint, 44.0),
                        };
                        ui.add_space(4.0);
                        ui.vertical(|ui| {
                            // room for the buttons on the right: none, one, or Unload and Reload
                            let buttons = if working {
                                40.0
                            } else if stuck || (g.problem.is_some() && !g.injected) {
                                10.0
                            } else if g.injected && older {
                                200.0
                            } else {
                                110.0
                            };
                            ui.set_max_width(ui.available_width() - buttons);
                            ui.spacing_mut().item_spacing.y = 0.0;
                            ui.add_space(3.0);
                            let (name, detail) = g.client();
                            ui.add(egui::Label::new(semi(&name, 15.0).color(t.text)).truncate())
                                .on_hover_text(&g.title);
                            widgets::status_detail(ui, word, col, &detail);
                        });
                        ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                            if working {
                                ui.add(egui::Spinner::new().size(18.0).color(t.accent));
                            } else if stuck || (g.problem.is_some() && !g.injected) {
                                // unloading again would wait forever / it can't go in: nothing to press
                            } else if g.injected {
                                if Btn::secondary("Unload")
                                    .show(ui)
                                    .on_hover_text("Takes Prism out of this game")
                                    .clicked()
                                {
                                    clicks.game = Some((g.pid, GameAction::Unload));
                                }
                                if older
                                    && Btn::primary("Reload")
                                        .show(ui)
                                        .on_hover_text("Switches this game to the new version")
                                        .clicked()
                                {
                                    clicks.game = Some((g.pid, GameAction::Reload));
                                }
                            } else if Btn::new("Inject", if g.is_189() { Look::Primary } else { Look::Secondary })
                                .enabled(self.install.is_ok())
                                .show(ui)
                                .on_hover_text(if g.is_189() { "Adds Prism to this game" } else { "Prism is for Minecraft 1.8.9" })
                                .clicked()
                            {
                                clicks.game = Some((g.pid, GameAction::Inject));
                            }
                        });
                    });
                });
            }
            ui.add_space(6.0);
            let launchers = crate::launch::find();
            if !launchers.is_empty() {
                widgets::card(ui, |ui| {
                    widgets::section_label(ui, "Start with Prism");
                    ui.spacing_mut().item_spacing.y = 2.0;
                    for (i, l) in launchers.iter().enumerate() {
                        let (_, start) = widgets::row(
                            ui,
                            l.name,
                            "Starts it with Prism already loaded. Use it if injecting fails",
                            70.0,
                            |ui| Btn::secondary("Start").small().enabled(self.install.is_ok()).show(ui).clicked(),
                        );
                        if start {
                            clicks.launch = Some(i);
                        }
                    }
                });
                ui.add_space(6.0);
            }
            let before = self.settings.clone();
            widgets::card(ui, |ui| {
                widgets::section_label(ui, "App");
                ui.spacing_mut().item_spacing.y = 2.0;
                widgets::row(
                    ui,
                    "Auto-inject",
                    "Adds Prism to 1.8.9 games when they open",
                    40.0,
                    |ui| {
                        widgets::switch(ui, &mut self.settings.auto_inject);
                    },
                );
                widgets::row(
                    ui,
                    "Check for updates",
                    "Looks for a new version every hour",
                    40.0,
                    |ui| {
                        widgets::switch(ui, &mut self.settings.check_updates);
                    },
                );
            });
            if self.settings.check_updates != before.check_updates {
                self.check_updates
                    .store(self.settings.check_updates, Ordering::Relaxed);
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
        });
    }

    /// What's new after an update, and the update on offer.
    fn updates(&mut self, ui: &mut Ui, clicks: &mut Clicks) {
        let t = self.theme;
        if let Some(lines) = &self.whats_new {
            let mut dismiss = false;
            widgets::card(ui, |ui| {
                ui.horizontal(|ui| {
                    widgets::icon_tile(ui, Icon::Check, t.good, 44.0);
                    ui.add_space(4.0);
                    ui.vertical(|ui| {
                        ui.set_max_width(ui.available_width() - 80.0);
                        ui.spacing_mut().item_spacing.y = 0.0;
                        ui.add_space(3.0);
                        ui.label(
                            semi(format!("Updated to v{}", env!("CARGO_PKG_VERSION")), 15.0)
                                .color(t.text),
                        );
                        ui.label(
                            RichText::new("Here's what changed")
                                .size(12.5)
                                .color(t.muted),
                        );
                    });
                    ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                        dismiss = Btn::secondary("Got it").small().show(ui).clicked();
                    });
                });
                bullets(ui, &t, lines);
            });
            if dismiss {
                update::dismiss_whats_new(&self.home);
                self.whats_new = None;
            }
        }
        let Some(rel) = &self.update else { return };
        widgets::card(ui, |ui| {
            ui.horizontal(|ui| {
                widgets::icon_tile(ui, Icon::ArrowUp, t.accent, 44.0);
                ui.add_space(4.0);
                ui.vertical(|ui| {
                    ui.set_max_width(ui.available_width() - 110.0);
                    ui.spacing_mut().item_spacing.y = 0.0;
                    ui.add_space(3.0);
                    ui.label(semi(format!("Prism {} is ready", rel.version), 15.0).color(t.text));
                    let line = match &self.downloading {
                        Some(p) => format!(
                            "Downloading… {} of {}",
                            mb(p.load(Ordering::Relaxed)),
                            mb(rel.exe_size)
                        ),
                        None => "Installs in a few seconds, then the app restarts".to_string(),
                    };
                    ui.label(RichText::new(line).size(12.5).color(t.muted));
                });
                ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                    if self.downloading.is_none() {
                        clicks.update = Btn::primary("Update").show(ui).clicked();
                    } else {
                        ui.add(egui::Spinner::new().size(18.0).color(t.accent));
                    }
                });
            });
            if let Some(p) = &self.downloading {
                ui.add_space(10.0);
                let done = p.load(Ordering::Relaxed) as f32;
                widgets::progress(ui, done / rel.exe_size.max(1) as f32);
            }
            let lines = update::note_lines(&rel.notes);
            if !lines.is_empty() {
                bullets(ui, &t, &lines);
            }
        });
    }

    fn prism(&mut self, ui: &mut Ui, clicks: &mut Clicks) {
        let core = files::CORE_SETTINGS;
        let asked = self.confirm_reset.as_deref() == Some(core);
        let has = self.schemas.contains_key(core);
        self.header(ui, "Prism", "The menu and how Prism talks to you.", |ui| {
            if has {
                reset_button(ui, core, asked, clicks);
            }
            if Btn::ghost("Run setup").small().show(ui).on_hover_text("Keys and features, step by step").clicked() {
                clicks.page = Some(Page::Setup(0));
            }
        });
        let game_running = self.games.iter().any(|g| g.injected);
        Self::body(ui, "prism", |ui| match self.schemas.get(core) {
            Some(sections) => {
                let empty = Map::new();
                let values = self.values.get(core).unwrap_or(&empty);
                clicks.settings.extend(settings_ui::show(
                    ui,
                    &mut self.edit,
                    core,
                    sections,
                    values,
                    game_running,
                    &mut |_: &mut Ui, _: &str| {},
                    &|_: &str| true,
                ));
                saves_instantly(ui, &self.theme);
            }
            None => widgets::card(ui, |ui| {
                widgets::empty(
                    ui,
                    Icon::Sliders,
                    "Nothing here yet",
                    "Inject Prism into a game once and its settings show up here.",
                );
            }),
        });
    }

    /// Search results: pages and sources to open, then every matching setting, editable here.
    fn search_page(&mut self, ui: &mut Ui, clicks: &mut Clicks) {
        let t = self.theme;
        let q = self.search.trim().to_string();
        self.header(ui, "Search", &format!("Settings matching \u{201C}{q}\u{201D}"), |_| {});
        let m = |texts: &[&str]| settings_ui::matches(&q, texts);
        // pages and sources to open
        let mut jumps: Vec<(String, Page)> = Vec::new();
        for (label, page) in [
            ("Home", Page::Home),
            ("Prism", Page::Prism),
            ("Sources and keys", Page::Sources),
        ] {
            if m(&[label]) {
                jumps.push((label.to_string(), page));
            }
        }
        for p in &self.plugins {
            if m(&[&p.name, &p.description]) {
                jumps.push((p.name.clone(), Page::Plugin(p.file.clone())));
            }
        }
        for src in self.sources.iter().flatten() {
            if m(&["Sources and keys", &src.label, &src.what, &src.host]) {
                jumps.push((format!("Sources and keys  ·  {}", src.label), Page::Sources));
            }
        }
        for (label, page) in [("Get plugins", Page::Catalog), ("Log", Page::Log)] {
            if m(&[label]) {
                jumps.push((label.to_string(), page));
            }
        }
        jumps.truncate(6);
        // settings: Prism's own, then each plugin that's on and loads
        let mut groups: Vec<(String, Vec<files::SectionSchema>)> = Vec::new();
        if let Some(secs) = self.schemas.get(files::CORE_SETTINGS) {
            groups.push((files::CORE_SETTINGS.to_string(), settings_ui::search(&q, "Prism", secs)));
        }
        for p in &self.plugins {
            let Some(id) = p.id.clone() else { continue };
            if p.error.is_some() || self.disabled.contains(&id) {
                continue;
            }
            if let Some(secs) = self.schemas.get(&id) {
                groups.push((id, settings_ui::search(&q, &p.name, secs)));
            }
        }
        groups.retain(|(_, secs)| !secs.is_empty());
        let game_running = self.games.iter().any(|g| g.injected);
        Self::body(ui, "search", |ui| {
            if jumps.is_empty() && groups.is_empty() {
                widgets::card(ui, |ui| {
                    widgets::empty(ui, Icon::Search, "Nothing matches", "Try another word.");
                });
                return;
            }
            if !jumps.is_empty() {
                widgets::card(ui, |ui| {
                    ui.spacing_mut().item_spacing.y = 2.0;
                    for (label, page) in jumps {
                        let (_, open) = widgets::row(ui, &label, "", 70.0, |ui| {
                            Btn::ghost("Open").small().show(ui).clicked()
                        });
                        if open {
                            clicks.page = Some(page);
                        }
                    }
                });
            }
            let empty = Map::new();
            let sources = self.sources.clone().unwrap_or_default();
            for (id, secs) in &groups {
                let values = self.values.get(id).unwrap_or(&empty);
                let key_edits = &mut self.key_edits;
                let name = self.plugins.iter().find(|p| p.id.as_deref() == Some(id.as_str())).map(|p| p.name.clone());
                let mut source = |ui: &mut Ui, sid: &str| {
                    if let Some(src) = sources.iter().find(|s| s.id == sid) {
                        source_body(ui, &t, src, name.as_deref(), key_edits, game_running, clicks);
                    }
                };
                let source_on = |sid: &str| sources.iter().find(|s| s.id == sid).is_none_or(|s| s.enabled);
                let acts = settings_ui::show(ui, &mut self.edit, id, secs, values, game_running, &mut source, &source_on);
                clicks.settings.extend(acts);
            }
            if !groups.is_empty() {
                saves_instantly(ui, &t);
            }
        });
    }

    /// Sources and keys: each web source plugins use, with its key (never shown, only whether one
    /// is saved), an on/off switch and the last test.
    fn sources_page(&mut self, ui: &mut Ui, clicks: &mut Clicks) {
        let t = self.theme;
        let game_running = self.games.iter().any(|g| g.injected);
        let sources = self.sources.clone();
        let any = sources.as_ref().is_some_and(|s| !s.is_empty());
        self.header(ui, "Sources and keys", "Your API keys, kept encrypted on this PC", |ui| {
            if any
                && Btn::secondary("Test all")
                    .enabled(game_running)
                    .show(ui)
                    .on_disabled_hover_text("Tests run in the game: open Minecraft with Prism")
                    .clicked()
            {
                clicks.tests.push(None);
            }
        });
        Self::body(ui, "sources", |ui| {
            let Some(list) = sources.filter(|s| !s.is_empty()) else {
                widgets::card(ui, |ui| {
                    widgets::empty(
                        ui,
                        Icon::Key,
                        "No sources yet",
                        "Sources that need a key show up here.",
                    );
                });
                return;
            };
            for src in &list {
                widgets::card(ui, |ui| source_body(ui, &t, src, None, &mut self.key_edits, game_running, clicks));
            }
            ui.add_space(4.0);
            ui.label(
                RichText::new("Keys are encrypted and only sent to their own site. Plugins can read them: install only ones you trust.")
                    .size(12.0)
                    .color(t.faint),
            );
        });
    }

    fn plugin(&mut self, ui: &mut Ui, file: &str, clicks: &mut Clicks) {
        let t = self.theme;
        let Some(p) = self.plugins.iter().find(|p| p.file == file).cloned() else {
            return;
        };
        let id = p.id.clone().unwrap_or_default();
        let enabled = !self.disabled.contains(&id);
        let newer = self
            .plugin_updates()
            .into_iter()
            .find(|(pid, _)| pid == &id)
            .map(|(_, e)| e);
        let subtitle = if p.description.is_empty() {
            "No description".to_string()
        } else {
            p.description.clone()
        };
        self.header(ui, &p.name, &subtitle, |ui| {
            ui.add_space(4.0);
            if p.id.is_some() {
                let mut on = enabled;
                if widgets::switch(ui, &mut on)
                    .on_hover_text(if on {
                        "On: click to turn off"
                    } else {
                        "Off: click to turn on"
                    })
                    .changed()
                {
                    clicks.toggles.push((id.clone(), on));
                }
                ui.label(
                    RichText::new(if enabled { "On" } else { "Off" })
                        .size(13.0)
                        .color(t.muted),
                );
            }
        });
        let game_running = self.games.iter().any(|g| g.injected);
        let asked = self.confirm_remove.as_deref() == Some(file);
        Self::body(ui, ("plugin", file), |ui| {
            // version, file, update
            ui.horizontal(|ui| {
                if !p.version.is_empty() {
                    chip(ui, &t, &format!("v{}", p.version.trim_start_matches('v')));
                }
                chip(ui, &t, if p.builtin { "Built into Prism" } else { &p.file });
                ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                    if p.id.is_some() && enabled && self.schemas.contains_key(&id) {
                        reset_button(ui, &id, self.confirm_reset.as_deref() == Some(id.as_str()), clicks);
                    }
                    if self.installing.contains(&id) {
                        ui.add(egui::Spinner::new().size(18.0).color(t.accent));
                    } else if let Some(e) = &newer {
                        if Btn::primary(&format!("Update to {}", e.version))
                            .small()
                            .icon(Icon::ArrowUp)
                            .show(ui)
                            .clicked()
                        {
                            clicks.plugin = Some(PluginAction::Install(Box::new(e.clone())));
                        }
                    }
                });
            });
            ui.add_space(12.0);
            if let Some(e) = &p.error {
                notice(ui, &t, Icon::Close, t.bad, "This plugin can't load", e);
            } else if !p.builtin && self.untrusted.contains(&id) {
                notice(
                    ui,
                    &t,
                    Icon::Plugin,
                    t.bad,
                    "Not from the Prism catalog",
                    "Plugins can do anything on your PC. Only turn it on if you trust where it came from.",
                );
            }
            match self.schemas.get(&id).filter(|_| p.id.is_some()) {
                Some(sections) => {
                    let empty = Map::new();
                    let values = self.values.get(&id).unwrap_or(&empty);
                    let sources = self.sources.clone().unwrap_or_default();
                    let key_edits = &mut self.key_edits;
                    let name = p.name.clone();
                    let mut source = |ui: &mut Ui, sid: &str| {
                        if let Some(src) = sources.iter().find(|s| s.id == sid) {
                            source_body(ui, &t, src, Some(name.as_str()), key_edits, game_running, clicks);
                        }
                    };
                    let source_on = |sid: &str| sources.iter().find(|s| s.id == sid).is_none_or(|s| s.enabled);
                    let acts = settings_ui::show(ui, &mut self.edit, &id, sections, values, game_running, &mut source, &source_on);
                    clicks.settings.extend(acts);
                }
                None if p.error.is_none() => widgets::card(ui, |ui| {
                    widgets::empty(
                        ui,
                        Icon::Sliders,
                        "No settings",
                        "Settings show up here once the plugin has run.",
                    );
                }),
                None => {}
            }
            ui.add_space(4.0);
            if p.builtin {
                if self.schemas.contains_key(&id) {
                    saves_instantly(ui, &t);
                }
                return;
            }
            ui.horizontal(|ui| {
                let b = if asked {
                    Btn::new("Click again to remove", Look::DangerSolid)
                        .icon(Icon::Trash)
                        .small()
                        .show(ui)
                } else {
                    Btn::new("Remove plugin", Look::Danger)
                        .icon(Icon::Trash)
                        .small()
                        .show(ui)
                };
                if self.schemas.contains_key(&id) {
                    ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                        saves_instantly(ui, &t)
                    });
                }
                if b.on_hover_text("Deletes the plugin's file").clicked() {
                    if asked {
                        clicks.plugin = Some(PluginAction::Remove(p.file.clone()));
                        clicks.confirm = Some(None);
                    } else {
                        clicks.confirm = Some(Some(p.file.clone()));
                    }
                }
            });
        });
    }

    fn catalog_page(&mut self, ui: &mut Ui, clicks: &mut Clicks) {
        let t = self.theme;
        let mut reload = false;
        self.header(ui, "Get plugins", "Approved on the Prism website.", |ui| {
            if Btn::secondary("Open folder")
                .icon(Icon::Folder)
                .small()
                .show(ui)
                .on_hover_text("The plugins folder")
                .clicked()
            {
                open_folder(&self.home.join("plugins"));
            }
            if Btn::ghost("")
                .icon(Icon::Refresh)
                .small()
                .enabled(!self.catalog_loading)
                .show(ui)
                .on_hover_text("Refresh")
                .clicked()
            {
                reload = true;
            }
        });
        if reload {
            self.catalog_error = None;
            self.load_catalog();
        }
        Self::body(ui, "catalog", |ui| {
            if let Some(e) = self.catalog_error.clone() {
                let retry = widgets::card(ui, |ui| {
                    ui.horizontal(|ui| {
                        widgets::icon_tile(ui, Icon::Close, t.bad, 40.0);
                        ui.vertical(|ui| {
                            ui.set_max_width(ui.available_width() - 90.0);
                            ui.spacing_mut().item_spacing.y = 0.0;
                            ui.add_space(2.0);
                            ui.label(semi("Couldn't load plugins", 14.5).color(t.text));
                            ui.add(
                                egui::Label::new(RichText::new(e).size(12.5).color(t.muted)).wrap(),
                            );
                        });
                        ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                            Btn::secondary("Retry").small().show(ui).clicked()
                        })
                        .inner
                    })
                    .inner
                });
                if retry {
                    self.catalog_error = None;
                    self.load_catalog();
                }
            }
            let Some(list) = &self.catalog else {
                if self.catalog_loading || self.catalog_error.is_none() {
                    for _ in 0..3 {
                        widgets::card(ui, |ui| {
                            ui.horizontal(|ui| {
                                widgets::skeleton(ui, 44.0, 44.0);
                                ui.vertical(|ui| {
                                    ui.add_space(4.0);
                                    widgets::skeleton(ui, 160.0, 12.0);
                                    widgets::skeleton(ui, 280.0, 10.0);
                                });
                            });
                        });
                    }
                }
                return;
            };
            if list.is_empty() {
                widgets::card(ui, |ui| {
                    widgets::empty(
                        ui,
                        Icon::Plugin,
                        "No plugins yet",
                        "Approved plugins show up here.",
                    );
                });
            }
            self.catalog_cards(ui, list, clicks);
        });
    }

    // -----------------------------------------------------------------------------------------
    // First-run setup: keys, then the built-ins, then plugins to add (once the catalog has some)

    fn setup_steps(&self) -> usize {
        let plugins = self.catalog.as_ref().is_some_and(|l| l.iter().any(|e| e.id != "example"));
        if plugins { 3 } else { 2 }
    }

    fn setup(&mut self, ui: &mut Ui, step: u8, clicks: &mut Clicks) {
        let t = self.theme;
        let steps = self.setup_steps();
        let step = (step as usize).min(steps - 1);
        let (title, sub) = match step {
            0 => ("Welcome to Prism", "Add your keys. You can skip any and add them later."),
            1 => ("Pick your features", "Everything starts on. You can change it anytime."),
            _ => ("Add plugins", "Extra features from other players, approved on the Prism website."),
        };
        self.header(ui, title, sub, |ui| {
            if Btn::ghost("Skip setup").small().show(ui).clicked() {
                clicks.setup = Some(false);
            }
        });
        // progress: one bar per step
        let (bar, _) = ui.allocate_exact_size(vec2((ui.available_width() - 30.0).max(100.0), 4.0), Sense::hover());
        let gap = 6.0;
        let w = (bar.width() - gap * (steps as f32 - 1.0)) / steps as f32;
        for i in 0..steps {
            let x = bar.left() + i as f32 * (w + gap);
            let r = Rect::from_min_size(pos2(x, bar.top()), vec2(w, bar.height()));
            ui.painter().rect_filled(r, 2.0, if i <= step { t.accent } else { semi_alpha(t.faint) });
        }
        ui.add_space(14.0);
        let game_running = self.games.iter().any(|g| g.injected);
        let mut next = false;
        egui::ScrollArea::vertical()
            .id_salt(("setup", step))
            .auto_shrink([false, false])
            .max_height((ui.available_height() - 72.0).max(120.0))
            .show(ui, |ui| {
            ui.set_max_width(ui.available_width() - 30.0);
            ui.add_space(2.0);
            match step {
                0 => {
                    for &(id, label, what, url) in SETUP_KEYS {
                        let mut src = self
                            .sources
                            .as_ref()
                            .and_then(|l| l.iter().find(|s| s.id == id))
                            .cloned()
                            .unwrap_or_else(|| files::SourceState {
                                id: id.into(),
                                label: label.into(),
                                what: what.into(),
                                needs_key: true,
                                enabled: true,
                                ..Default::default()
                            });
                        src.has_key |= self.saved_keys.contains(id);
                        widgets::card(ui, |ui| {
                            source_body(ui, &t, &src, None, &mut self.key_edits, game_running, clicks);
                            ui.add_space(2.0);
                            link(ui, &t, "Get a key", url);
                        });
                    }
                    ui.add_space(4.0);
                    ui.label(
                        RichText::new("Keys are encrypted and only sent to their own site. Plugins can read them: install only ones you trust.")
                            .size(12.0)
                            .color(t.faint),
                    );
                }
                1 => {
                    let builtins: Vec<files::PluginFile> =
                        self.plugins.iter().filter(|p| p.builtin && p.id.is_some()).cloned().collect();
                    for p in builtins {
                        let id = p.id.clone().unwrap_or_default();
                        let mut on = !self.disabled.contains(&id);
                        widgets::card(ui, |ui| {
                            ui.horizontal(|ui| {
                                plugin_tile(ui, &self.look(&p), if on { t.accent } else { t.muted }, 38.0);
                                ui.add_space(4.0);
                                ui.vertical(|ui| {
                                    ui.set_max_width(ui.available_width() - 70.0);
                                    ui.spacing_mut().item_spacing.y = 1.0;
                                    ui.add_space(1.0);
                                    ui.label(semi(&p.name, 15.0).color(if on { t.text } else { t.muted }));
                                    if !p.description.is_empty() {
                                        ui.add(
                                            egui::Label::new(RichText::new(&p.description).size(12.5).color(t.muted))
                                                .wrap(),
                                        );
                                    }
                                });
                                ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                                    if widgets::switch(ui, &mut on).changed() {
                                        clicks.toggles.push((id.clone(), on));
                                    }
                                });
                            });
                        });
                    }
                }
                _ => {
                    if let Some(list) = &self.catalog {
                        self.catalog_cards(ui, list, clicks);
                    }
                }
            }
            ui.add_space(8.0);
        });
        // Back and Next stay below the list
        ui.add_space(14.0);
        ui.horizontal(|ui| {
            ui.set_max_width(ui.available_width() - 30.0);
            {
                if step > 0 && Btn::secondary("Back").show(ui).clicked() {
                    clicks.page = Some(Page::Setup(step as u8 - 1));
                }
                ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                    if step + 1 < steps {
                        if Btn::primary("Next").show(ui).clicked() {
                            next = true;
                            clicks.page = Some(Page::Setup(step as u8 + 1));
                        }
                    } else if Btn::primary("Done").icon(Icon::Check).show(ui).clicked() {
                        next = true;
                        clicks.setup = Some(true);
                    }
                });
            }
        });
        // a key pasted but not saved yet is saved on Next, Done and Skip
        if next || clicks.setup == Some(false) {
            for &(id, ..) in SETUP_KEYS {
                if let Some(k) = self.key_edits.get(id).map(|k| k.trim().to_string()).filter(|k| !k.is_empty()) {
                    if !clicks.keys.iter().any(|(i, _)| i == id) {
                        clicks.keys.push((id.to_string(), k));
                    }
                }
            }
        }
    }

    /// A card for each plugin in the catalog, with Install, Update or Installed.
    fn catalog_cards(&self, ui: &mut Ui, list: &[catalog::Entry], clicks: &mut Clicks) {
        let t = self.theme;
        for e in list {
            let offer = self.offer(e);
            widgets::card(ui, |ui| {
                ui.horizontal(|ui| {
                    // an installed plugin shows its icon; others their first letter
                    match self.plugins.iter().find(|p| p.id.as_deref() == Some(e.id.as_str())) {
                        Some(p) => plugin_tile(ui, &self.look(p), t.accent, 44.0),
                        None => widgets::letter_tile(ui, &e.name, t.accent, 44.0),
                    }
                    ui.add_space(4.0);
                    ui.vertical(|ui| {
                        ui.set_max_width(ui.available_width() - 130.0);
                        ui.spacing_mut().item_spacing.y = 1.0;
                        ui.add_space(2.0);
                        ui.horizontal(|ui| {
                            ui.label(semi(&e.name, 15.0).color(t.text));
                            ui.label(
                                RichText::new(format!(
                                    "v{}",
                                    e.version.trim_start_matches('v')
                                ))
                                .size(12.5)
                                .color(t.faint),
                            );
                        });
                        if !e.description.is_empty() {
                            ui.add(
                                egui::Label::new(
                                    RichText::new(&e.description).size(13.0).color(t.muted),
                                )
                                .wrap(),
                            );
                        }
                        ui.horizontal(|ui| {
                            ui.spacing_mut().item_spacing.x = 4.0;
                            let by = [e.author.as_str(), e.category.as_str()]
                                .iter()
                                .filter(|s| !s.is_empty())
                                .copied()
                                .collect::<Vec<_>>()
                                .join(" · ");
                            if !by.is_empty() {
                                ui.label(
                                    RichText::new(format!("by {by}")).size(12.0).color(t.faint),
                                );
                            }
                            if e.page.starts_with("https://github.com/") {
                                ui.label(RichText::new("·").size(12.0).color(t.faint));
                                link(ui, &t, "Source", &e.page);
                            }
                        });
                    });
                    ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                        if self.installing.contains(&e.id) {
                            ui.add(egui::Spinner::new().size(18.0).color(t.accent));
                            return;
                        }
                        match &offer {
                            Offer::Install => {
                                if Btn::primary("Install")
                                    .icon(Icon::Download)
                                    .show(ui)
                                    .clicked()
                                {
                                    clicks.plugin =
                                        Some(PluginAction::Install(Box::new(e.clone())));
                                }
                            }
                            Offer::Update => {
                                if Btn::primary("Update")
                                    .icon(Icon::ArrowUp)
                                    .show(ui)
                                    .clicked()
                                {
                                    clicks.plugin =
                                        Some(PluginAction::Install(Box::new(e.clone())));
                                }
                            }
                            Offer::Installed => {
                                let r = pill(ui, &t, Some(Icon::Check), "Installed", t.good);
                                if r.on_hover_text("Open its page")
                                    .on_hover_cursor(egui::CursorIcon::PointingHand)
                                    .clicked()
                                {
                                    if let Some(p) = self
                                        .plugins
                                        .iter()
                                        .find(|p| p.id.as_deref() == Some(e.id.as_str()))
                                    {
                                        clicks.page = Some(Page::Plugin(p.file.clone()));
                                    }
                                }
                            }
                            Offer::NeedsPrism(v) => {
                                pill(ui, &t, None, &format!("Needs Prism {v}"), t.muted);
                            }
                        }
                    });
                });
            });
        }
    }

    /// The Report a bug window: a note, then Send (the logs go with it, keys taken out).
    fn report_window(&mut self, ctx: &egui::Context) {
        let t = self.theme;
        let Some(rep) = self.report.as_mut() else { return };
        let (mut send, mut close) = (false, false);
        egui::Window::new("Report a bug")
            .collapsible(false)
            .resizable(false)
            .anchor(egui::Align2::CENTER_CENTER, vec2(0.0, 0.0))
            .show(ctx, |ui| {
                ui.set_width(360.0);
                ui.add_enabled_ui(!rep.sending, |ui| {
                    ui.add(
                        egui::TextEdit::multiline(&mut rep.note)
                            .hint_text(RichText::new("What went wrong, and what were you doing?").color(t.faint))
                            .char_limit(crate::report::NOTE_MAX)
                            .desired_rows(4)
                            .desired_width(f32::INFINITY),
                    );
                });
                ui.add_space(4.0);
                ui.label(RichText::new("Prism's logs go with it, with your keys taken out.").size(12.0).color(t.muted));
                if let Some(e) = &rep.error {
                    ui.label(RichText::new(e).size(12.5).color(t.bad));
                }
                ui.add_space(8.0);
                ui.horizontal(|ui| {
                    let ready = !rep.sending && !rep.note.trim().is_empty();
                    let label = if rep.sending { "Sending…" } else { "Send" };
                    if ui.add_enabled_ui(ready, |ui| Btn::primary(label).small().show(ui)).inner.clicked() {
                        send = true;
                    }
                    if Btn::secondary("Cancel").small().show(ui).clicked() {
                        close = true;
                    }
                });
            });
        if close {
            self.report = None;
        } else if send {
            self.send_report(ctx);
        }
    }

    fn log_page(&mut self, ui: &mut Ui) {
        let t = self.theme;
        let mut copy = false;
        let mut pick = None;
        let shown = if self.log_app { 1 } else { 0 };
        self.header(ui, "Log", "What Prism did, newest at the bottom.", |ui| {
            if Btn::secondary("Open folder")
                .icon(Icon::Folder)
                .small()
                .show(ui)
                .clicked()
            {
                open_folder(&self.home.join("logs"));
            }
            copy = Btn::ghost("Copy")
                .icon(Icon::Copy)
                .small()
                .show(ui)
                .on_hover_text("Copy the log")
                .clicked();
        });
        ui.horizontal(|ui| {
            pick = widgets::segmented(ui, egui::Id::new("log-tab"), &["Game".to_string(), "App".to_string()], shown);
        });
        ui.add_space(10.0);
        if let Some(i) = pick {
            self.log_app = i == 1;
        }
        let text = if self.log_app { self.app_log.clone() } else { self.log.clone() };
        if copy {
            ui.ctx().copy_text(text.clone());
            self.status = Some(("Copied the log".into(), true));
        }
        let h = ui.available_height() - 14.0;
        ui.allocate_ui(vec2(ui.available_width() - 30.0, h), |ui| {
            let frame = egui::Frame::none()
                .fill(t.card)
                .rounding(14.0)
                .shadow(t.soft_shadow(0.55))
                .inner_margin(Margin::symmetric(16.0, 12.0))
                .show(ui, |ui| {
                    ui.set_min_size(ui.available_size());
                    if text.is_empty() {
                        let note = if self.log_app { "The app writes here when it injects or updates." } else { "Prism writes here once it runs in a game." };
                        widgets::empty(ui, Icon::Log, "Nothing yet", note);
                        return;
                    }
                    ui.style_mut().interaction.selectable_labels = true;
                    egui::ScrollArea::both()
                        .auto_shrink([false, false])
                        .stick_to_bottom(true)
                        .show(ui, |ui| {
                            ui.label(log_text(&text, &t));
                        });
                });
            widgets::outline(ui.painter(), frame.response.rect, 14.0, t.card_border);
        });
    }

    // -----------------------------------------------------------------------------------------

    /// Textures for plugins' own icon pictures: made once per picture, dropped when it's gone.
    fn sync_pictures(&mut self, ctx: &egui::Context) {
        let pics: Vec<&std::sync::Arc<crate::icons::Picture>> = self.plugins.iter().filter_map(|p| p.picture.as_ref()).collect();
        self.picture_textures.retain(|k, _| pics.iter().any(|p| &p.key == k));
        for pic in pics {
            if !self.picture_textures.contains_key(&pic.key) {
                let img = egui::ColorImage::from_rgba_unmultiplied(pic.size, &pic.rgba);
                let tex = ctx.load_texture(format!("plugin-icon-{}", pic.key), img, crate::icons::picture_options());
                self.picture_textures.insert(pic.key.clone(), tex);
            }
        }
    }

    /// How plugin `p`'s icon is drawn.
    fn look(&self, p: &files::PluginFile) -> PluginLook {
        PluginLook {
            name: p.icon.clone(),
            picture: p.picture.as_ref().and_then(|pic| self.picture_textures.get(&pic.key).cloned()),
        }
    }

    /// Installed plugins with a newer version on the website: (plugin id, catalog entry).
    fn plugin_updates(&self) -> Vec<(String, catalog::Entry)> {
        let mut out = Vec::new();
        for p in &self.plugins {
            let Some(id) = &p.id else { continue };
            let newer = self.catalog.iter().flatten().find(|e| {
                &e.id == id
                    && !catalog::needs_newer_prism(e)
                    && catalog::compare_versions(&e.version, &p.version).is_some_and(|o| o.is_gt())
            });
            if let Some(e) = newer {
                out.push((id.clone(), e.clone()));
            }
        }
        out
    }

    /// Does what was clicked.
    fn act(&mut self, ctx: &egui::Context, c: Clicks) {
        if c.check && !self.update_clicked && self.downloading.is_none() {
            self.update_clicked = true;
            self.update_at = Instant::now();
            self.status = Some(("Checking for updates…".into(), true));
            let _ = self.check_now.send(true);
        }
        if c.update && self.downloading.is_none() {
            self.start_update(ctx);
        }
        if let Some(done) = c.setup {
            self.settings.setup_done = true;
            if let Err(e) = files::save_settings(&self.home, &self.settings) {
                self.status = Some((format!("Couldn't save: {e}"), false));
            } else if done {
                self.status = Some(("You're all set".into(), true));
            }
            self.page = Page::Home;
            self.page_at = Instant::now();
        }
        if let Some(p) = c.page {
            if !self.search.is_empty() {
                self.search.clear();
                self.page_at = Instant::now();
            }
            if p != self.page {
                self.page = p;
                self.page_at = Instant::now();
                self.confirm_remove = None;
                self.confirm_reset = None;
                if self.page == Page::Catalog
                    && (self.catalog.is_none()
                        || self
                            .catalog_at
                            .is_none_or(|t| t.elapsed() > Duration::from_secs(60)))
                {
                    self.load_catalog();
                }
            }
        }
        if let (Some(i), Ok(install)) = (c.launch, &self.install) {
            if let Some(l) = crate::launch::find().into_iter().nth(i) {
                let r = crate::launch::start(&l, &install.agent, &self.home.join("bin"), &install.build);
                files::app_log(&self.home, &format!("start {} with Prism: {}", l.name, r.as_ref().err().map_or("ok", |e| e.as_str())));
                self.status = Some(match r {
                    Ok(()) => (format!("Starting {} with Prism", l.name), true),
                    Err(e) => (e, false),
                });
            }
        }
        match c.game {
            Some((pid, GameAction::Inject)) => self.inject(pid),
            Some((pid, GameAction::Unload)) => self.unload(pid),
            Some((pid, GameAction::Reload)) => self.reload(pid),
            None => {}
        }
        if let Some(confirm) = c.confirm {
            self.confirm_remove = confirm;
        }
        if let Some(confirm) = c.confirm_reset {
            self.confirm_reset = confirm;
        }
        if let Some(id) = c.reset {
            self.last_write = Instant::now();
            match files::reset_values(&self.home, &id) {
                Ok(()) => {
                    self.values.insert(id, Map::new());
                    self.status = Some(("Settings reset".into(), true));
                }
                Err(e) => self.status = Some((format!("Couldn't reset: {e}"), false)),
            }
        }
        match c.plugin {
            Some(PluginAction::Install(e)) => self.install_plugin(*e),
            Some(PluginAction::Remove(file)) => {
                let r = catalog::remove(&self.home.join("plugins"), &file);
                if r.is_ok() {
                    self.plugins.retain(|p| p.file != file);
                }
                files::app_log(
                    &self.home,
                    &format!(
                        "remove {file}: {}",
                        r.as_ref().err().map_or("ok", |e| e.as_str())
                    ),
                );
                self.status = Some(match r {
                    Ok(()) => (format!("Removed {file}"), true),
                    Err(e) => (format!("Couldn't remove: {e}"), false),
                });
                self.refresh();
            }
            None => {}
        }
        if !c.toggles.is_empty() || !c.settings.is_empty() || !c.keys.is_empty() || !c.source_toggles.is_empty() {
            self.last_write = Instant::now();
        }
        for (id, key) in c.keys {
            let removing = key.is_empty();
            match files::save_key(&self.home, &id, &key) {
                Ok(()) => {
                    self.key_edits.remove(&id);
                    if removing {
                        self.saved_keys.remove(&id);
                    } else {
                        self.saved_keys.insert(id.clone());
                    }
                    if let Some(s) = self.sources.as_mut().and_then(|l| l.iter_mut().find(|s| s.id == id)) {
                        s.has_key = !removing;
                        s.ok = None;
                        s.status = String::new();
                    }
                    self.status = Some((if removing { "Key removed".into() } else { "Key saved".into() }, true));
                }
                Err(e) => self.status = Some((format!("Couldn't save the key: {e}"), false)),
            }
        }
        for (id, on) in c.source_toggles {
            match files::set_source_enabled(&self.home, &id, on) {
                Ok(()) => {
                    if let Some(s) = self.sources.as_mut().and_then(|l| l.iter_mut().find(|s| s.id == id)) {
                        s.enabled = on;
                    }
                }
                Err(e) => self.status = Some((format!("Couldn't save: {e}"), false)),
            }
        }
        for id in c.tests {
            if let Err(e) = files::test_keys(&self.home, id.as_deref()) {
                self.status = Some((format!("Couldn't test: {e}"), false));
            }
        }
        for (id, on) in c.toggles {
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
        for a in c.settings {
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
    }
}

// ---------------------------------------------------------------------------------------------
// Pieces

enum Lead {
    Icon(Icon),
    /// a plugin: its icon on the left, its state as a dot on the right
    Plugin(PluginLook, Color32),
}

/// A rounded tile with a plugin's icon, like widgets::letter_tile.
fn plugin_tile(ui: &mut Ui, look: &PluginLook, color: Color32, size: f32) {
    let (rect, _) = ui.allocate_exact_size(vec2(size, size), Sense::hover());
    ui.painter().rect_filled(rect, size * 0.28, color.gamma_multiply(0.14));
    look.paint(ui.painter(), rect.shrink(size * 0.24), color);
}

/// How a plugin's icon is drawn: its picture, else its named icon (or the default).
#[derive(Clone)]
pub(crate) struct PluginLook {
    name: String,
    picture: Option<egui::TextureHandle>,
}

impl PluginLook {
    fn paint(&self, p: &egui::Painter, rect: Rect, color: Color32) {
        match &self.picture {
            Some(tex) => crate::icons::paint_picture(p, rect, tex, color),
            None => crate::icons::paint_named(p, rect, &self.name, color),
        }
    }
}

/// A sidebar entry, filled when it's the page shown.
/// The sidebar's search box. Ctrl+F jumps to it; Esc empties it.
fn search_box(ui: &mut Ui, t: &Theme, text: &mut String) {
    let id = egui::Id::new("settings-search");
    if ui.input_mut(|i| i.consume_key(egui::Modifiers::COMMAND, egui::Key::F)) {
        ui.memory_mut(|m| m.request_focus(id));
    }
    let focused = ui.memory(|m| m.has_focus(id));
    if focused && ui.input_mut(|i| i.consume_key(egui::Modifiers::NONE, egui::Key::Escape)) {
        text.clear();
        ui.memory_mut(|m| m.surrender_focus(id));
    }
    let edge = if focused { t.accent } else { t.ctrl_border };
    egui::Frame::none()
        .fill(t.ctrl)
        .stroke(theme::stroke(if focused { 1.2 } else { widgets::hairline(ui.ctx()) }, edge))
        .rounding(10.0)
        .inner_margin(Margin::symmetric(10.0, 7.0))
        .show(ui, |ui| {
            ui.horizontal(|ui| {
                ui.spacing_mut().item_spacing.x = 7.0;
                let (r, _) = ui.allocate_exact_size(vec2(14.0, 14.0), Sense::hover());
                widgets::paint_icon(ui.painter(), r, Icon::Search, t.muted);
                let clear = !text.is_empty();
                let w = ui.available_width() - if clear { 22.0 } else { 0.0 };
                ui.add(
                    egui::TextEdit::singleline(text)
                        .id(id)
                        .frame(false)
                        .margin(vec2(0.0, 0.0))
                        .hint_text(RichText::new("Search settings").color(t.faint))
                        .desired_width(w.max(40.0)),
                );
                if clear {
                    let (r, resp) = ui.allocate_exact_size(vec2(14.0, 14.0), Sense::click());
                    let c = if resp.hovered() { t.text } else { t.muted };
                    widgets::paint_icon(ui.painter(), r.shrink(1.5), Icon::Close, c);
                    if resp.on_hover_cursor(egui::CursorIcon::PointingHand).clicked() {
                        text.clear();
                    }
                }
            });
        });
}

fn nav_item(
    ui: &mut Ui,
    t: &Theme,
    on: bool,
    lead: Lead,
    label: &str,
    badge: Option<String>,
) -> egui::Response {
    let (rect, resp) = ui.allocate_exact_size(vec2(ui.available_width(), 36.0), Sense::click());
    let hover = ui
        .ctx()
        .animate_bool_with_time(resp.id.with("hover"), resp.hovered() && !on, 0.12);
    let sel = ui
        .ctx()
        .animate_bool_with_time(resp.id.with("on"), on, 0.16);
    let p = ui.painter();
    if sel > 0.0 {
        if t.light {
            p.add(t.soft_shadow(0.5 * sel).as_shape(rect, 10.0));
        }
        if t.glow != Color32::TRANSPARENT {
            widgets::outer_glow(p, rect, 10.0, t.glow.gamma_multiply(sel));
        }
        let edge = if t.nav_active_border != Color32::TRANSPARENT {
            t.nav_active_border
        } else if t.light {
            Color32::from_black_alpha(10)
        } else {
            Color32::TRANSPARENT
        };
        widgets::crisp_rect(p, rect, 10.0, t.nav_active.gamma_multiply(sel), edge.gamma_multiply(sel));
    } else if hover > 0.0 {
        p.rect_filled(rect, 10.0, t.nav_hover.gamma_multiply(hover));
    }
    let lead_c = pos2(rect.left() + 22.0, rect.center().y);
    let text_col = if on { t.nav_active_text } else { t.nav_text };
    match &lead {
        Lead::Icon(icon) => {
            let col = if on { t.accent } else { t.nav_text };
            widgets::paint_icon(
                p,
                Rect::from_center_size(lead_c, vec2(16.0, 16.0)),
                *icon,
                col,
            );
        }
        Lead::Plugin(look, _) => {
            let col = if on { t.accent } else { t.nav_text };
            look.paint(p, Rect::from_center_size(lead_c, vec2(17.0, 17.0)), col);
        }
    }
    let fnt = if on {
        widgets::semi_font(14.0)
    } else {
        widgets::font(14.0)
    };
    let dot = match &lead {
        Lead::Plugin(_, c) => Some(*c),
        _ => None,
    };
    let right = if badge.is_some() { 40.0 } else { 12.0 } + if dot.is_some() { 12.0 } else { 0.0 };
    let max_w = rect.width() - 40.0 - right;
    let galley = p.layout(label.to_string(), fnt, text_col, f32::INFINITY);
    let galley = if galley.size().x > max_w {
        let mut job = egui::text::LayoutJob::simple_singleline(
            label.to_string(),
            if on {
                widgets::semi_font(14.0)
            } else {
                widgets::font(14.0)
            },
            text_col,
        );
        job.wrap = egui::text::TextWrapping::truncate_at_width(max_w);
        ui.fonts(|f| f.layout_job(job))
    } else {
        galley
    };
    p.galley(
        pos2(rect.left() + 38.0, rect.center().y - galley.size().y / 2.0),
        galley,
        text_col,
    );
    if let Some(c) = dot {
        p.circle_filled(pos2(rect.right() - 14.0, rect.center().y), 3.0, c);
    }
    if let Some(b) = badge {
        let g = p.layout_no_wrap(b, widgets::semi_font(11.0), t.accent_text);
        let w = (g.size().x + 12.0).max(20.0);
        let r = Rect::from_center_size(
            pos2(rect.right() - 12.0 - if dot.is_some() { 12.0 } else { 0.0 } - w / 2.0, rect.center().y),
            vec2(w, 18.0),
        );
        p.rect_filled(r, 9.0, t.accent);
        p.galley(r.center() - g.size() / 2.0, g, t.accent_text);
    }
    resp.on_hover_cursor(egui::CursorIcon::PointingHand)
}

/// The update on offer, in the sidebar while another page is shown. True when Update is clicked.
/// Space between the sidebar's scrolling list and its footer (the divider sits in the middle).
const FOOT_GAP: f32 = 16.0;

/// The hairline between the sidebar and the page.
fn divider(t: &Theme) -> Color32 {
    if t.light {
        Color32::from_black_alpha(16)
    } else if t.border != Color32::TRANSPARENT {
        t.border.gamma_multiply(0.45)
    } else {
        Color32::from_white_alpha(10)
    }
}

/// `top` over `bottom`, both premultiplied.
fn over(top: Color32, bottom: Color32) -> Color32 {
    let k = 255 - top.a() as u32;
    let m = |t: u8, b: u8| (t as u32 + (b as u32 * k + 127) / 255).min(255) as u8;
    Color32::from_rgba_premultiplied(m(top.r(), bottom.r()), m(top.g(), bottom.g()), m(top.b(), bottom.b()), m(top.a(), bottom.a()))
}

/// `color` at the bottom of `rect`, fading to nothing at its top.
fn fade_up(p: &egui::Painter, rect: Rect, color: Color32) {
    let mut mesh = egui::Mesh::default();
    let clear = Color32::TRANSPARENT;
    for (pos, c) in [
        (rect.left_top(), clear),
        (rect.right_top(), clear),
        (rect.left_bottom(), color),
        (rect.right_bottom(), color),
    ] {
        mesh.colored_vertex(pos, c);
    }
    mesh.add_triangle(0, 1, 2);
    mesh.add_triangle(1, 3, 2);
    p.add(egui::Shape::mesh(mesh));
}

fn update_nudge(ui: &mut Ui, t: &Theme, version: &str, downloading: bool) -> bool {
    let mut go = false;
    let frame = egui::Frame::none()
        .fill(t.accent.gamma_multiply(0.1))
        .rounding(12.0)
        .inner_margin(Margin::same(12.0))
        .show(ui, |ui| {
            ui.set_width(ui.available_width());
            ui.spacing_mut().item_spacing.y = 2.0;
            ui.label(semi("Update ready", 13.5).color(t.text));
            ui.label(RichText::new(format!("Prism {version}")).size(12.5).color(t.muted));
            ui.add_space(6.0);
            if downloading {
                ui.add(egui::Spinner::new().size(16.0).color(t.accent));
            } else {
                go = Btn::primary("Update").small().show(ui).clicked();
            }
        });
    widgets::outline(ui.painter(), frame.response.rect, 12.0, t.accent.gamma_multiply(0.3));
    go
}

/// The quiet note under settings: there's no Save button.
fn saves_instantly(ui: &mut Ui, t: &Theme) {
    ui.horizontal(|ui| {
        ui.spacing_mut().item_spacing.x = 5.0;
        let (r, _) = ui.allocate_exact_size(vec2(13.0, 13.0), Sense::hover());
        widgets::paint_icon(ui.painter(), r, Icon::Check, t.faint);
        ui.label(
            RichText::new("Saves instantly")
                .size(12.5)
                .color(t.faint),
        );
    });
}

/// A wide card for something wrong.
/// Size of the built-in client logos (square, RGBA).
const LOGO: usize = 64;

/// The built-in logo of a client Prism knows, by its short name (GameProcess::client).
fn client_logo(name: &str) -> Option<&'static [u8]> {
    match name {
        "Lunar Client" => Some(include_bytes!("../assets/logos/lunar.rgba")),
        "Badlion Client" => Some(include_bytes!("../assets/logos/badlion.rgba")),
        "Minecraft" => Some(include_bytes!("../assets/logos/minecraft.rgba")),
        _ => None,
    }
}

fn notice(ui: &mut Ui, t: &Theme, icon: Icon, color: Color32, title: &str, text: &str) {
    widgets::card(ui, |ui| {
        ui.horizontal(|ui| {
            widgets::icon_tile(ui, icon, color, 40.0);
            ui.add_space(2.0);
            ui.vertical(|ui| {
                ui.spacing_mut().item_spacing.y = 0.0;
                ui.add_space(2.0);
                ui.label(semi(title, 14.5).color(t.text));
                ui.add(egui::Label::new(RichText::new(text).size(12.5).color(t.muted)).wrap());
            });
        });
    });
}

/// Release notes as a list.
fn bullets(ui: &mut Ui, t: &Theme, lines: &[String]) {
    ui.add_space(10.0);
    ui.spacing_mut().item_spacing.y = 4.0;
    for l in lines {
        ui.horizontal_top(|ui| {
            ui.add_space(4.0);
            let (r, _) = ui.allocate_exact_size(vec2(10.0, 18.0), Sense::hover());
            ui.painter()
                .circle_filled(pos2(r.center().x, r.top() + 9.0), 2.5, t.accent);
            ui.add_space(4.0);
            ui.add(egui::Label::new(RichText::new(l).size(13.0).color(t.text)).wrap());
        });
    }
}

/// A small rounded label with a quiet fill.
fn chip(ui: &mut Ui, t: &Theme, text: &str) {
    let frame = egui::Frame::none()
        .fill(t.ctrl)
        .rounding(7.0)
        .inner_margin(Margin::symmetric(8.0, 3.0))
        .show(ui, |ui| {
            ui.label(RichText::new(text).size(12.0).color(t.muted));
        });
    widgets::outline(ui.painter(), frame.response.rect, 7.0, t.ctrl_border);
}

/// A tinted rounded label, like "✓ Installed".
fn pill(ui: &mut Ui, t: &Theme, icon: Option<Icon>, text: &str, color: Color32) -> egui::Response {
    let g = ui
        .painter()
        .layout_no_wrap(text.to_string(), widgets::semi_font(12.5), color);
    let iw = if icon.is_some() { 18.0 } else { 0.0 };
    let (rect, resp) = ui.allocate_exact_size(vec2(g.size().x + 22.0 + iw, 28.0), Sense::click());
    let p = ui.painter();
    p.rect_filled(
        rect,
        14.0,
        color.gamma_multiply(if t.light { 0.12 } else { 0.16 }),
    );
    let mut x = rect.left() + 11.0;
    if let Some(i) = icon {
        widgets::paint_icon(
            p,
            Rect::from_center_size(pos2(x + 6.0, rect.center().y), vec2(12.0, 12.0)),
            i,
            color,
        );
        x += iw;
    }
    p.galley(pos2(x, rect.center().y - g.size().y / 2.0), g, color);
    resp
}

/// A link with a small arrow.
fn link(ui: &mut Ui, t: &Theme, text: &str, url: &str) {
    let r = ui
        .add(egui::Label::new(RichText::new(text).size(12.0).color(t.accent)).sense(Sense::click()))
        .on_hover_cursor(egui::CursorIcon::PointingHand)
        .on_hover_text(url);
    let ir = Rect::from_min_size(
        pos2(r.rect.right() + 1.0, r.rect.center().y - 5.0),
        vec2(10.0, 10.0),
    );
    widgets::paint_icon(ui.painter(), ir, Icon::External, t.accent);
    ui.add_space(10.0);
    if r.hovered() {
        ui.painter().hline(
            r.rect.x_range(),
            r.rect.bottom(),
            theme::stroke(1.0, t.accent.gamma_multiply(0.5)),
        );
    }
    if r.clicked() {
        ui.ctx().open_url(egui::OpenUrl::new_tab(url));
    }
}

/// A soft round glow (for the backdrop).
fn glow(p: &egui::Painter, c: egui::Pos2, r: f32, color: Color32) {
    let mut mesh = egui::Mesh::default();
    let rings = [(0.0, 1.0), (0.35, 0.7), (0.65, 0.35), (1.0, 0.0)];
    let n = 48;
    mesh.colored_vertex(c, color);
    for &(f, a) in &rings[1..] {
        for i in 0..n {
            let ang = i as f32 / n as f32 * std::f32::consts::TAU;
            mesh.colored_vertex(c + egui::Vec2::angled(ang) * r * f, color.gamma_multiply(a));
        }
    }
    for i in 0..n {
        let j = (i + 1) % n;
        mesh.add_triangle(0, 1 + i, 1 + j);
    }
    for ring in 0..2u32 {
        let a = 1 + ring * n;
        let b = a + n;
        for i in 0..n {
            let j = (i + 1) % n;
            mesh.add_triangle(a + i, b + i, b + j);
            mesh.add_triangle(a + i, b + j, a + j);
        }
    }
    p.add(egui::Shape::mesh(mesh));
}

/// Megabytes, one decimal.
/// A colour at a third of its strength (the steps not reached yet).
fn semi_alpha(c: Color32) -> Color32 {
    Color32::from_rgba_unmultiplied(c.r(), c.g(), c.b(), c.a() / 3)
}

fn mb(bytes: u64) -> String {
    format!("{:.1} MB", bytes as f64 / 1_048_576.0)
}

/// The log: times faint, the source quiet, warnings and errors coloured.
fn log_text(log: &str, t: &Theme) -> egui::text::LayoutJob {
    let mut job = egui::text::LayoutJob::default();
    let fnt = egui::FontId::monospace(12.0);
    let warn = Color32::from_rgb(0xE0, 0x9B, 0x2D);
    let mut add = |text: &str, col: Color32| job.append(text, 0.0, egui::TextFormat::simple(fnt.clone(), col));
    for line in log.lines() {
        let bad = line.contains("ERROR") || line.contains("Exception");
        let body = if bad {
            t.bad
        } else if line.contains("WARN") {
            warn
        } else {
            t.text.gamma_multiply(0.85)
        };
        // "12:34:56 INFO [source] message"
        let timed = line.len() > 9 && line.as_bytes()[2] == b':' && line.as_bytes()[5] == b':' && line.as_bytes()[8] == b' ';
        if timed && line.is_char_boundary(9) {
            add(&line[..9], t.faint);
            let rest = &line[9..];
            match rest.find("] ").filter(|_| rest.contains('[')) {
                Some(end) => {
                    add(&rest[..end + 2], if bad { t.bad } else { t.muted });
                    add(&rest[end + 2..], body);
                }
                None => add(rest, body),
            }
        } else {
            add(line, body);
        }
        add("\n", body);
    }
    job
}

/// One source on Sources and keys, or under its switch in a plugin's settings: name, last test,
/// switch, what it's for, and its key box (the key is never shown, only whether one is saved).
fn source_body(
    ui: &mut Ui,
    t: &Theme,
    src: &files::SourceState,
    // the plugin page it's on: that plugin's own words for what it's used for
    plugin: Option<&str>,
    key_edits: &mut HashMap<String, String>,
    game_running: bool,
    clicks: &mut Clicks,
) {
    ui.horizontal(|ui| {
        ui.label(semi(&src.label, 15.0).color(if src.enabled { t.text } else { t.muted }));
        let (word, color) = if !src.enabled {
            ("Off".to_string(), t.faint)
        } else if src.needs_key && !src.has_key {
            ("No key".to_string(), t.faint)
        } else {
            let c = match src.ok {
                Some(true) => t.good,
                Some(false) => t.bad,
                None => t.faint,
            };
            (src.status.clone(), c)
        };
        if !word.is_empty() {
            widgets::status(ui, &word, color);
        }
        ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
            if plugin.is_none() {
                let mut on = src.enabled;
                if widgets::switch(ui, &mut on).changed() {
                    clicks.source_toggles.push((src.id.clone(), on));
                }
            } else if !src.enabled && Btn::secondary("Turn on").small().show(ui).clicked() {
                // a plugin's page has one switch per feature: the source's own is on Sources and keys
                clicks.source_toggles.push((src.id.clone(), true));
            }
        });
    });
    let what = plugin
        .and_then(|n| src.whats.iter().find(|(k, w)| k == n && !w.is_empty()))
        .map_or(src.what.as_str(), |(_, w)| w.as_str());
    if !what.is_empty() || !src.users.is_empty() {
        ui.horizontal_wrapped(|ui| {
            if !what.is_empty() {
                ui.label(RichText::new(what).size(12.5).color(t.muted));
            }
            if !src.users.is_empty() && plugin.is_none() {
                ui.label(RichText::new(format!("Used by {}", src.users.join(", "))).size(12.5).color(t.faint));
            }
        });
    }
    if !src.needs_key {
        return;
    }
    ui.add_space(6.0);
    ui.horizontal(|ui| {
        let buf = key_edits.entry(src.id.clone()).or_default();
        let plain = src.host.starts_with("http://");
        let hint = match (src.has_key, plain) {
            (true, false) => "Key saved",
            (true, true) => "Key saved (sent unencrypted)",
            (false, false) => "Paste your key",
            (false, true) => "Paste your key (sent unencrypted)",
        };
        let buttons = 90.0 + if src.has_key { 120.0 } else { 0.0 };
        let resp = ui.add(
            egui::TextEdit::singleline(buf)
                .password(true)
                .hint_text(RichText::new(hint).color(t.faint))
                .desired_width((ui.available_width() - buttons).max(120.0))
                .margin(egui::vec2(10.0, 7.0)),
        );
        let enter = resp.lost_focus() && ui.input(|i| i.key_pressed(egui::Key::Enter));
        let typed = !buf.trim().is_empty();
        if typed && (Btn::primary("Save").small().show(ui).clicked() || enter) {
            clicks.keys.push((src.id.clone(), buf.trim().to_string()));
        }
        if src.has_key && !typed {
            if src.can_test
                && Btn::secondary("Test")
                    .small()
                    .enabled(game_running)
                    .show(ui)
                    .on_disabled_hover_text("Tests run in the game: open Minecraft with Prism")
                    .clicked()
            {
                clicks.tests.push(Some(src.id.clone()));
            }
            if Btn::ghost("Remove").small().icon(Icon::Trash).show(ui).clicked() {
                clicks.keys.push((src.id.clone(), String::new()));
            }
        }
    });
}

/// Reset: the first click asks, the second puts the page's settings back to their defaults (keys stay).
fn reset_button(ui: &mut Ui, id: &str, asked: bool, clicks: &mut Clicks) {
    let b = if asked {
        Btn::new("Click again to reset", Look::DangerSolid).small().show(ui)
    } else {
        Btn::new("Reset", Look::Ghost).small().show(ui)
    };
    if b.on_hover_text("Puts every setting back to its default. Keys stay.").clicked() {
        if asked {
            clicks.reset = Some(id.to_string());
            clicks.confirm_reset = Some(None);
        } else {
            clicks.confirm_reset = Some(Some(id.to_string()));
        }
    }
}
