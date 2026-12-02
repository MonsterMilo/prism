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
}

/// Draws every section, each in its own card; returns what to save or press.
pub fn show(
    ui: &mut egui::Ui,
    edit: &mut EditState,
    id: &str,
    sections: &[SectionSchema],
    values: &Map<String, Value>,
    game_running: bool,
) -> Vec<Action> {
    let mut actions = Vec::new();
    let t = widgets::t(ui);
    for sec in sections {
        widgets::card(ui, |ui| {
            widgets::section_label(ui, &sec.label);
            if !sec.description.is_empty() {
                ui.label(RichText::new(&sec.description).size(12.5).color(t.muted));
                ui.add_space(2.0);
            }
            ui.spacing_mut().item_spacing.y = 2.0;
            if !sec.columns.is_empty() {
                grid(ui, id, sec, values, &mut actions);
                return;
            }
            for st in &sec.settings {
                let current = values.get(&st.key).unwrap_or(&st.default);
                if st.kind == Kind::Picks {
                    picks_row(ui, id, st, current, &mut actions);
                } else {
                    row(ui, edit, id, st, current, game_running, &mut actions);
                }
            }
        });
    }
    actions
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
                columns: sec.columns.clone(),
                settings: hit,
            });
        }
    }
    out
}

/// Width of one column in a table of toggles.
const GRID_COL: f32 = 74.0;

/// A table of toggles (alert routes): column names on top, then a row per name with a switch per
/// column. The toggles come row by row, labelled "Row: Column".
fn grid(
    ui: &mut egui::Ui,
    id: &str,
    sec: &SectionSchema,
    values: &Map<String, Value>,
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
                            if widgets::switch(ui, &mut on).changed() {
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
        Kind::Picks => 0.0,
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

fn row(
    ui: &mut egui::Ui,
    edit: &mut EditState,
    id: &str,
    st: &SettingSchema,
    current: &Value,
    game_running: bool,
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
    let (left, picked) = widgets::row(ui, label, &st.description, control_width(st), |ui| {
        control(ui, edit, id, st, current, game_running)
    });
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
            if resp.lost_focus() {
                let typed = edit.texts.remove(&me).unwrap_or_default();
                if typed != cur {
                    return save(Value::String(typed));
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
        Kind::Picks => {} // drawn by picks_row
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
        }
    }

    fn sections() -> Vec<SectionSchema> {
        vec![
            SectionSchema {
                label: "Chat".into(),
                description: "Lines in chat".into(),
                columns: Vec::new(),
                settings: vec![
                    st("chat.pluginMessages", "Plugin messages", "Shows \"Loaded\" and similar lines"),
                    st("chat.greeting", "Greeting", ""),
                ],
            },
            SectionSchema {
                label: "Alerts".into(),
                description: String::new(),
                columns: vec!["Card".into(), "Chat".into()],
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
