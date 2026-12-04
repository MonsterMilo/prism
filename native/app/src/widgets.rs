//! The app's controls, drawn to match the in-game menu: buttons, switches, segmented choices,
//! sliders, dropdowns, cards, icons and the logo.

use crate::theme::{self, mix, Theme};
use eframe::egui::{
    self, pos2, vec2, Align2, Color32, FontId, Pos2, Rect, Response, RichText, Sense, Shape,
    Stroke, Ui,
};

pub fn t(ui: &Ui) -> Theme {
    theme::current(ui.ctx())
}

pub fn semi(text: impl Into<String>, size: f32) -> RichText {
    RichText::new(text.into())
        .family(theme::semibold())
        .size(size)
}

pub fn semi_font(size: f32) -> FontId {
    FontId::new(size, theme::semibold())
}

pub fn font(size: f32) -> FontId {
    FontId::proportional(size)
}

fn ease(x: f32) -> f32 {
    let x = x.clamp(0.0, 1.0);
    1.0 - (1.0 - x).powi(3)
}

// ---------------------------------------------------------------------------------------------
// Buttons

#[derive(Clone, Copy, PartialEq)]
pub enum Look {
    /// accent fill: the main thing to do
    Primary,
    /// quiet fill
    Secondary,
    /// no fill until hovered
    Ghost,
    /// red text (asks before it does anything)
    Danger,
    /// red fill (the second click of a Danger)
    DangerSolid,
}

pub struct Btn<'a> {
    text: &'a str,
    look: Look,
    small: bool,
    enabled: bool,
    icon: Option<Icon>,
}

impl<'a> Btn<'a> {
    pub fn new(text: &'a str, look: Look) -> Self {
        Btn {
            text,
            look,
            small: false,
            enabled: true,
            icon: None,
        }
    }

    pub fn primary(text: &'a str) -> Self {
        Self::new(text, Look::Primary)
    }

    pub fn secondary(text: &'a str) -> Self {
        Self::new(text, Look::Secondary)
    }

    pub fn ghost(text: &'a str) -> Self {
        Self::new(text, Look::Ghost)
    }

    pub fn small(mut self) -> Self {
        self.small = true;
        self
    }

    pub fn enabled(mut self, on: bool) -> Self {
        self.enabled = on;
        self
    }

    pub fn icon(mut self, icon: Icon) -> Self {
        self.icon = Some(icon);
        self
    }

    pub fn show(self, ui: &mut Ui) -> Response {
        let t = t(ui);
        let size = if self.small { 13.0 } else { 14.0 };
        let galley = ui.painter().layout_no_wrap(
            self.text.to_string(),
            semi_font(size),
            Color32::PLACEHOLDER,
        );
        let (pad, h) = if self.small {
            (10.0, 28.0)
        } else {
            (14.0, 32.0)
        };
        let icon_w = match (self.icon, self.text.is_empty()) {
            (None, _) => 0.0,
            (Some(_), true) => 16.0,
            (Some(_), false) => 16.0 + 6.0,
        };
        let w = if self.text.is_empty() {
            h
        } else {
            galley.size().x + pad * 2.0 + icon_w
        };
        let sense = if self.enabled {
            Sense::click()
        } else {
            Sense::hover()
        };
        let (rect, resp) = ui.allocate_exact_size(vec2(w, h), sense);
        if !ui.is_rect_visible(rect) {
            return resp;
        }
        let hover = ui.ctx().animate_bool_with_time(
            resp.id.with("hover"),
            self.enabled && resp.hovered(),
            0.12,
        );
        let down = self.enabled && resp.is_pointer_button_down_on();
        let (fill, text, stroke) = match self.look {
            Look::Primary => (
                mix(t.accent, t.accent_hover, hover),
                t.accent_text,
                Color32::TRANSPARENT,
            ),
            Look::Secondary => (mix(t.ctrl, t.ctrl_hover, hover), t.text, t.ctrl_border),
            Look::Ghost => (
                t.ctrl_hover.gamma_multiply(hover),
                mix(t.muted, t.text, hover),
                Color32::TRANSPARENT,
            ),
            Look::Danger => (
                mix(t.ctrl, t.bad.gamma_multiply(0.16), hover),
                t.bad,
                t.ctrl_border,
            ),
            Look::DangerSolid => (
                mix(t.bad, theme::lift(t.bad, 0.15), hover),
                Color32::WHITE,
                Color32::TRANSPARENT,
            ),
        };
        let mut painter = ui.painter_at(rect.expand(16.0));
        if !self.enabled {
            painter.set_opacity(0.45);
        }
        let r = rect.shrink(if down { 0.75 } else { 0.0 });
        let rounding = 9.0;
        if matches!(self.look, Look::Primary | Look::DangerSolid) && self.enabled {
            let base = if self.look == Look::Primary {
                t.accent
            } else {
                t.bad
            };
            let glow = if t.glow != Color32::TRANSPARENT {
                0.45
            } else if t.light {
                0.28
            } else {
                0.0
            };
            if glow > 0.0 {
                let s = egui::Shadow {
                    offset: vec2(0.0, 3.0),
                    blur: 12.0,
                    spread: 0.0,
                    color: base.gamma_multiply(glow * (0.7 + 0.3 * hover)),
                };
                painter.add(s.as_shape(r, rounding));
            }
        }
        crisp_rect(&painter, r, rounding, fill, stroke);
        let mut x = r.center().x - (w - pad * 2.0) / 2.0;
        if self.text.is_empty() {
            x = r.center().x - 8.0;
        }
        if let Some(icon) = self.icon {
            let ir = Rect::from_center_size(pos2(x + 8.0, r.center().y), vec2(15.0, 15.0));
            paint_icon(&painter, ir, icon, text);
            x += icon_w;
        }
        if !self.text.is_empty() {
            painter.galley(pos2(x, r.center().y - galley.size().y / 2.0), galley, text);
        }
        if self.enabled {
            resp.on_hover_cursor(egui::CursorIcon::PointingHand)
        } else {
            resp
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Controls

/// An on/off switch.
pub fn switch(ui: &mut Ui, on: &mut bool) -> Response {
    let t = t(ui);
    let (rect, mut resp) = ui.allocate_exact_size(vec2(40.0, 23.0), Sense::click());
    if resp.clicked() {
        *on = !*on;
        resp.mark_changed();
    }
    let k = ease(ui.ctx().animate_bool_with_time(resp.id, *on, 0.16));
    let hover = ui
        .ctx()
        .animate_bool_with_time(resp.id.with("hover"), resp.hovered(), 0.12);
    let p = ui.painter();
    let radius = rect.height() / 2.0;
    let mut track = mix(t.track, t.accent, k);
    if hover > 0.0 {
        track = mix(
            track,
            if k > 0.5 {
                t.accent_hover
            } else {
                t.ctrl_hover.gamma_multiply(2.0)
            },
            0.35 * hover,
        );
    }
    if t.glow != Color32::TRANSPARENT && k > 0.0 {
        let s = egui::Shadow {
            offset: egui::Vec2::ZERO,
            blur: 10.0,
            spread: 0.0,
            color: t.glow.gamma_multiply(0.5 * k),
        };
        p.add(s.as_shape(rect, radius));
    }
    p.rect_filled(rect, radius, track);
    let knob_r = radius - 2.5;
    let x = egui::lerp((rect.left() + radius)..=(rect.right() - radius), k);
    let c = pos2(x, rect.center().y);
    if t.light {
        p.circle_filled(
            c + vec2(0.0, 1.0),
            knob_r + 0.5,
            Color32::from_black_alpha(28),
        );
    }
    p.circle_filled(c, knob_r, mix(t.knob_off, t.knob, k));
    resp.on_hover_cursor(egui::CursorIcon::PointingHand)
}

/// Options side by side, the picked one filled. Returns the newly picked index.
pub fn segmented(ui: &mut Ui, id: egui::Id, labels: &[String], picked: usize) -> Option<usize> {
    let t = t(ui);
    let fnt = semi_font(13.0);
    let galleys: Vec<_> = labels
        .iter()
        .map(|l| {
            ui.painter()
                .layout_no_wrap(l.clone(), fnt.clone(), Color32::PLACEHOLDER)
        })
        .collect();
    let widths: Vec<f32> = galleys.iter().map(|g| g.size().x + 24.0).collect();
    let total = widths.iter().sum::<f32>() + 4.0;
    let (rect, _) = ui.allocate_exact_size(vec2(total, 30.0), Sense::hover());
    let p = ui.painter();
    crisp_rect(p, rect, 9.0, t.ctrl, t.ctrl_border);
    // the filled chip slides to the picked option
    let lefts: Vec<f32> = widths
        .iter()
        .scan(rect.left() + 2.0, |x, w| {
            let l = *x;
            *x += w;
            Some(l)
        })
        .collect();
    let i = picked.min(labels.len().saturating_sub(1));
    let cx = ui.ctx().animate_value_with_time(
        id.with("x"),
        lefts.get(i).copied().unwrap_or(rect.left()) - rect.left(),
        0.18,
    );
    let cw =
        ui.ctx()
            .animate_value_with_time(id.with("w"), widths.get(i).copied().unwrap_or(0.0), 0.18);
    let chip = Rect::from_min_size(
        pos2(rect.left() + cx, rect.top() + 2.0),
        vec2(cw, rect.height() - 4.0),
    );
    if t.light {
        p.add(t.soft_shadow(0.35).as_shape(chip, 7.0));
    }
    p.rect_filled(chip, 7.0, t.accent);
    let mut out = None;
    for (n, g) in galleys.into_iter().enumerate() {
        let r = Rect::from_min_size(pos2(lefts[n], rect.top()), vec2(widths[n], rect.height()));
        let resp = ui
            .interact(r, id.with(n), Sense::click())
            .on_hover_cursor(egui::CursorIcon::PointingHand);
        let on = (chip.center().x - r.center().x).abs() < r.width() / 2.0;
        let col = if on {
            t.accent_text
        } else if resp.hovered() {
            t.text
        } else {
            t.muted
        };
        ui.painter().galley(r.center() - g.size() / 2.0, g, col);
        if resp.clicked() && n != picked {
            out = Some(n);
        }
    }
    out
}

/// Picks: a chip per option, wrapping onto more lines; picked ones are filled and numbered in the
/// order picked, the rest show a +. Returns the option clicked.
pub fn picks(ui: &mut Ui, id: egui::Id, labels: &[String], picked: &[usize], max: usize) -> Option<usize> {
    let t = t(ui);
    let fnt = semi_font(13.0);
    let full = picked.len() >= max;
    let mut out = None;
    ui.horizontal_wrapped(|ui| {
        ui.spacing_mut().item_spacing = vec2(6.0, 6.0);
        for (n, l) in labels.iter().enumerate() {
            let at = picked.iter().position(|&p| p == n);
            let on = at.is_some();
            let dim = !on && full;
            let g = ui.painter().layout_no_wrap(l.clone(), fnt.clone(), Color32::PLACEHOLDER);
            let mark = at.map_or("+".to_string(), |i| (i + 1).to_string());
            let mg = ui.painter().layout_no_wrap(mark, semi_font(12.0), Color32::PLACEHOLDER);
            let (rect, _) = ui.allocate_exact_size(vec2(g.size().x + 40.0, 28.0), Sense::hover());
            let resp = ui.interact(rect, id.with(n), Sense::click());
            let resp = if dim { resp } else { resp.on_hover_cursor(egui::CursorIcon::PointingHand) };
            let p = ui.painter();
            if on {
                if t.light {
                    p.add(t.soft_shadow(0.35).as_shape(rect, 8.0));
                }
                p.rect_filled(rect, 8.0, t.accent);
            } else {
                let fill = if resp.hovered() && !dim { t.ctrl_hover } else { t.ctrl };
                crisp_rect(p, rect, 8.0, fill, t.ctrl_border);
            }
            let (text, sub) = if on {
                (t.accent_text, t.accent_text.gamma_multiply(0.7))
            } else if dim {
                (t.muted.gamma_multiply(0.6), t.muted.gamma_multiply(0.4))
            } else {
                (t.text, t.muted)
            };
            let mc = pos2(rect.left() + 15.0, rect.center().y);
            p.galley(mc - mg.size() / 2.0, mg, sub);
            p.galley(pos2(rect.left() + 27.0, rect.center().y - g.size().y / 2.0), g, text);
            if resp.clicked() && !dim {
                out = Some(n);
            }
        }
    });
    out
}

/// A slider: drag or click the track. `value` is what to show; the response says when it moved
/// (`changed`), is being dragged, or was let go.
pub fn slider(
    ui: &mut Ui,
    value: &mut f64,
    min: f64,
    max: f64,
    step: f64,
    decimals: usize,
) -> Response {
    let t = t(ui);
    let track_w = 170.0;
    let (rect, mut resp) =
        ui.allocate_exact_size(vec2(track_w + 52.0, 26.0), Sense::click_and_drag());
    let track = Rect::from_min_size(
        pos2(rect.left() + 9.0, rect.center().y - 2.5),
        vec2(track_w - 18.0, 5.0),
    );
    if resp.is_pointer_button_down_on() || resp.clicked() {
        if let Some(pos) = resp.interact_pointer_pos() {
            let f = ((pos.x - track.left()) / track.width()).clamp(0.0, 1.0) as f64;
            let mut v = min + f * (max - min);
            if step > 0.0 {
                v = (v / step).round() * step;
            }
            v = v.clamp(min, max);
            if (v - *value).abs() > f64::EPSILON {
                *value = v;
                resp.mark_changed();
            }
        }
    }
    let p = ui.painter();
    let f = if max > min {
        ((*value - min) / (max - min)).clamp(0.0, 1.0) as f32
    } else {
        0.0
    };
    let hover = ui.ctx().animate_bool_with_time(
        resp.id.with("hover"),
        resp.hovered() || resp.dragged(),
        0.12,
    );
    p.rect_filled(track, 2.5, t.track);
    let kx = track.left() + track.width() * f;
    p.rect_filled(
        Rect::from_min_max(track.min, pos2(kx, track.max.y)),
        2.5,
        t.accent,
    );
    let c = pos2(kx, track.center().y);
    let kr = 8.5 + 1.0 * hover;
    if t.light {
        p.circle_filled(c + vec2(0.0, 1.0), kr + 0.5, Color32::from_black_alpha(34));
    }
    if t.glow != Color32::TRANSPARENT {
        p.circle_filled(c, kr + 3.0, t.glow.gamma_multiply(0.18));
    }
    p.circle(
        c,
        kr,
        t.knob,
        theme::stroke(
            1.0,
            if t.light {
                Color32::from_black_alpha(14)
            } else {
                t.accent
            },
        ),
    );
    let shown = format!("{:.*}", decimals, value);
    p.text(
        pos2(rect.right(), rect.center().y),
        Align2::RIGHT_CENTER,
        shown,
        semi_font(14.0),
        t.text,
    );
    resp.on_hover_cursor(egui::CursorIcon::PointingHand)
}

/// A button that opens a list to pick from. Each option can show a colour dot.
pub fn dropdown(
    ui: &mut Ui,
    id: egui::Id,
    options: &[(String, Option<Color32>)],
    picked: Option<usize>,
) -> Option<usize> {
    let t = t(ui);
    let (label, swatch) = picked
        .and_then(|i| options.get(i))
        .cloned()
        .unwrap_or_default();
    let galley = ui.painter().layout_no_wrap(label, semi_font(13.5), t.text);
    let sw = if swatch.is_some() { 18.0 } else { 0.0 };
    let w = (galley.size().x + sw + 52.0).max(140.0);
    let (rect, resp) = ui.allocate_exact_size(vec2(w, 32.0), Sense::click());
    let popup = id.with("popup");
    let open = ui.memory(|m| m.is_popup_open(popup));
    let hover =
        ui.ctx()
            .animate_bool_with_time(resp.id.with("hover"), resp.hovered() || open, 0.12);
    let p = ui.painter();
    crisp_rect(p, rect, 9.0, mix(t.ctrl, t.ctrl_hover, hover), if open { t.accent } else { t.ctrl_border });
    let mut x = rect.left() + 12.0;
    if let Some(c) = swatch {
        swatch_dot(p, pos2(x + 5.0, rect.center().y), c, &t);
        x += sw;
    }
    p.galley(
        pos2(x, rect.center().y - galley.size().y / 2.0),
        galley,
        t.text,
    );
    let chev = Rect::from_center_size(pos2(rect.right() - 16.0, rect.center().y), vec2(12.0, 12.0));
    paint_icon(
        p,
        chev,
        if open {
            Icon::ChevronUp
        } else {
            Icon::ChevronDown
        },
        t.muted,
    );
    let resp = resp.on_hover_cursor(egui::CursorIcon::PointingHand);
    if resp.clicked() {
        ui.memory_mut(|m| m.toggle_popup(popup));
    }
    let mut out = None;
    egui::popup::popup_below_widget(
        ui,
        popup,
        &resp,
        egui::PopupCloseBehavior::CloseOnClick,
        |ui| {
            ui.set_min_width(w - 12.0);
            for (i, (label, swatch)) in options.iter().enumerate() {
                let (r, row) =
                    ui.allocate_exact_size(vec2(ui.available_width(), 30.0), Sense::click());
                let on = Some(i) == picked;
                if row.hovered() {
                    ui.painter().rect_filled(r, 7.0, t.ctrl_hover);
                }
                let mut x = r.left() + 10.0;
                if let Some(c) = swatch {
                    swatch_dot(ui.painter(), pos2(x + 5.0, r.center().y), *c, &t);
                    x += 18.0;
                }
                let fnt = if on { semi_font(13.5) } else { font(13.5) };
                ui.painter().text(
                    pos2(x, r.center().y),
                    Align2::LEFT_CENTER,
                    label,
                    fnt,
                    if on { t.text } else { t.nav_text },
                );
                if on {
                    let ir = Rect::from_center_size(
                        pos2(r.right() - 14.0, r.center().y),
                        vec2(13.0, 13.0),
                    );
                    paint_icon(ui.painter(), ir, Icon::Check, t.accent);
                }
                if row
                    .on_hover_cursor(egui::CursorIcon::PointingHand)
                    .clicked()
                    && !on
                {
                    out = Some(i);
                }
            }
        },
    );
    out
}

fn swatch_dot(p: &egui::Painter, c: Pos2, col: Color32, t: &Theme) {
    p.circle(
        c,
        5.5,
        col,
        theme::stroke(
            1.0,
            if t.light {
                Color32::from_black_alpha(30)
            } else {
                Color32::from_white_alpha(40)
            },
        ),
    );
}

/// A thin progress bar (0..1).
pub fn progress(ui: &mut Ui, frac: f32) {
    let t = t(ui);
    let (rect, _) = ui.allocate_exact_size(vec2(ui.available_width(), 6.0), Sense::hover());
    let shown = ui.ctx().animate_value_with_time(
        egui::Id::new("progress").with(rect.min.y as i32),
        frac.clamp(0.0, 1.0),
        0.25,
    );
    let p = ui.painter();
    p.rect_filled(rect, 3.0, t.track);
    let fill = Rect::from_min_size(
        rect.min,
        vec2((rect.width() * shown).max(6.0), rect.height()),
    );
    p.rect_filled(fill, 3.0, t.accent);
    // a soft light moving along the filled part
    let time = ui.input(|i| i.time) as f32;
    let x = fill.left() + (time * 0.8).fract() * (fill.width() + 60.0) - 30.0;
    let shine =
        Rect::from_center_size(pos2(x, fill.center().y), vec2(40.0, fill.height())).intersect(fill);
    if shine.width() > 0.0 {
        p.rect_filled(shine, 3.0, Color32::from_white_alpha(50));
    }
    ui.ctx().request_repaint();
}

// ---------------------------------------------------------------------------------------------
// Layout pieces

/// A rounded card holding a group of things.
pub fn card<R>(ui: &mut Ui, add: impl FnOnce(&mut Ui) -> R) -> R {
    let t = t(ui);
    let r = egui::Frame::none()
        .fill(t.card)
        .rounding(14.0)
        .shadow(t.soft_shadow(0.55))
        .inner_margin(egui::Margin {
            left: 18.0,
            right: 18.0,
            top: 14.0,
            bottom: 14.0,
        })
        .show(ui, |ui| {
            ui.set_width(ui.available_width());
            add(ui)
        });
    outline(ui.painter(), r.response.rect, 14.0, t.card_border);
    ui.add_space(12.0);
    r.inner
}

/// A rounded rectangle with crisp edges: snapped to whole pixels, with an outline exactly a whole
/// number of pixels wide. (At 125% or 150% Windows scaling a 1-point line falls between pixels
/// and comes out grey and uneven.)
pub fn crisp_rect(p: &egui::Painter, rect: Rect, rounding: f32, fill: Color32, edge: Color32) {
    let r = p.round_rect_to_pixels(rect);
    if fill != Color32::TRANSPARENT {
        p.rect_filled(r, rounding, fill);
    }
    outline(p, r, rounding, edge);
}

/// Just the crisp outline of a rounded rectangle. (egui draws a one-pixel line on whole pixel
/// coordinates as exactly one row of pixels.)
pub fn outline(p: &egui::Painter, rect: Rect, rounding: f32, edge: Color32) {
    if edge == Color32::TRANSPARENT {
        return;
    }
    let ppp = p.ctx().pixels_per_point();
    let w = ppp.round().max(1.0) / ppp;
    p.rect_stroke(p.round_rect_to_pixels(rect), rounding, theme::stroke(w, edge));
}

/// One pixel wide, whatever the scaling.
pub fn hairline(ctx: &egui::Context) -> f32 {
    1.0 / ctx.pixels_per_point()
}

/// A small upper-case heading inside a card ("MENU").
pub fn section_label(ui: &mut Ui, text: &str) {
    let t = t(ui);
    ui.label(
        semi(text.to_uppercase(), 11.5)
            .color(t.section)
            .extra_letter_spacing(0.8),
    );
    ui.add_space(4.0);
}

/// A row in a card: label and description on the left, `control` on the right. The row lights up
/// under the mouse, like the menu's rows.
pub fn row<R>(
    ui: &mut Ui,
    label: &str,
    description: &str,
    control_w: f32,
    control: impl FnOnce(&mut Ui) -> R,
) -> (Response, R) {
    let t = t(ui);
    let bg = ui.painter().add(Shape::Noop);
    let full = ui.available_width();
    let top = ui.cursor().min;
    let inner = ui.horizontal(|ui| {
        ui.add_space(8.0);
        let left = ui
            .vertical(|ui| {
                ui.set_max_width((full - control_w - 36.0).max(80.0));
                ui.add_space(5.0);
                let l = ui.add(
                    egui::Label::new(RichText::new(label).size(14.0).color(t.text)).truncate(),
                );
                if !description.is_empty() {
                    ui.add_space(-3.0);
                    ui.add(
                        egui::Label::new(RichText::new(description).size(12.5).color(t.muted))
                            .wrap(),
                    );
                }
                ui.add_space(5.0);
                l
            })
            .inner;
        let r = ui
            .with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                ui.add_space(8.0);
                control(ui)
            })
            .inner;
        (left, r)
    });
    let rect = Rect::from_min_max(
        pos2(top.x - 2.0, inner.response.rect.top()),
        pos2(top.x + full + 2.0, inner.response.rect.bottom()),
    );
    if ui.rect_contains_pointer(rect) {
        ui.painter()
            .set(bg, Shape::rect_filled(rect, 9.0, t.row_hover));
    }
    inner.inner
}

/// A coloured dot and a short word, like "● Injected".
pub fn status(ui: &mut Ui, text: &str, color: Color32) {
    let t = t(ui);
    ui.horizontal(|ui| {
        ui.spacing_mut().item_spacing.x = 6.0;
        let (r, _) = ui.allocate_exact_size(vec2(8.0, 16.0), Sense::hover());
        ui.painter().circle_filled(r.center(), 3.5, color);
        let text = RichText::new(text).size(12.5).color(if color == t.faint { t.muted } else { color });
        ui.add(egui::Label::new(text).truncate());
    });
}

/// A status dot and word, then more about it in small grey text.
pub fn status_detail(ui: &mut Ui, text: &str, color: Color32, detail: &str) {
    let t = t(ui);
    ui.horizontal(|ui| {
        ui.spacing_mut().item_spacing.x = 6.0;
        let (r, _) = ui.allocate_exact_size(vec2(8.0, 16.0), Sense::hover());
        ui.painter().circle_filled(r.center(), 3.5, color);
        let mut job = egui::text::LayoutJob::default();
        let fmt = |size: f32, color: Color32| egui::TextFormat { font_id: egui::FontId::proportional(size), color, ..Default::default() };
        job.append(text, 0.0, fmt(12.5, if color == t.faint { t.muted } else { color }));
        if !detail.is_empty() {
            job.append(&format!("  ·  {detail}"), 0.0, fmt(11.5, t.faint));
        }
        ui.add(egui::Label::new(job).truncate());
    });
}

/// A rounded tile with a picture (a texture) in it.
pub fn image_tile(ui: &mut Ui, texture: &egui::TextureHandle, color: Color32, size: f32) -> Response {
    let (rect, resp) = ui.allocate_exact_size(vec2(size, size), Sense::hover());
    let p = ui.painter();
    p.rect_filled(rect, size * 0.28, color.gamma_multiply(0.14));
    let uv = egui::Rect::from_min_max(egui::pos2(0.0, 0.0), egui::pos2(1.0, 1.0));
    p.image(texture.id(), rect.shrink(size * 0.18), uv, Color32::WHITE);
    resp
}

/// A rounded tile with an icon, tinted with `color`.
pub fn icon_tile(ui: &mut Ui, icon: Icon, color: Color32, size: f32) -> Response {
    let (rect, resp) = ui.allocate_exact_size(vec2(size, size), Sense::hover());
    let p = ui.painter();
    p.rect_filled(rect, size * 0.28, color.gamma_multiply(0.14));
    paint_icon(p, rect.shrink(size * 0.27), icon, color);
    resp
}

/// A rounded tile with the first letter of a name.
pub fn letter_tile(ui: &mut Ui, name: &str, color: Color32, size: f32) {
    let (rect, _) = ui.allocate_exact_size(vec2(size, size), Sense::hover());
    let p = ui.painter();
    p.rect_filled(rect, size * 0.28, color.gamma_multiply(0.14));
    let letter = name
        .chars()
        .find(|c| c.is_alphanumeric())
        .map(|c| c.to_uppercase().to_string())
        .unwrap_or_default();
    p.text(
        rect.center(),
        Align2::CENTER_CENTER,
        letter,
        semi_font(size * 0.45),
        color,
    );
}

/// A centred icon, title and line, for a page or list with nothing in it yet.
pub fn empty(ui: &mut Ui, icon: Icon, title: &str, text: &str) {
    let t = t(ui);
    ui.vertical_centered(|ui| {
        ui.add_space(26.0);
        let (rect, _) = ui.allocate_exact_size(vec2(56.0, 56.0), Sense::hover());
        crisp_rect(ui.painter(), rect, 16.0, t.ctrl, t.ctrl_border);
        paint_icon(ui.painter(), rect.shrink(16.0), icon, t.faint);
        ui.add_space(10.0);
        ui.label(semi(title, 16.0).color(t.text));
        ui.add_space(-2.0);
        ui.label(RichText::new(text).size(13.0).color(t.muted));
        ui.add_space(26.0);
    });
}

/// A grey placeholder bar that gently pulses while something loads.
pub fn skeleton(ui: &mut Ui, w: f32, h: f32) {
    let t = t(ui);
    let (rect, _) = ui.allocate_exact_size(vec2(w.min(ui.available_width()), h), Sense::hover());
    let time = ui.input(|i| i.time) as f32;
    let k = 0.5 + 0.5 * (time * 3.0 - rect.top() * 0.02).sin();
    ui.painter()
        .rect_filled(rect, h / 2.0, mix(t.ctrl, t.ctrl_hover, k));
    ui.ctx().request_repaint();
}

/// A soft glow just outside a rounded rectangle (Neon), leaving its inside alone.
pub fn outer_glow(p: &egui::Painter, rect: Rect, rounding: f32, color: Color32) {
    for (i, a) in [0.22, 0.12, 0.06, 0.03].iter().enumerate() {
        let e = 1.0 + i as f32 * 1.5;
        p.rect_stroke(rect.expand(e), rounding + e, theme::stroke(1.5, color.gamma_multiply(*a)));
    }
}

// ---------------------------------------------------------------------------------------------
// The logo

/// The Prism gem: a diamond with a colour per corner (top, left, bottom, right).
pub fn gem(p: &egui::Painter, center: Pos2, size: f32, colors: [Color32; 4]) {
    let h = size / 2.0;
    let pts = [
        pos2(center.x, center.y - h),
        pos2(center.x - h, center.y),
        pos2(center.x, center.y + h),
        pos2(center.x + h, center.y),
    ];
    let normals = [
        vec2(0.0, -1.0),
        vec2(-1.0, 0.0),
        vec2(0.0, 1.0),
        vec2(1.0, 0.0),
    ];
    let mut mesh = egui::Mesh::default();
    let feather = 0.6;
    for i in 0..4 {
        mesh.colored_vertex(pts[i] - normals[i] * feather, colors[i]);
    }
    for i in 0..4 {
        mesh.colored_vertex(pts[i] + normals[i] * feather, Color32::TRANSPARENT);
    }
    mesh.add_triangle(0, 1, 2);
    mesh.add_triangle(0, 2, 3);
    for i in 0..4u32 {
        let j = (i + 1) % 4;
        mesh.add_triangle(i, j, 4 + i);
        mesh.add_triangle(j, 4 + j, 4 + i);
    }
    p.add(Shape::mesh(mesh));
    // a soft highlight on the upper-left face
    let hl = [
        pts[0],
        pos2(center.x - h * 0.5, center.y - h * 0.5 + 0.2),
        center,
    ];
    p.add(Shape::convex_polygon(
        hl.to_vec(),
        Color32::from_white_alpha(46),
        Stroke::NONE,
    ));
}

// ---------------------------------------------------------------------------------------------
// Icons (drawn, so they stay sharp at any scale)

#[derive(Clone, Copy, PartialEq, Debug)]
pub enum Icon {
    Home,
    Cube,
    Sliders,
    Plugin,
    Download,
    Log,
    Folder,
    Refresh,
    Check,
    Close,
    ChevronDown,
    ChevronUp,
    External,
    Copy,
    Trash,
    ArrowUp,
    Key,
    Search,
}

pub fn paint_icon(p: &egui::Painter, rect: Rect, icon: Icon, color: Color32) {
    let s = rect.width().min(rect.height());
    let o = rect.center() - vec2(s, s) / 2.0;
    let at = |x: f32, y: f32| pos2(o.x + x * s, o.y + y * s);
    let stroke = theme::stroke((s * 0.095).clamp(1.3, 2.2), color);
    let line = |pts: &[(f32, f32)]| {
        let v: Vec<Pos2> = pts.iter().map(|&(x, y)| at(x, y)).collect();
        p.add(Shape::line(v, stroke));
    };
    let closed = |pts: &[(f32, f32)]| {
        let v: Vec<Pos2> = pts.iter().map(|&(x, y)| at(x, y)).collect();
        p.add(Shape::closed_line(v, stroke));
    };
    match icon {
        Icon::Home => {
            line(&[(0.1, 0.5), (0.5, 0.14), (0.9, 0.5)]);
            line(&[(0.22, 0.4), (0.22, 0.88), (0.78, 0.88), (0.78, 0.4)]);
            line(&[(0.41, 0.88), (0.41, 0.64), (0.59, 0.64), (0.59, 0.88)]);
        }
        Icon::Cube => {
            closed(&[
                (0.5, 0.08),
                (0.88, 0.29),
                (0.88, 0.71),
                (0.5, 0.92),
                (0.12, 0.71),
                (0.12, 0.29),
            ]);
            line(&[(0.12, 0.29), (0.5, 0.5), (0.88, 0.29)]);
            line(&[(0.5, 0.5), (0.5, 0.92)]);
        }
        Icon::Sliders => {
            for (y, k) in [(0.24, 0.32), (0.5, 0.68), (0.76, 0.44)] {
                line(&[(0.1, y), (k - 0.1, y)]);
                line(&[(k + 0.1, y), (0.9, y)]);
                p.circle_stroke(at(k, y), s * 0.1, stroke);
            }
        }
        Icon::Plugin => {
            // a puzzle piece: square with a knob on top and on the right
            let r = s * 0.11;
            line(&[
                (0.38, 0.22),
                (0.14, 0.22),
                (0.14, 0.86),
                (0.78, 0.86),
                (0.78, 0.62),
            ]);
            line(&[(0.62, 0.22), (0.78, 0.22), (0.78, 0.38)]);
            p.add(Shape::line(arc(at(0.5, 0.2), r, 180.0, 360.0), stroke));
            p.add(Shape::line(arc(at(0.8, 0.5), r, 270.0, 450.0), stroke));
        }
        Icon::Download => {
            line(&[(0.5, 0.1), (0.5, 0.62)]);
            line(&[(0.28, 0.42), (0.5, 0.64), (0.72, 0.42)]);
            line(&[(0.12, 0.66), (0.12, 0.88), (0.88, 0.88), (0.88, 0.66)]);
        }
        Icon::Key => {
            // a round head on the left, the shaft going right with two teeth
            p.circle_stroke(at(0.3, 0.5), s * 0.19, stroke);
            line(&[(0.49, 0.5), (0.9, 0.5)]);
            line(&[(0.76, 0.5), (0.76, 0.68)]);
            line(&[(0.88, 0.5), (0.88, 0.64)]);
        }
        Icon::Search => {
            p.circle_stroke(at(0.43, 0.43), s * 0.29, stroke);
            line(&[(0.65, 0.65), (0.88, 0.88)]);
        }
        Icon::ArrowUp => {
            line(&[(0.5, 0.88), (0.5, 0.14)]);
            line(&[(0.22, 0.42), (0.5, 0.14), (0.78, 0.42)]);
        }
        Icon::Log => {
            for (y, w) in [(0.2, 0.86), (0.4, 0.7), (0.6, 0.86), (0.8, 0.52)] {
                line(&[(0.14, y), (w, y)]);
            }
        }
        Icon::Folder => {
            closed(&[
                (0.1, 0.22),
                (0.4, 0.22),
                (0.5, 0.33),
                (0.9, 0.33),
                (0.9, 0.82),
                (0.1, 0.82),
            ]);
        }
        Icon::Refresh => {
            p.add(Shape::line(
                arc(at(0.5, 0.5), s * 0.34, -60.0, 230.0),
                stroke,
            ));
            let tip = at(0.5, 0.5) + egui::Vec2::angled((-60.0f32).to_radians()) * s * 0.34;
            p.add(Shape::line(
                vec![
                    tip + vec2(-s * 0.2, -s * 0.02),
                    tip,
                    tip + vec2(-s * 0.02, s * 0.2),
                ],
                stroke,
            ));
        }
        Icon::Check => line(&[(0.16, 0.52), (0.4, 0.75), (0.84, 0.28)]),
        Icon::Close => {
            line(&[(0.22, 0.22), (0.78, 0.78)]);
            line(&[(0.78, 0.22), (0.22, 0.78)]);
        }
        Icon::ChevronDown => line(&[(0.22, 0.38), (0.5, 0.66), (0.78, 0.38)]),
        Icon::ChevronUp => line(&[(0.22, 0.62), (0.5, 0.34), (0.78, 0.62)]),
        Icon::External => {
            line(&[(0.3, 0.7), (0.76, 0.24)]);
            line(&[(0.4, 0.24), (0.76, 0.24), (0.76, 0.6)]);
        }
        Icon::Copy => {
            p.rect_stroke(
                Rect::from_min_max(at(0.32, 0.32), at(0.88, 0.88)),
                s * 0.1,
                stroke,
            );
            line(&[
                (0.68, 0.18),
                (0.68, 0.12),
                (0.12, 0.12),
                (0.12, 0.68),
                (0.18, 0.68),
            ]);
        }
        Icon::Trash => {
            line(&[(0.12, 0.24), (0.88, 0.24)]);
            line(&[(0.38, 0.24), (0.38, 0.12), (0.62, 0.12), (0.62, 0.24)]);
            line(&[(0.22, 0.24), (0.28, 0.88), (0.72, 0.88), (0.78, 0.24)]);
        }
    }
}

/// Points along a circle from `from` to `to` degrees (0 = right, clockwise on screen).
fn arc(c: Pos2, r: f32, from: f32, to: f32) -> Vec<Pos2> {
    let n = 20;
    (0..=n)
        .map(|i| {
            let a = (from + (to - from) * i as f32 / n as f32).to_radians();
            c + egui::Vec2::angled(a) * r
        })
        .collect()
}
