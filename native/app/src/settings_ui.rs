//! A plugin's settings page in the app: the sections and controls from its schema, editing the
//! same values file the game reads.

use crate::files::{self, Kind, SectionSchema, SettingSchema};
use crate::keys;
use eframe::egui::{self, Color32, RichText};
use serde_json::{Map, Value};

pub const ACCENT: Color32 = Color32::from_rgb(0xb3, 0x7d, 0xff);
pub const MUTED: Color32 = Color32::from_rgb(0x9a, 0x94, 0xa8);

/// What the player did, applied after drawing.
pub enum Action {
    Save { id: String, key: String, value: Value },
    Press { id: String, key: String, label: String },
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

/// An on/off switch.
pub fn switch(ui: &mut egui::Ui, on: &mut bool) -> egui::Response {
    let size = ui.spacing().interact_size.y * egui::vec2(1.8, 0.9);
    let (rect, mut resp) = ui.allocate_exact_size(size, egui::Sense::click());
    if resp.clicked() {
        *on = !*on;
        resp.mark_changed();
    }
    let t = ui.ctx().animate_bool(resp.id, *on);
    let radius = 0.5 * rect.height();
    let off = Color32::from_rgb(0x3a, 0x35, 0x48);
    let bg = lerp_color(off, ACCENT, t);
    ui.painter().rect_filled(rect, radius, bg);
    let x = egui::lerp((rect.left() + radius)..=(rect.right() - radius), t);
    ui.painter()
        .circle_filled(egui::pos2(x, rect.center().y), radius * 0.72, Color32::WHITE);
    resp.on_hover_cursor(egui::CursorIcon::PointingHand)
}

fn lerp_color(a: Color32, b: Color32, t: f32) -> Color32 {
    let l = |x: u8, y: u8| (x as f32 + (y as f32 - x as f32) * t).round() as u8;
    Color32::from_rgb(l(a.r(), b.r()), l(a.g(), b.g()), l(a.b(), b.b()))
}

/// Draws every section; returns what to save or press.
pub fn show(
    ui: &mut egui::Ui,
    edit: &mut EditState,
    id: &str,
    sections: &[SectionSchema],
    values: &Map<String, Value>,
    game_running: bool,
) -> Vec<Action> {
    let mut actions = Vec::new();
    for (i, sec) in sections.iter().enumerate() {
        if i > 0 {
            ui.add_space(6.0);
        }
        ui.label(RichText::new(&sec.label).strong().color(ACCENT));
        if !sec.description.is_empty() {
            ui.label(RichText::new(&sec.description).small().color(MUTED));
        }
        ui.add_space(2.0);
        for st in &sec.settings {
            let current = values.get(&st.key).unwrap_or(&st.default);
            row(ui, edit, id, st, current, game_running, &mut actions);
        }
    }
    actions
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
    let save = |value: Value| Action::Save { id: id.to_string(), key: st.key.clone(), value };
    ui.horizontal(|ui| {
        let left = ui
            .vertical(|ui| {
                let l = ui.label(&st.label);
                if !st.description.is_empty() {
                    ui.label(RichText::new(&st.description).small().color(MUTED));
                }
                l
            })
            .inner;
        if st.kind != Kind::Button {
            left.context_menu(|ui| {
                if ui.button("Reset to default").clicked() {
                    actions.push(save(st.default.clone()));
                    ui.close_menu();
                }
            });
        }
        ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
            if let Some(a) = control(ui, edit, id, st, current, game_running) {
                actions.push(a);
            }
        });
    });
}

fn control(
    ui: &mut egui::Ui,
    edit: &mut EditState,
    id: &str,
    st: &SettingSchema,
    current: &Value,
    game_running: bool,
) -> Option<Action> {
    let me = (id.to_string(), st.key.clone());
    let save = |value: Value| Some(Action::Save { id: id.to_string(), key: st.key.clone(), value });
    match st.kind {
        Kind::Toggle => {
            let mut on = current.as_bool().or(st.default.as_bool()).unwrap_or(false);
            if switch(ui, &mut on).changed() {
                return save(Value::Bool(on));
            }
        }
        Kind::Slider => {
            let saved = current.as_f64().or(st.default.as_f64()).unwrap_or(st.min);
            let mut v = match &edit.dragging {
                Some((a, b, v)) if (a, b) == (&me.0, &me.1) => *v,
                _ => saved,
            };
            let mut slider = egui::Slider::new(&mut v, st.min..=st.max);
            if st.decimal {
                let places = format!("{}", st.step).split('.').nth(1).map_or(0, str::len);
                slider = slider.step_by(st.step).fixed_decimals(places);
            } else {
                slider = slider.integer();
            }
            let resp = ui.add(slider);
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
            let shown = st
                .options
                .iter()
                .position(|o| o == cur)
                .and_then(|i| st.labels.get(i))
                .map(String::as_str)
                .unwrap_or(cur);
            let mut picked = None;
            egui::ComboBox::from_id_salt(("choice", id, &st.key))
                .selected_text(shown)
                .show_ui(ui, |ui| {
                    for (i, opt) in st.options.iter().enumerate() {
                        let label = st.labels.get(i).unwrap_or(opt);
                        if ui.selectable_label(opt == cur, label).clicked() && opt != cur {
                            picked = Some(opt.clone());
                        }
                    }
                });
            if let Some(p) = picked {
                return save(Value::String(p));
            }
        }
        Kind::Text => {
            let cur = current.as_str().or(st.default.as_str()).unwrap_or("").to_string();
            let buf = edit.texts.entry(me.clone()).or_insert_with(|| cur.clone());
            let resp = ui.add(egui::TextEdit::singleline(buf).desired_width(170.0));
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
                        if let egui::Event::Key { key, pressed: true, .. } = e {
                            got = if *key == egui::Key::Escape { Some(None) } else { keys::from_egui(*key).map(Some) };
                        }
                    }
                });
                if got.is_none() && ui.input(|i| i.focused) {
                    got = keys::modifier_down().map(Some);
                }
                let b = ui.add(egui::Button::new(RichText::new("Press a key...").color(ACCENT)).fill(ACCENT.linear_multiply(0.2)));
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
                if ui.button(keys::name(code)).on_hover_text("Click, then press a key (Esc cancels)").clicked() {
                    edit.capturing = Some(me);
                }
                if code != 0 && ui.small_button("Clear").on_hover_text("No key").clicked() {
                    return save(Value::from(0));
                }
            }
        }
        Kind::Color => {
            let saved = files::parse_color(current).or(files::parse_color(&st.default)).unwrap_or(0xFFFF_FFFF);
            let argb = match &edit.picking {
                Some((a, b, v)) if (a, b) == (&me.0, &me.1) => *v,
                _ => saved,
            };
            let [a, r, g, b] = argb.to_be_bytes();
            let mut c = Color32::from_rgba_unmultiplied(r, g, b, a);
            if egui::color_picker::color_edit_button_srgba(ui, &mut c, egui::color_picker::Alpha::OnlyBlend).changed() {
                let [r, g, b, a] = c.to_srgba_unmultiplied();
                edit.picking = Some((me.0.clone(), me.1.clone(), u32::from_be_bytes([a, r, g, b])));
            } else if !ui.input(|i| i.pointer.any_down()) {
                if let Some((_, _, v)) = edit.picking.take_if(|(a, b, _)| (&*a, &*b) == (&me.0, &me.1)) {
                    if v != saved {
                        return save(Value::String(files::color_string(v)));
                    }
                }
            }
        }
        Kind::Button => {
            let resp = ui
                .add_enabled(game_running, egui::Button::new(&st.label))
                .on_disabled_hover_text("Works while the game is running with Prism");
            if resp.clicked() {
                return Some(Action::Press { id: id.to_string(), key: st.key.clone(), label: st.label.clone() });
            }
        }
    }
    None
}
