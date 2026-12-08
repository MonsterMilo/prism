//! A plugin's settings page in the app: the sections and controls from its schema, editing the
//! same values file the game reads.

use crate::files::{self, Kind, SectionSchema, SettingSchema};
use crate::keys;
use crate::theme::Theme;
use crate::widgets::{self, Btn, Icon};
use eframe::egui::{self, Color32, RichText};
use serde_json::{Map, Value};

/// What the player did, applied after drawing.
pub enum Action {
    Save {
        id: String,
        key: String,
        value: Value,
    },
    Press {
        id: String,
        key: String,
        label: String,
    },
}

/// Edits in progress (kept between frames).
#[derive(Default)]
pub struct EditState {
    /// (plugin id, key) -> text being typed
    texts: std::collections::HashMap<(String, String), String>,
    /// key binding waiting for a key press
    capturing: Option<(String, String)>,
    /// slider being dragged: value shown until it's let go
    dragging: Option<(String, String, f64)>,
    /// colour being picked: shown until the mouse is let go, then saved once
    picking: Option<(String, String, u32)>,
    /// text box typed in: when the last key was pressed (saved a moment after typing stops)
    typed_at: Option<((String, String), f64)>,
}

/// Draws every section, each in its own card; returns what to save or press. `source` draws a
/// source setting's row (its switch and key box, shared with Sources and keys) from its id, and
/// `source_on` says whether a source is turned on (settings that need it grey out while it's off).
#[allow(clippy::too_many_arguments)]
pub fn show(
    ui: &mut egui::Ui,
    edit: &mut EditState,
    id: &str,
    sections: &[SectionSchema],
    values: &Map<String, Value>,
    game_running: bool,
    source: &mut dyn FnMut(&mut egui::Ui, &str),
    source_on: &dyn Fn(&str) -> bool,
) -> Vec<Action> {
    let mut actions = Vec::new();
    let t = widgets::t(ui);
    let live = |st: &SettingSchema| active(st, sections, values, source_on);
    for sec in sections {
        widgets::card(ui, |ui| {
            let fold_id = egui::Id::new(("fold", id, &sec.label));
            let mut open = !sec.folded || ui.data(|d| d.get_temp::<bool>(fold_id).unwrap_or(false));
            if sec.folded {
                ui.horizontal(|ui| {
                    widgets::section_label(ui, &sec.label);
                    ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                        if Btn::secondary(if open { "Hide" } else { "Show" }).small().show(ui).clicked() {
                            open = !open;
                            ui.data_mut(|d| d.insert_temp(fold_id, open));
                        }
                    });
                });
            } else {
                widgets::section_label(ui, &sec.label);
            }
            if !sec.description.is_empty() {
                // shown folded too, like the menu: it says what the section is
                ui.label(RichText::new(&sec.description).size(12.5).color(t.muted));
                if open {
                    ui.add_space(6.0); // room between the description and a lit row
                }
            }
            if !open {
                return;
            }
            ui.spacing_mut().item_spacing.y = 2.0;
            if !sec.columns.is_empty() {
                grid(ui, id, sec, values, &live, &mut actions);
                return;
            }
            let compact = sec.layout == "compact" || sec.layout == "tiles";
            let mut rest: Vec<&SettingSchema> = sec.settings.iter().collect();
            if sec.layout == "tiles" {
                let (on_off, others): (Vec<_>, Vec<_>) = rest.into_iter().partition(|s| s.kind == Kind::Toggle);
                tiles(ui, id, &on_off, values, &live, &mut actions);
                rest = others;
            }
            for (i, st) in rest.into_iter().enumerate() {
                let current = values.get(&st.key).unwrap_or(&st.default);
                if st.kind == Kind::Source {
                    // a gap above each source, so the settings under it read as its own
                    if i > 0 {
                        ui.add_space(10.0);
                    }
                    // inset like the rows around it: label and switch line up with theirs
                    ui.horizontal(|ui| {
                        ui.add_space(8.0);
                        ui.vertical(|ui| {
                            ui.set_max_width(ui.available_width() - 8.0);
                            source(ui, &st.source);
                            // one the player added: a Remove button under it
                            if !st.removes.is_empty() && Btn::secondary("Remove").small().show(ui).clicked() {
                                let list = values.get(&st.removes).and_then(Value::as_array).cloned().unwrap_or_default();
                                let rest: Vec<Value> = list.into_iter().filter(|u| u.as_str() != Some(st.url.as_str())).collect();
                                actions.push(Action::Save {
                                    id: id.to_string(),
                                    key: st.removes.clone(),
                                    value: Value::Array(rest),
                                });
                            }
                        });
                    });
                    ui.add_space(4.0);
                } else {
                    // greyed out while a switch it needs is off, like in the game
                    ui.add_enabled_ui(live(st), |ui| match st.kind {
                        Kind::Picks => picks_row(ui, id, st, current, &mut actions),
                        Kind::Sources => sources_row(ui, edit, id, st, current, &mut actions),
                        Kind::Columns => columns_row(ui, id, st, current, &mut actions),
                        _ => row(ui, edit, id, st, current, game_running, compact, &mut actions),
                    });
                }
            }
        });
    }
    actions
}

/// False while a toggle or source the setting needs (or one of theirs) is off. A toggle that
/// isn't among `sections` (a search left it out) counts as on.
fn active(st: &SettingSchema, sections: &[SectionSchema], values: &Map<String, Value>, source_on: &dyn Fn(&str) -> bool) -> bool {
    let mut cur = st;
    for _ in 0..8 {
        if !cur.needs_source.is_empty() && !source_on(&cur.needs_source) {
            return false;
        }
        if cur.needs.is_empty() {
            return true;
        }
        let Some(parent) = sections.iter().flat_map(|s| &s.settings).find(|s| s.key == cur.needs) else {
            return true;
        };
        let on = values.get(&parent.key).and_then(Value::as_bool).or(parent.default.as_bool()).unwrap_or(false);
        if !on {
            return false;
        }
        cur = parent;
    }
    true
}

/// True when every word of `query` is in one of `texts` (any case).
pub fn matches(query: &str, texts: &[&str]) -> bool {
    let hay = texts.join(" ").to_lowercase();
    query
        .to_lowercase()
        .split_whitespace()
        .all(|word| hay.contains(word))
}

/// The settings of one page that match `query`, each section titled "Page · Section". A section
/// whose name matches shows whole, and so does a table (alert routes) with any match.
pub fn search(query: &str, page: &str, sections: &[SectionSchema]) -> Vec<SectionSchema> {
    let mut out = Vec::new();
    for sec in sections {
        let mut hit: Vec<SettingSchema> = sec
            .settings
            .iter()
            .filter(|st| matches(query, &[page, &sec.label, &st.label, &st.description]))
            .cloned()
            .collect();
        if !sec.columns.is_empty() && (!hit.is_empty() || matches(query, &[page, &sec.label])) {
            hit = sec.settings.clone();
        }
        if !hit.is_empty() {
            out.push(SectionSchema {
                label: format!("{page}  ·  {}", sec.label),
                description: String::new(),
                folded: false,
                columns: sec.columns.clone(),
                layout: sec.layout.clone(),
                settings: hit,
            });
        }
    }
    out
}

/// Width of one column in a table of toggles.
const GRID_COL: f32 = 74.0;

/// Tiles are at least this wide: as many fit on a line as can.
const TILE_MIN: f32 = 170.0;

/// Toggles as tiles a few to a line: the name and a switch. The whole tile flips it, and hovering
/// shows what it does.
fn tiles(
    ui: &mut egui::Ui,
    id: &str,
    tiles: &[&SettingSchema],
    values: &Map<String, Value>,
    live: &dyn Fn(&SettingSchema) -> bool,
    actions: &mut Vec<Action>,
) {
    if tiles.is_empty() {
        return;
    }
    let gap = 6.0;
    let full = ui.available_width();
    let cols = (((full + gap) / (TILE_MIN + gap)).floor() as usize).max(2);
    let tw = (full - gap * (cols - 1) as f32) / cols as f32;
    ui.add_space(4.0);
    for chunk in tiles.chunks(cols) {
        ui.horizontal(|ui| {
            ui.spacing_mut().item_spacing.x = gap;
            for st in chunk {
                ui.add_enabled_ui(live(st), |ui| tile(ui, id, st, tw, values, actions));
            }
        });
        ui.add_space(gap - ui.spacing().item_spacing.y);
    }
    ui.add_space(4.0);
}

fn tile(ui: &mut egui::Ui, id: &str, st: &SettingSchema, tw: f32, values: &Map<String, Value>, actions: &mut Vec<Action>) {
    let t = widgets::t(ui);
    let current = values.get(&st.key).unwrap_or(&st.default);
    let mut on = current.as_bool().or(st.default.as_bool()).unwrap_or(false);
    let (rect, resp) = ui.allocate_exact_size(egui::vec2(tw, 38.0), egui::Sense::click());
    let fill = if resp.hovered() { t.ctrl_hover } else { t.ctrl };
    ui.painter().rect(rect, 10.0, fill, egui::Stroke::new(1.0_f32, t.ctrl_border));
    let text = egui::WidgetText::from(RichText::new(&st.label).size(13.5)).into_galley(
        ui,
        Some(egui::TextWrapMode::Truncate),
        rect.width() - 66.0,
        egui::TextStyle::Body,
    );
    let at = egui::pos2(rect.left() + 12.0, rect.center().y - text.size().y / 2.0);
    ui.painter().galley(at, text, if on { t.text } else { t.muted });
    let sw = egui::Rect::from_min_size(
        egui::pos2(rect.right() - 50.0, rect.center().y - 11.5),
        egui::vec2(40.0, 23.0),
    );
    let flipped = ui
        .push_id(&st.key, |ui| ui.put(sw, |ui: &mut egui::Ui| widgets::switch(ui, &mut on)))
        .inner
        .changed();
    let resp = if st.description.is_empty() {
        resp
    } else {
        resp.on_hover_text(&st.description)
    };
    if resp.clicked() {
        on = !on;
    }
    if resp.clicked() || flipped {
        actions.push(Action::Save {
            id: id.to_string(),
            key: st.key.clone(),
            value: Value::Bool(on),
        });
    }
}

/// A table of toggles (alert routes): column names on top, then a row per name with a switch per
/// column. The toggles come row by row, labelled "Row: Column".
fn grid(
    ui: &mut egui::Ui,
    id: &str,
    sec: &SectionSchema,
    values: &Map<String, Value>,
    live: &dyn Fn(&SettingSchema) -> bool,
    actions: &mut Vec<Action>,
) {
    let t = widgets::t(ui);
    let n = sec.columns.len();
    ui.horizontal(|ui| {
        ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
            ui.add_space(8.0);
            ui.spacing_mut().item_spacing.x = 0.0;
            for c in sec.columns.iter().rev() {
                ui.allocate_ui_with_layout(
                    egui::vec2(GRID_COL, 16.0),
                    egui::Layout::centered_and_justified(egui::Direction::TopDown),
                    |ui| ui.label(RichText::new(c).size(12.0).color(t.muted)),
                );
            }
        });
    });
    for row in sec.settings.chunks(n) {
        let label = row[0]
            .label
            .rsplit_once(": ")
            .map_or(row[0].label.as_str(), |(l, _)| l);
        let (_, picked) = widgets::row(ui, label, "", GRID_COL * n as f32, |ui| {
            ui.spacing_mut().item_spacing.x = 0.0;
            let mut picked = None;
            for st in row.iter().rev() {
                ui.allocate_ui_with_layout(
                    egui::vec2(GRID_COL, 23.0),
                    egui::Layout::centered_and_justified(egui::Direction::TopDown),
                    |ui| {
                        if st.kind != Kind::Toggle {
                            return;
                        }
                        let current = values.get(&st.key).unwrap_or(&st.default);
                        let mut on = current.as_bool().or(st.default.as_bool()).unwrap_or(false);
                        ui.push_id(&st.key, |ui| {
                            if ui.add_enabled_ui(live(st), |ui| widgets::switch(ui, &mut on)).inner.changed() {
                                picked = Some(Action::Save {
                                    id: id.to_string(),
                                    key: st.key.clone(),
                                    value: Value::Bool(on),
                                });
                            }
                        });
                    },
                );
            }
            picked
        });
        if let Some(a) = picked {
            actions.push(a);
        }
    }
}

/// Choices with a few short labels show side by side; longer lists open a dropdown.
fn side_by_side(st: &SettingSchema) -> bool {
    let labels = choice_labels(st);
    labels.len() <= 3 && labels.iter().map(|l| l.chars().count()).sum::<usize>() <= 22
}

fn choice_labels(st: &SettingSchema) -> Vec<String> {
    st.options
        .iter()
        .enumerate()
        .map(|(i, o)| st.labels.get(i).unwrap_or(o).clone())
        .collect()
}

/// About how wide the control is, so the label beside it knows where to stop.
fn control_width(st: &SettingSchema) -> f32 {
    match st.kind {
        Kind::Toggle => 40.0,
        Kind::Slider => 222.0,
        Kind::Choice if side_by_side(st) => {
            choice_labels(st)
                .iter()
                .map(|l| l.chars().count() as f32 * 8.0 + 24.0)
                .sum::<f32>()
                + 4.0
        }
        Kind::Choice => 170.0,
        Kind::Text => 190.0,
        Kind::Key => 200.0,
        Kind::Color => 50.0,
        Kind::Button => st.label.chars().count() as f32 * 8.0 + 30.0,
        Kind::Picks | Kind::Columns | Kind::Source | Kind::Sources => 0.0,
    }
}

/// Picks: the label and description, then a chip per option under them. Clicking adds at the end
/// or takes out.
fn picks_row(ui: &mut egui::Ui, id: &str, st: &SettingSchema, current: &Value, actions: &mut Vec<Action>) {
    let save = |value: Value| Action::Save {
        id: id.to_string(),
        key: st.key.clone(),
        value,
    };
    let (left, _) = widgets::row(ui, &st.label, &st.description, 0.0, |_| ());
    left.context_menu(|ui| {
        if ui.button("Reset to default").clicked() {
            actions.push(save(st.default.clone()));
            ui.close_menu();
        }
    });
    let list = current.as_array().or(st.default.as_array()).cloned().unwrap_or_default();
    let names: Vec<&str> = list.iter().filter_map(Value::as_str).collect();
    let picked: Vec<usize> = names.iter().filter_map(|n| st.options.iter().position(|o| o == n)).collect();
    let labels = choice_labels(st);
    let mut clicked = None;
    ui.horizontal(|ui| {
        ui.add_space(8.0);
        ui.vertical(|ui| {
            clicked = widgets::picks(ui, egui::Id::new(("picks", id, &st.key)), &labels, &picked, st.max.max(1.0) as usize);
        });
    });
    ui.add_space(8.0);
    if let Some(n) = clicked {
        let mut next: Vec<usize> = picked.clone();
        match next.iter().position(|&p| p == n) {
            Some(i) => {
                next.remove(i);
            }
            None => next.push(n),
        }
        let value = Value::Array(next.into_iter().map(|i| Value::String(st.options[i].clone())).collect());
        actions.push(save(value));
    }
}

/// The player's own sources: a box to paste a URL into and an Add button. The URL then shows as a
/// source row under this one (the game adds it), with its key box.
fn sources_row(ui: &mut egui::Ui, edit: &mut EditState, id: &str, st: &SettingSchema, current: &Value, actions: &mut Vec<Action>) {
    let t = widgets::t(ui);
    widgets::row(ui, &st.label, &st.description, 0.0, |_| ());
    let me = (id.to_string(), st.key.clone());
    let list = current.as_array().cloned().unwrap_or_default();
    let mut add = false;
    let mut problem = None;
    ui.horizontal(|ui| {
        ui.add_space(8.0);
        let buf = edit.texts.entry(me.clone()).or_default();
        let resp = ui.add(
            egui::TextEdit::singleline(buf)
                .hint_text("Paste a URL")
                .desired_width((ui.available_width() - 80.0).max(120.0))
                .margin(egui::vec2(10.0, 7.0)),
        );
        let entered = resp.lost_focus() && ui.input(|i| i.key_pressed(egui::Key::Enter));
        if Btn::secondary("Add").show(ui).clicked() || entered {
            add = true;
        }
        let url = buf.trim().to_string();
        if add && !url.is_empty() {
            problem = url_problem(&url, &st.options, &list, st.max as usize);
        }
    });
    let key = egui::Id::new(("sources-problem", id, &st.key));
    if add {
        let url = edit.texts.get(&me).map(|s| s.trim().to_string()).unwrap_or_default();
        if !url.is_empty() {
            match problem {
                Some(p) => ui.data_mut(|d| d.insert_temp(key, p)),
                None => {
                    let mut next = list.clone();
                    next.push(Value::String(url));
                    actions.push(Action::Save {
                        id: id.to_string(),
                        key: st.key.clone(),
                        value: Value::Array(next),
                    });
                    edit.texts.remove(&me);
                    ui.data_mut(|d| d.remove::<String>(key));
                }
            }
        }
    }
    if let Some(p) = ui.data(|d| d.get_temp::<String>(key)) {
        ui.horizontal(|ui| {
            ui.add_space(8.0);
            ui.label(RichText::new(p).size(12.5).color(t.bad));
        });
    }
    ui.add_space(8.0);
}

/// Why a pasted URL can't be added (the game checks it again), or None.
fn url_problem(url: &str, placeholders: &[String], list: &[Value], max: usize) -> Option<String> {
    let lower = url.to_lowercase();
    if !lower.starts_with("https://") && !lower.starts_with("http://") {
        return Some("A URL starts with https://".into());
    }
    if url.chars().any(char::is_whitespace) {
        return Some("That isn't a URL".into());
    }
    if !placeholders.is_empty() && !placeholders.iter().any(|p| url.contains(p.as_str())) {
        return Some(format!("The URL needs {} in it", placeholders.join(" or ")));
    }
    if list.iter().any(|u| u.as_str() == Some(url)) {
        return Some("Already added".into());
    }
    if max > 0 && list.len() >= max {
        return Some(format!("At most {max} of your own sources"));
    }
    None
}

/// The example players' names in a columns editor (each column shows its cell for them).
const SAMPLE_NAMES: [&str; 3] = ["§b[MVP§c+§b] Steve", "§a[VIP] Alex", "§7Sam"];

/// A column being dragged: its place in the list and where on it the mouse took hold.
#[derive(Clone, Copy)]
struct ColDrag {
    from: usize,
    grab: f32,
}

/// Columns: an example tab list with the picked columns. Drag one to move it, its x takes it out,
/// "+ Add" lists the rest under their groups (one with a warning asks first).
fn columns_row(ui: &mut egui::Ui, id: &str, st: &SettingSchema, current: &Value, actions: &mut Vec<Action>) {
    let t = widgets::t(ui);
    let save = |names: Vec<String>| Action::Save {
        id: id.to_string(),
        key: st.key.clone(),
        value: Value::Array(names.into_iter().map(Value::String).collect()),
    };
    let wid = egui::Id::new(("columns", id, &st.key));
    let list = current.as_array().or(st.default.as_array()).cloned().unwrap_or_default();
    let picked: Vec<String> = list
        .iter()
        .filter_map(Value::as_str)
        .filter(|n| st.options.iter().any(|o| o == n))
        .map(String::from)
        .collect();
    let max = st.max.max(1.0) as usize;
    let column = |name: &str| -> files::ColumnSchema {
        st.options
            .iter()
            .position(|o| o == name)
            .and_then(|i| st.columns.get(i).cloned())
            .unwrap_or_default()
    };
    let mut add: Option<String> = None;
    let confirm_id = wid.with("confirm");
    let (left, _) = widgets::row(ui, &st.label, &st.description, 90.0, |ui| {
        if picked.len() >= max {
            ui.label(RichText::new(format!("{} of {max}", picked.len())).size(12.5).color(t.muted));
            return;
        }
        let resp = Btn::secondary("+ Add").small().show(ui);
        let popup = wid.with("add");
        if resp.clicked() {
            ui.memory_mut(|m| m.toggle_popup(popup));
        }
        let room = (ui.ctx().screen_rect().bottom() - resp.rect.bottom() - 24.0).max(140.0);
        egui::popup::popup_below_widget(ui, popup, &resp, egui::PopupCloseBehavior::CloseOnClick, |ui| {
            ui.set_min_width(200.0);
            egui::ScrollArea::vertical().max_height(room).show(ui, |ui| {
            let mut group = None;
            for name in &st.options {
                if picked.contains(name) {
                    continue;
                }
                let c = column(name);
                if group.as_ref() != Some(&c.group) {
                    if !c.group.is_empty() {
                        ui.add_space(4.0);
                        ui.label(widgets::semi(c.group.to_uppercase(), 11.0).color(t.section));
                    }
                    group = Some(c.group.clone());
                }
                let (r, row) = ui.allocate_exact_size(egui::vec2(ui.available_width(), 26.0), egui::Sense::click());
                if row.hovered() {
                    ui.painter().rect_filled(r, 6.0, t.ctrl_hover);
                }
                let p = ui.painter();
                p.text(egui::pos2(r.left() + 10.0, r.center().y), egui::Align2::LEFT_CENTER, "+", widgets::font(13.0), t.muted);
                p.text(egui::pos2(r.left() + 26.0, r.center().y), egui::Align2::LEFT_CENTER, name, widgets::font(13.5), t.text);
                if !c.warning.is_empty() {
                    p.text(egui::pos2(r.right() - 10.0, r.center().y), egui::Align2::RIGHT_CENTER, "!", widgets::semi_font(13.0), t.bad);
                }
                if row.on_hover_cursor(egui::CursorIcon::PointingHand).clicked() {
                    if c.warning.is_empty() {
                        add = Some(name.clone());
                    } else {
                        ui.data_mut(|d| d.insert_temp(confirm_id, name.clone()));
                    }
                }
            }
            });
        });
    });
    left.context_menu(|ui| {
        if ui.button("Reset to default").clicked() {
            actions.push(Action::Save {
                id: id.to_string(),
                key: st.key.clone(),
                value: st.default.clone(),
            });
            ui.close_menu();
        }
    });
    // a column with a warning: asked in a small window first
    if let Some(name) = ui.data(|d| d.get_temp::<String>(confirm_id)) {
        let mut keep = true;
        egui::Window::new("Add column?")
            .collapsible(false)
            .resizable(false)
            .anchor(egui::Align2::CENTER_CENTER, egui::vec2(0.0, 0.0))
            .show(ui.ctx(), |ui| {
                ui.set_max_width(300.0);
                ui.label(RichText::new(column(&name).warning).size(13.5).color(t.text));
                ui.add_space(8.0);
                ui.horizontal(|ui| {
                    if Btn::primary("Add").small().show(ui).clicked() {
                        add = Some(name.clone());
                        keep = false;
                    }
                    if Btn::secondary("Cancel").small().show(ui).clicked() {
                        keep = false;
                    }
                });
            });
        if !keep {
            ui.data_mut(|d| d.remove::<String>(confirm_id));
        }
    }
    if let Some(name) = add {
        let mut next = picked.clone();
        next.push(name);
        actions.push(save(next));
    }

    // the example tab list
    ui.add_space(2.0);
    let row_h = 20.0;
    let width = ui.available_width() - 16.0;
    let (outer, _) = ui.allocate_exact_size(egui::vec2(ui.available_width(), row_h * 4.0 + 12.0), egui::Sense::hover());
    let rect = egui::Rect::from_min_size(egui::pos2(outer.left() + 8.0, outer.top()), egui::vec2(width, outer.height()));
    ui.painter().rect_filled(rect, 8.0, Color32::from_rgba_unmultiplied(16, 16, 22, 235));
    let fnt = widgets::font(13.0);
    let head_y = rect.top() + 6.0;
    let row_y = |r: usize| head_y + row_h * (r as f32 + 1.0);
    let mut name_w: f32 = 0.0;
    for (r, n) in SAMPLE_NAMES.iter().enumerate() {
        let g = ui.painter().layout_job(mc_text(n, fnt.clone()));
        name_w = name_w.max(g.size().x);
        ui.painter().galley(egui::pos2(rect.left() + 10.0, row_y(r) + (row_h - g.size().y) / 2.0), g, Color32::WHITE);
    }
    let name_left = rect.left() + name_w + 24.0;
    let avail = rect.right() - 6.0 - name_left;
    if picked.is_empty() {
        ui.painter().text(egui::pos2(name_left, row_y(0) + row_h / 2.0), egui::Align2::LEFT_CENTER, "No columns", fnt, t.muted);
        ui.add_space(8.0);
        return;
    }
    let cols: Vec<files::ColumnSchema> = picked.iter().map(|n| column(n)).collect();
    let mut cw: Vec<f32> = cols
        .iter()
        .map(|c| {
            let mut w = ui.painter().layout_no_wrap(c.heading.clone(), fnt.clone(), Color32::WHITE).size().x;
            for s in &c.samples {
                w = w.max(ui.painter().layout_job(mc_text(s, fnt.clone())).size().x);
            }
            w + 18.0
        })
        .collect();
    let total: f32 = cw.iter().sum();
    if total > avail {
        for w in &mut cw {
            *w *= avail / total;
        }
    }
    let left = name_left;
    let drag_id = wid.with("drag");
    let drag: Option<ColDrag> = ui.data(|d| d.get_temp(drag_id));
    let pointer_x = ui.ctx().pointer_latest_pos().map_or(0.0, |p| p.x);
    let n = picked.len();
    let mut xs = vec![0.0f32; n];
    let mut target = None;
    match drag {
        Some(d) if d.from < n => {
            let dx = (pointer_x - d.grab).clamp(left, rect.right() - 6.0 - cw[d.from]);
            let centre = dx + cw[d.from] / 2.0;
            let mut px = left;
            let mut tgt = 0;
            for i in (0..n).filter(|&i| i != d.from) {
                if px + cw[i] / 2.0 < centre {
                    tgt += 1;
                }
                px += cw[i];
            }
            let mut ox = left;
            for (slot, i) in (0..n).filter(|&i| i != d.from).enumerate() {
                if slot == tgt {
                    ox += cw[d.from];
                }
                xs[i] = ox;
                ox += cw[i];
            }
            xs[d.from] = dx;
            target = Some(tgt);
        }
        _ => {
            let mut ox = left;
            for i in 0..n {
                xs[i] = ox;
                ox += cw[i];
            }
        }
    }
    let dragging = drag.map(|d| d.from);
    let mut remove = None;
    let mut order = (0..n).collect::<Vec<_>>();
    if let Some(d) = dragging {
        order.retain(|&i| i != d);
        order.push(d); // the dragged one on top
    }
    for i in order {
        let col_rect = egui::Rect::from_min_size(egui::pos2(xs[i], rect.top() + 2.0), egui::vec2(cw[i], rect.height() - 4.0));
        let resp = ui.interact(col_rect, wid.with(("col", &picked[i])), egui::Sense::click_and_drag());
        let resp = resp.on_hover_cursor(if dragging.is_some() { egui::CursorIcon::Grabbing } else { egui::CursorIcon::Grab });
        if resp.drag_started() {
            ui.data_mut(|d| d.insert_temp(drag_id, ColDrag { from: i, grab: pointer_x - xs[i] }));
        }
        let p = ui.painter();
        if dragging == Some(i) {
            p.add(t.soft_shadow(0.5).as_shape(col_rect, 6.0));
            p.rect_filled(col_rect, 6.0, Color32::from_rgb(38, 36, 48));
        } else if resp.hovered() && dragging.is_none() {
            p.rect_filled(col_rect, 6.0, Color32::from_white_alpha(14));
        }
        let right = col_rect.right() - 8.0;
        let hg = p.layout_no_wrap(cols[i].heading.clone(), fnt.clone(), Color32::from_gray(150));
        p.galley(egui::pos2(right - hg.size().x, head_y + (row_h - hg.size().y) / 2.0), hg, Color32::from_gray(150));
        for r in 0..SAMPLE_NAMES.len() {
            let cell = cols[i].samples.get(r).cloned().unwrap_or_default();
            let g = p.layout_job(mc_text(&cell, fnt.clone()));
            p.galley(egui::pos2(right - g.size().x, row_y(r) + (row_h - g.size().y) / 2.0), g, Color32::WHITE);
        }
        if dragging.is_none() && (resp.hovered() || ui.rect_contains_pointer(col_rect)) {
            let x_rect = egui::Rect::from_center_size(egui::pos2(col_rect.right() - 3.0, col_rect.top() + 3.0), egui::vec2(16.0, 16.0));
            let xr = ui.interact(x_rect, wid.with(("x", &picked[i])), egui::Sense::click()).on_hover_cursor(egui::CursorIcon::PointingHand);
            let p = ui.painter();
            p.circle_filled(x_rect.center(), 8.0, if xr.hovered() { t.bad } else { t.bad.gamma_multiply(0.85) });
            p.text(x_rect.center(), egui::Align2::CENTER_CENTER, "×", widgets::semi_font(13.0), Color32::WHITE);
            if xr.clicked() {
                remove = Some(i);
            }
        }
    }
    if dragging.is_some() && !ui.input(|i| i.pointer.any_down()) {
        ui.data_mut(|d| d.remove::<ColDrag>(drag_id));
        ui.ctx().request_repaint(); // drawn once more without the lifted column
        if let (Some(from), Some(to)) = (dragging, target) {
            let mut next = picked.clone();
            let moved = next.remove(from);
            next.insert(to.min(next.len()), moved);
            if next != picked {
                actions.push(save(next));
            }
        }
    }
    if let Some(i) = remove {
        let mut next = picked.clone();
        next.remove(i);
        actions.push(save(next));
    }
    ui.add_space(8.0);
}

/// Minecraft-coloured text ("§a3.00") as one line, in Minecraft's colours.
fn mc_text(text: &str, font: egui::FontId) -> egui::text::LayoutJob {
    const COLOURS: [u32; 16] = [
        0x000000, 0x0000AA, 0x00AA00, 0x00AAAA, 0xAA0000, 0xAA00AA, 0xFFAA00, 0xAAAAAA, 0x555555, 0x5555FF, 0x55FF55, 0x55FFFF,
        0xFF5555, 0xFF55FF, 0xFFFF55, 0xFFFFFF,
    ];
    let mut job = egui::text::LayoutJob::default();
    let mut colour = Color32::WHITE;
    let mut chars = text.chars().peekable();
    let mut run = String::new();
    let flush = |job: &mut egui::text::LayoutJob, run: &mut String, colour: Color32| {
        if !run.is_empty() {
            job.append(run, 0.0, egui::TextFormat::simple(font.clone(), colour));
            run.clear();
        }
    };
    while let Some(c) = chars.next() {
        if c == '§' {
            if let Some(code) = chars.next() {
                flush(&mut job, &mut run, colour);
                if let Some(i) = "0123456789abcdef".find(code.to_ascii_lowercase()) {
                    let [_, r, g, b] = COLOURS[i].to_be_bytes();
                    colour = Color32::from_rgb(r, g, b);
                } else if code == 'r' {
                    colour = Color32::WHITE;
                }
            }
            continue;
        }
        run.push(c);
    }
    flush(&mut job, &mut run, colour);
    job
}

#[allow(clippy::too_many_arguments)]
fn row(
    ui: &mut egui::Ui,
    edit: &mut EditState,
    id: &str,
    st: &SettingSchema,
    current: &Value,
    game_running: bool,
    compact: bool,
    actions: &mut Vec<Action>,
) {
    let save = |value: Value| Action::Save {
        id: id.to_string(),
        key: st.key.clone(),
        value,
    };
    let label = if st.kind == Kind::Button {
        ""
    } else {
        st.label.as_str()
    };
    let description = if compact { "" } else { st.description.as_str() };
    let (mut left, picked) = widgets::row(ui, label, description, control_width(st), |ui| {
        control(ui, edit, id, st, current, game_running)
    });
    if compact && !st.description.is_empty() {
        left = left.on_hover_text(&st.description);
    }
    if let Some(a) = picked {
        actions.push(a);
    }
    if st.kind != Kind::Button {
        left.context_menu(|ui| {
            if ui.button("Reset to default").clicked() {
                actions.push(save(st.default.clone()));
                ui.close_menu();
            }
        });
    }
}

fn control(
    ui: &mut egui::Ui,
    edit: &mut EditState,
    id: &str,
    st: &SettingSchema,
    current: &Value,
    game_running: bool,
) -> Option<Action> {
    let t = widgets::t(ui);
    let me = (id.to_string(), st.key.clone());
    let save = |value: Value| {
        Some(Action::Save {
            id: id.to_string(),
            key: st.key.clone(),
            value,
        })
    };
    let wid = egui::Id::new(("setting", id, &st.key));
    match st.kind {
        Kind::Toggle => {
            let mut on = current.as_bool().or(st.default.as_bool()).unwrap_or(false);
            if widgets::switch(ui, &mut on).changed() {
                return save(Value::Bool(on));
            }
        }
        Kind::Slider => {
            let saved = current.as_f64().or(st.default.as_f64()).unwrap_or(st.min);
            let mut v = match &edit.dragging {
                Some((a, b, v)) if (a, b) == (&me.0, &me.1) => *v,
                _ => saved,
            };
            let (step, places) = if st.decimal {
                (
                    st.step,
                    format!("{}", st.step).split('.').nth(1).map_or(0, str::len),
                )
            } else {
                (st.step.max(1.0).round(), 0)
            };
            let resp = widgets::slider(ui, &mut v, st.min, st.max, step, places);
            if resp.dragged() {
                edit.dragging = Some((me.0.clone(), me.1.clone(), v));
            }
            let done = resp.drag_stopped() || (resp.changed() && !resp.dragged());
            if done {
                edit.dragging = None;
                let value = if st.decimal {
                    serde_json::Number::from_f64(v).map(Value::Number)?
                } else {
                    Value::from(v.round() as i64)
                };
                return save(value);
            }
        }
        Kind::Choice => {
            let cur = current.as_str().or(st.default.as_str()).unwrap_or("");
            let picked = st.options.iter().position(|o| o == cur);
            let labels = choice_labels(st);
            let chosen = if side_by_side(st) {
                widgets::segmented(ui, wid, &labels, picked.unwrap_or(usize::MAX))
            } else {
                // the menu's Theme: each option shows its colour
                let themes = id == files::CORE_SETTINGS && st.key == "menu.theme";
                let opts: Vec<(String, Option<Color32>)> = labels
                    .into_iter()
                    .zip(&st.options)
                    .map(|(l, o)| (l, themes.then(|| Theme::named(o).accent)))
                    .collect();
                widgets::dropdown(ui, wid, &opts, picked)
            };
            if let Some(i) = chosen {
                return save(Value::String(st.options[i].clone()));
            }
        }
        Kind::Text => {
            let cur = current
                .as_str()
                .or(st.default.as_str())
                .unwrap_or("")
                .to_string();
            let buf = edit.texts.entry(me.clone()).or_insert_with(|| cur.clone());
            let resp = ui.add(
                egui::TextEdit::singleline(buf)
                    .desired_width(180.0)
                    .margin(egui::vec2(10.0, 7.0)),
            );
            let now = ui.input(|i| i.time);
            if resp.changed() {
                edit.typed_at = Some((me.clone(), now));
            }
            if resp.lost_focus() {
                let typed = edit.texts.remove(&me).unwrap_or_default();
                if edit.typed_at.as_ref().is_some_and(|(k, _)| k == &me) {
                    edit.typed_at = None;
                }
                if typed != cur {
                    return save(Value::String(typed));
                }
            } else if resp.has_focus() {
                // saves while still typing too, once the keys stop for a moment
                if let Some((k, at)) = &edit.typed_at {
                    if k == &me {
                        if now - at >= 0.8 {
                            edit.typed_at = None;
                            let typed = edit.texts.get(&me).cloned().unwrap_or_default();
                            if typed != cur {
                                return save(Value::String(typed));
                            }
                        } else {
                            ui.ctx().request_repaint_after(std::time::Duration::from_millis(200));
                        }
                    }
                }
            } else if !resp.has_focus() {
                edit.texts.remove(&me); // not editing: follow the saved value
            }
        }
        Kind::Key => {
            let code = current.as_u64().or(st.default.as_u64()).unwrap_or(0) as u32;
            if edit.capturing.as_ref() == Some(&me) {
                let mut got = None;
                ui.input(|i| {
                    for e in &i.events {
                        if let egui::Event::Key {
                            key, pressed: true, ..
                        } = e
                        {
                            got = if *key == egui::Key::Escape {
                                Some(None)
                            } else {
                                keys::from_egui(*key).map(Some)
                            };
                        }
                    }
                });
                if got.is_none() && ui.input(|i| i.focused) {
                    got = keys::modifier_down().map(Some);
                }
                let b = Btn::primary("Press a key…")
                    .show(ui)
                    .on_hover_text("Esc cancels");
                if b.clicked_elsewhere() && got.is_none() {
                    edit.capturing = None;
                }
                if let Some(result) = got {
                    edit.capturing = None;
                    if let Some(c) = result {
                        return save(Value::from(c));
                    }
                }
                ui.ctx().request_repaint();
            } else {
                if code != 0
                    && Btn::ghost("")
                        .icon(Icon::Close)
                        .small()
                        .show(ui)
                        .on_hover_text("No key")
                        .clicked()
                {
                    return save(Value::from(0));
                }
                let name = keys::name(code);
                if Btn::secondary(&name)
                    .show(ui)
                    .on_hover_text("Click, then press a key")
                    .clicked()
                {
                    edit.capturing = Some(me);
                }
            }
        }
        Kind::Color => {
            let saved = files::parse_color(current)
                .or(files::parse_color(&st.default))
                .unwrap_or(0xFFFF_FFFF);
            let argb = match &edit.picking {
                Some((a, b, v)) if (a, b) == (&me.0, &me.1) => *v,
                _ => saved,
            };
            let [a, r, g, b] = argb.to_be_bytes();
            let mut c = Color32::from_rgba_unmultiplied(r, g, b, a);
            let popup = wid.with("picker");
            let resp = swatch(ui, c, &t).on_hover_text("Pick a colour");
            if resp.clicked() {
                ui.memory_mut(|m| m.toggle_popup(popup));
            }
            let mut changed = false;
            egui::popup::popup_below_widget(
                ui,
                popup,
                &resp,
                egui::PopupCloseBehavior::CloseOnClickOutside,
                |ui| {
                    changed = egui::color_picker::color_picker_color32(
                        ui,
                        &mut c,
                        egui::color_picker::Alpha::OnlyBlend,
                    );
                },
            );
            if changed {
                let [r, g, b, a] = c.to_srgba_unmultiplied();
                edit.picking = Some((me.0.clone(), me.1.clone(), u32::from_be_bytes([a, r, g, b])));
            } else if !ui.input(|i| i.pointer.any_down()) {
                if let Some((_, _, v)) = edit
                    .picking
                    .take_if(|(a, b, _)| (&*a, &*b) == (&me.0, &me.1))
                {
                    if v != saved {
                        return save(Value::String(files::color_string(v)));
                    }
                }
            }
        }
        Kind::Button => {
            let resp = Btn::secondary(&st.label)
                .enabled(game_running)
                .show(ui)
                .on_disabled_hover_text("Works while the game is running with Prism");
            if resp.clicked() {
                return Some(Action::Press {
                    id: id.to_string(),
                    key: st.key.clone(),
                    label: st.label.clone(),
                });
            }
        }
        Kind::Picks | Kind::Columns | Kind::Source | Kind::Sources => {} // drawn by picks_row / columns_row / sources_row / the page
    }
    None
}

/// The colour as a rounded chip (a checkerboard shows through see-through colours).
fn swatch(ui: &mut egui::Ui, c: Color32, t: &Theme) -> egui::Response {
    let (rect, resp) = ui.allocate_exact_size(egui::vec2(46.0, 30.0), egui::Sense::click());
    let p = ui.painter();
    let inner = rect.shrink(3.0);
    widgets::crisp_rect(p, rect, 9.0, t.ctrl, if resp.hovered() { t.accent } else { t.ctrl_border });
    if c.a() < 255 {
        let n = 6.0;
        let cells = p.with_clip_rect(inner);
        let mut y = inner.top();
        let mut row = 0;
        while y < inner.bottom() {
            let mut x = inner.left() + if row % 2 == 0 { 0.0 } else { n };
            while x < inner.right() {
                cells.rect_filled(
                    egui::Rect::from_min_size(egui::pos2(x, y), egui::vec2(n, n)),
                    0.0,
                    Color32::from_gray(200),
                );
                x += n * 2.0;
            }
            y += n;
            row += 1;
        }
    }
    let edge = if t.light { Color32::from_black_alpha(22) } else { Color32::from_white_alpha(28) };
    widgets::crisp_rect(p, inner, 6.5, c, edge);
    resp.on_hover_cursor(egui::CursorIcon::PointingHand)
}

#[cfg(test)]
mod search_tests {
    use super::*;

    fn st(key: &str, label: &str, description: &str) -> SettingSchema {
        SettingSchema {
            key: key.into(),
            kind: Kind::Toggle,
            label: label.into(),
            description: description.into(),
            default: Value::Bool(true),
            min: 0.0,
            max: 0.0,
            step: 0.0,
            decimal: false,
            options: Vec::new(),
            labels: Vec::new(),
            columns: Vec::new(),
            source: String::new(),
            needs: String::new(),
            needs_source: String::new(),
            removes: String::new(),
            url: String::new(),
        }
    }

    fn sections() -> Vec<SectionSchema> {
        vec![
            SectionSchema {
                label: "Chat".into(),
                description: "Lines in chat".into(),
                folded: false,
                columns: Vec::new(),
                layout: "list".into(),
                settings: vec![
                    st("chat.pluginMessages", "Plugin messages", "Shows \"Loaded\" and similar lines"),
                    st("chat.greeting", "Greeting", ""),
                ],
            },
            SectionSchema {
                label: "Alerts".into(),
                description: String::new(),
                folded: false,
                columns: vec!["Card".into(), "Chat".into()],
                layout: "list".into(),
                settings: vec![
                    st("alerts.scaffold.card", "Scaffold: Card", ""),
                    st("alerts.scaffold.chat", "Scaffold: Chat", ""),
                ],
            },
        ]
    }

    #[test]
    fn every_word_must_match() {
        assert!(matches("plug MESS", &["Plugin messages"]));
        assert!(matches("prism plugin", &["Prism", "Plugin messages"]));
        assert!(!matches("plugin colour", &["Plugin messages"]));
        assert!(matches("  ", &["anything"]));
    }

    #[test]
    fn only_matching_settings_and_whole_tables() {
        let r = search("greet", "Prism", &sections());
        assert_eq!(r.len(), 1);
        assert_eq!(r[0].label, "Prism  ·  Chat");
        assert_eq!(r[0].settings.len(), 1);
        assert_eq!(r[0].settings[0].key, "chat.greeting");

        let r = search("scaffold card", "Checks", &sections());
        assert_eq!(r.len(), 1);
        assert_eq!(r[0].settings.len(), 2, "a table shows whole");
        assert_eq!(r[0].columns.len(), 2);

        let r = search("chat", "Prism", &sections());
        assert_eq!(r.len(), 2, "a section's name finds all of it");
        assert_eq!(r[0].settings.len(), 2);

        assert!(search("nothing like this", "Prism", &sections()).is_empty());
        assert_eq!(search("prism", "Prism", &sections()).len(), 2, "the page's name finds all of it");
    }
}
