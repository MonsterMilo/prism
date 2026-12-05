//! The app's look: the same colour themes as the in-game menu (Frost, Classic, Neon, Midnight, Cozy,
//! Mono, from prism.core.menu.Theme), Inter, and egui's own widgets styled to match. The app follows
//! the menu's Theme setting.

use eframe::egui::{self, Color32, FontFamily, FontId, Rounding, Shadow, Stroke, TextStyle};

/// A colour palette. Same names and meanings as the menu's Theme.java.
#[derive(Clone, Copy, PartialEq)]
pub struct Theme {
    pub name: &'static str,
    pub light: bool,
    pub window: Color32,
    pub sidebar: Color32,
    pub border: Color32,
    pub card: Color32,
    pub card_border: Color32,
    pub row_hover: Color32,
    pub text: Color32,
    pub muted: Color32,
    pub faint: Color32,
    pub section: Color32,
    pub accent: Color32,
    pub accent_text: Color32,
    pub accent_hover: Color32,
    pub track: Color32,
    pub knob: Color32,
    pub knob_off: Color32,
    pub ctrl: Color32,
    pub ctrl_border: Color32,
    pub ctrl_hover: Color32,
    pub nav_active: Color32,
    pub nav_active_text: Color32,
    pub nav_active_border: Color32,
    pub nav_hover: Color32,
    pub nav_text: Color32,
    pub shadow: Color32,
    pub glow: Color32,
    pub good: Color32,
    pub bad: Color32,
    /// a thin gradient along the top of the window
    pub top_line: Option<[Color32; 3]>,
    /// logo colours (top, left, bottom, right)
    pub gem: Option<[Color32; 4]>,
}

/// An ARGB colour as the menu writes it.
///
/// Premultiplied in gamma space, like the menu's GL blending (egui's own `from_rgba_unmultiplied`
/// premultiplies in linear space, which makes faint colours far stronger than the menu's).
fn c(argb: u32) -> Color32 {
    let [a, r, g, b] = argb.to_be_bytes();
    let m = |x: u8| ((x as u32 * a as u32 + 127) / 255) as u8;
    Color32::from_rgba_premultiplied(m(r), m(g), m(b), a)
}

fn base(name: &'static str, light: bool) -> Theme {
    let z = Color32::TRANSPARENT;
    Theme {
        name,
        light,
        window: z,
        sidebar: z,
        border: z,
        card: z,
        card_border: z,
        row_hover: z,
        text: z,
        muted: z,
        faint: z,
        section: z,
        accent: z,
        accent_text: z,
        accent_hover: z,
        track: z,
        knob: z,
        knob_off: z,
        ctrl: z,
        ctrl_border: z,
        ctrl_hover: z,
        nav_active: z,
        nav_active_text: z,
        nav_active_border: z,
        nav_hover: z,
        nav_text: z,
        shadow: z,
        glow: z,
        good: c(0xFF3DBE6E),
        bad: c(0xFFE5484D),
        top_line: None,
        gem: None,
    }
}

#[cfg(test)]
const NAMES: [&str; 6] = ["Frost", "Classic", "Neon", "Midnight", "Cozy", "Mono"];

impl Theme {
    /// The theme with this name (any case); Classic (the default) if there's none.
    pub fn named(name: &str) -> Theme {
        match name.to_ascii_lowercase().as_str() {
            "frost" => frost(),
            "neon" => neon(),
            "midnight" => midnight(),
            "cozy" => cozy(),
            "mono" => mono(),
            _ => classic(),
        }
    }

    /// The logo's corner colours.
    pub fn gem(&self) -> [Color32; 4] {
        self.gem.unwrap_or([self.accent; 4])
    }

    /// Fully opaque window colour (what popups and the backdrop are painted with).
    pub fn solid_window(&self) -> Color32 {
        let w = self.window;
        let u = |x: u8| if w.a() == 0 { 0 } else { (x as u32 * 255 / w.a() as u32).min(255) as u8 };
        Color32::from_rgb(u(w.r()), u(w.g()), u(w.b()))
    }

    /// Soft shadow under cards and active items (none on dark themes without one).
    pub fn soft_shadow(&self, strength: f32) -> Shadow {
        if self.shadow == Color32::TRANSPARENT {
            return Shadow::NONE;
        }
        let k = if self.light { 1.0 } else { 0.6 };
        Shadow {
            offset: egui::vec2(0.0, 4.0 * strength),
            blur: 18.0 * strength,
            spread: 0.0,
            color: self.shadow.gamma_multiply(k * strength.min(1.0)),
        }
    }
}

fn frost() -> Theme {
    let mut t = base("Frost", true);
    t.window = c(0xC7F6F8FC);
    t.sidebar = c(0x59FFFFFF);
    t.border = c(0xB3FFFFFF);
    t.card = c(0xBFFFFFFF);
    t.card_border = c(0xE6FFFFFF);
    t.row_hover = c(0x0D0F1A2A);
    t.text = c(0xFF0F1A2A);
    t.muted = c(0xFF56637A);
    t.faint = c(0xFF7D889A);
    t.section = c(0xFF56637A);
    t.accent = c(0xFF2F6BFF);
    t.accent_text = c(0xFFFFFFFF);
    t.accent_hover = c(0xFF4C80FF);
    t.track = c(0x260F1A2A);
    t.knob = c(0xFFFFFFFF);
    t.knob_off = c(0xFFFFFFFF);
    t.ctrl = c(0x120F1A2A);
    t.ctrl_border = c(0x0F0F1A2A);
    t.ctrl_hover = c(0x1F0F1A2A);
    t.nav_active = c(0xFFFFFFFF);
    t.nav_active_text = c(0xFF0F1A2A);
    t.nav_hover = c(0x66FFFFFF);
    t.nav_text = c(0xFF3E4A5C);
    t.shadow = c(0x2E14284F);
    t
}

fn classic() -> Theme {
    let mut t = base("Classic", false);
    t.window = c(0xEB17141F);
    t.sidebar = c(0x8C0D0B13);
    t.border = c(0x332B2738);
    t.card = c(0xD9221E2D);
    t.row_hover = c(0x0FFFFFFF);
    t.text = c(0xFFEDEAF5);
    t.muted = c(0xFF9A94A8);
    t.faint = c(0xFF6A647A);
    t.section = c(0xFFB37DFF);
    t.accent = c(0xFFB37DFF);
    t.accent_text = c(0xFF1A1426);
    t.accent_hover = c(0xFFC293FF);
    t.track = c(0xFF3A3548);
    t.knob = c(0xFFFFFFFF);
    t.knob_off = c(0xFFD8D3E3);
    t.ctrl = c(0xFF16131E);
    t.ctrl_border = c(0xFF3A3548);
    t.ctrl_hover = c(0xFF2A2538);
    t.nav_active = c(0xFF3B2D57);
    t.nav_active_text = c(0xFFFFFFFF);
    t.nav_hover = c(0x14FFFFFF);
    t.nav_text = c(0xFFCFCADB);
    t.shadow = c(0x59000000);
    t.top_line = Some([c(0xFFFF7AD9), c(0xFF9B6BFF), c(0xFF4FD1FF)]);
    t.gem = Some([c(0xFF9B6BFF), c(0xFFFF7AD9), c(0xFF9B6BFF), c(0xFF4FD1FF)]);
    t
}

fn neon() -> Theme {
    let mut t = base("Neon", false);
    t.window = c(0xE608061A);
    t.sidebar = c(0x0FFF3DCB);
    t.border = c(0xFF22E4FF);
    t.card = c(0x0F22E4FF);
    t.card_border = c(0x4D22E4FF);
    t.row_hover = c(0x1422E4FF);
    t.text = c(0xFFE8F9FF);
    t.muted = c(0xFF84A8B9);
    t.faint = c(0xFF56717F);
    t.section = c(0xFFFF3DCB);
    t.accent = c(0xFF22E4FF);
    t.accent_text = c(0xFF04020E);
    t.accent_hover = c(0xFF6BEFFF);
    t.track = c(0xFF1C2A3A);
    t.knob = c(0xFFE8F9FF);
    t.knob_off = c(0xFF5B7384);
    t.ctrl = c(0xFF05030F);
    t.ctrl_border = c(0x6622E4FF);
    t.ctrl_hover = c(0xFF0C1626);
    t.nav_active = c(0x1F22E4FF);
    t.nav_active_text = c(0xFF22E4FF);
    t.nav_active_border = c(0xFF22E4FF);
    t.nav_hover = c(0x0F22E4FF);
    t.nav_text = c(0xFF9EC3D3);
    t.glow = c(0xFF22E4FF);
    t.gem = Some([c(0xFFFF3DCB), c(0xFF22E4FF), c(0xFFFF3DCB), c(0xFF22E4FF)]);
    t
}

fn midnight() -> Theme {
    let mut t = base("Midnight", false);
    t.window = c(0xEB0E1322);
    t.sidebar = c(0x800A0E1A);
    t.border = c(0x73D8B46A);
    t.card = c(0xD9121829);
    t.card_border = c(0x2ED8B46A);
    t.row_hover = c(0x0FD8B46A);
    t.text = c(0xFFEDE7DA);
    t.muted = c(0xFF9AA0B2);
    t.faint = c(0xFF656B7E);
    t.section = c(0xFFD8B46A);
    t.accent = c(0xFFD8B46A);
    t.accent_text = c(0xFF141008);
    t.accent_hover = c(0xFFE6C788);
    t.track = c(0xFF262E44);
    t.knob = c(0xFF0E1322);
    t.knob_off = c(0xFF9AA0B2);
    t.ctrl = c(0xFF0A0E1A);
    t.ctrl_border = c(0x40D8B46A);
    t.ctrl_hover = c(0xFF161D30);
    t.nav_active = c(0x1FD8B46A);
    t.nav_active_text = c(0xFFD8B46A);
    t.nav_active_border = c(0x66D8B46A);
    t.nav_hover = c(0x0FD8B46A);
    t.nav_text = c(0xFFC7C2B6);
    t.shadow = c(0x66000000);
    t
}

fn cozy() -> Theme {
    let mut t = base("Cozy", true);
    t.window = c(0xF2FFF7EC);
    t.sidebar = c(0xCCFBEBD8);
    t.card = c(0xFFFFFFFF);
    t.row_hover = c(0x0F8C5A3C);
    t.text = c(0xFF4A3328);
    t.muted = c(0xFF8A6E60);
    t.faint = c(0xFFAA9083);
    t.section = c(0xFFB5603A);
    t.accent = c(0xFFF08A5D);
    t.accent_text = c(0xFFFFFFFF);
    t.accent_hover = c(0xFFF49E78);
    t.track = c(0xFFEBDCCB);
    t.knob = c(0xFFFFFFFF);
    t.knob_off = c(0xFFFFFFFF);
    t.ctrl = c(0xFFFBEBD8);
    t.ctrl_hover = c(0xFFF5DEC6);
    t.nav_active = c(0xFFFFFFFF);
    t.nav_active_text = c(0xFF4A3328);
    t.nav_hover = c(0x80FFFFFF);
    t.nav_text = c(0xFF6E5244);
    t.shadow = c(0x338C5A3C);
    t
}

fn mono() -> Theme {
    let mut t = base("Mono", true);
    t.window = c(0xF7FFFFFF);
    t.sidebar = c(0xFFFFFFFF);
    t.border = c(0xFF111111);
    t.card = c(0xFFF2F2F2);
    t.row_hover = c(0x0F000000);
    t.text = c(0xFF111111);
    t.muted = c(0xFF5E5E5E);
    t.faint = c(0xFF8E8E8E);
    t.section = c(0xFF111111);
    t.accent = c(0xFFFF3B30);
    t.accent_text = c(0xFFFFFFFF);
    t.accent_hover = c(0xFFFF5A50);
    t.track = c(0xFFD4D4D4);
    t.knob = c(0xFFFFFFFF);
    t.knob_off = c(0xFFFFFFFF);
    t.ctrl = c(0xFFFFFFFF);
    t.ctrl_border = c(0xFF111111);
    t.ctrl_hover = c(0xFFF0F0F0);
    t.nav_active = c(0xFF111111);
    t.nav_active_text = c(0xFFFFFFFF);
    t.nav_hover = c(0xFFF0F0F0);
    t.nav_text = c(0xFF111111);
    t.shadow = c(0x40000000);
    t.gem = Some([c(0xFF111111); 4]);
    t
}

/// The font family for headings and anything bold.
pub fn semibold() -> FontFamily {
    FontFamily::Name("semibold".into())
}

/// Inter (the menu's font): Medium for text, SemiBold for headings.
pub fn install_fonts(ctx: &egui::Context) {
    let mut fonts = egui::FontDefinitions::default();
    let medium =
        include_bytes!("../../../java/core/src/main/resources/prism/fonts/Inter-Medium.ttf");
    let semi =
        include_bytes!("../../../java/core/src/main/resources/prism/fonts/Inter-SemiBold.ttf");
    fonts
        .font_data
        .insert("inter-medium".into(), egui::FontData::from_static(medium));
    fonts
        .font_data
        .insert("inter-semibold".into(), egui::FontData::from_static(semi));
    let fallback = fonts
        .families
        .get(&FontFamily::Proportional)
        .cloned()
        .unwrap_or_default();
    let mut fallback = fallback;
    // Hypixel's star symbols (✫✪⚝⋆) in stats: from the system's symbol font, which Inter lacks
    let windir = std::env::var("WINDIR").unwrap_or_else(|_| "C:\\Windows".into());
    for path in [
        format!("{windir}\\Fonts\\seguisym.ttf"),
        "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf".to_string(),
    ] {
        if let Ok(bytes) = std::fs::read(&path) {
            fonts.font_data.insert("symbols".into(), egui::FontData::from_owned(bytes));
            fallback.push("symbols".into());
            break;
        }
    }
    let mut body = vec!["inter-medium".to_string()];
    body.extend(fallback.iter().cloned());
    let mut bold = vec!["inter-semibold".to_string(), "inter-medium".to_string()];
    bold.extend(fallback);
    fonts.families.insert(FontFamily::Proportional, body);
    fonts.families.insert(semibold(), bold);
    ctx.set_fonts(fonts);
}

const THEME_ID: &str = "prism-theme";

/// The theme being drawn with.
pub fn current(ctx: &egui::Context) -> Theme {
    ctx.data(|d| d.get_temp::<Theme>(egui::Id::new(THEME_ID)))
        .unwrap_or_else(frost)
}

/// Makes `t` the theme, styling egui's own widgets (text fields, menus, tooltips, scroll bars).
pub fn apply(ctx: &egui::Context, t: &Theme) {
    ctx.data_mut(|d| d.insert_temp(egui::Id::new(THEME_ID), *t));
    let mut v = if t.light {
        egui::Visuals::light()
    } else {
        egui::Visuals::dark()
    };
    v.override_text_color = Some(t.text);
    v.panel_fill = Color32::TRANSPARENT;
    let popup = if t.light {
        Color32::WHITE
    } else {
        lift(t.solid_window(), 0.06)
    };
    v.window_fill = popup;
    v.window_stroke = stroke(
        1.0,
        if t.light {
            Color32::from_black_alpha(18)
        } else {
            t.ctrl_border
        },
    );
    v.window_rounding = Rounding::same(12.0);
    v.window_shadow = Shadow {
        offset: egui::vec2(0.0, 8.0),
        blur: 28.0,
        spread: 0.0,
        color: Color32::from_black_alpha(if t.light { 40 } else { 120 }),
    };
    v.popup_shadow = v.window_shadow;
    v.menu_rounding = Rounding::same(10.0);
    v.extreme_bg_color = t.ctrl;
    v.faint_bg_color = t.row_hover;
    v.code_bg_color = t.ctrl;
    v.hyperlink_color = t.accent;
    v.selection.bg_fill = t.accent.gamma_multiply(0.35);
    v.selection.stroke = stroke(1.5, t.accent);
    v.text_cursor.stroke = stroke(2.0, t.accent);
    v.warn_fg_color = Color32::from_rgb(0xE8, 0xA3, 0x3D);
    v.error_fg_color = t.bad;
    let r = Rounding::same(8.0);
    let w = &mut v.widgets;
    w.noninteractive.bg_fill = Color32::TRANSPARENT;
    // also what a disabled part of the window fades towards: egui hides it all when this is
    // transparent, so greyed-out settings fade towards the card instead
    w.noninteractive.weak_bg_fill = t.card.to_opaque();
    w.noninteractive.bg_stroke = stroke(1.0, t.track.gamma_multiply(0.7));
    w.noninteractive.fg_stroke = stroke(1.0, t.text);
    w.noninteractive.rounding = r;
    for (s, fill) in [
        (&mut w.inactive, t.ctrl),
        (&mut w.hovered, t.ctrl_hover),
        (&mut w.active, t.ctrl_hover),
        (&mut w.open, t.ctrl_hover),
    ] {
        s.bg_fill = fill;
        s.weak_bg_fill = fill;
        s.bg_stroke = stroke(1.0, t.ctrl_border);
        s.fg_stroke = stroke(1.0, t.text);
        s.rounding = r;
        s.expansion = 0.0;
    }
    w.hovered.bg_stroke = stroke(1.0, t.ctrl_border.gamma_multiply(1.6));
    v.interact_cursor = Some(egui::CursorIcon::PointingHand);
    ctx.set_visuals(v);

    let mut s = (*ctx.style()).clone();
    s.text_styles = [
        (TextStyle::Heading, FontId::new(24.0, semibold())),
        (TextStyle::Body, FontId::new(14.0, FontFamily::Proportional)),
        (
            TextStyle::Button,
            FontId::new(14.0, FontFamily::Proportional),
        ),
        (
            TextStyle::Small,
            FontId::new(12.5, FontFamily::Proportional),
        ),
        (
            TextStyle::Monospace,
            FontId::new(12.5, FontFamily::Monospace),
        ),
    ]
    .into();
    s.spacing.item_spacing = egui::vec2(8.0, 6.0);
    s.spacing.button_padding = egui::vec2(12.0, 6.0);
    s.spacing.interact_size.y = 26.0;
    s.spacing.menu_margin = egui::Margin::same(6.0);
    s.spacing.scroll = egui::style::ScrollStyle {
        bar_width: 8.0,
        floating_width: 3.0,
        floating_allocated_width: 0.0,
        ..egui::style::ScrollStyle::floating()
    };
    s.interaction.selectable_labels = false;
    s.animation_time = 0.14;
    ctx.set_style(s);
    // the window's title bar follows (light or dark)
    ctx.send_viewport_cmd(egui::ViewportCommand::SetTheme(if t.light {
        egui::SystemTheme::Light
    } else {
        egui::SystemTheme::Dark
    }));
}

/// A line of this width and colour.
pub fn stroke(width: f32, color: Color32) -> Stroke {
    Stroke { width, color }
}

/// `c` moved towards white by `k` (0..1).
pub fn lift(c: Color32, k: f32) -> Color32 {
    mix(c, Color32::WHITE, k)
}

/// Between `a` and `b` (alpha too).
pub fn mix(a: Color32, b: Color32, t: f32) -> Color32 {
    let l = |x: u8, y: u8| (x as f32 + (y as f32 - x as f32) * t).round() as u8;
    Color32::from_rgba_premultiplied(
        l(a.r(), b.r()),
        l(a.g(), b.g()),
        l(a.b(), b.b()),
        l(a.a(), b.a()),
    )
}

/// The window icon: the gem, in Frost blue.
pub fn icon() -> egui::IconData {
    const N: usize = 64;
    let mut rgba = vec![0u8; N * N * 4];
    let (cx, h) = (N as f32 / 2.0, N as f32 * 0.42);
    for y in 0..N {
        for x in 0..N {
            // distance inside the diamond's edge, in pixels, for a soft edge
            let d = h - ((x as f32 + 0.5 - cx).abs() + (y as f32 + 0.5 - cx).abs());
            let a = (d / std::f32::consts::SQRT_2 + 0.5).clamp(0.0, 1.0);
            let i = (y * N + x) * 4;
            rgba[i..i + 4].copy_from_slice(&[0x2F, 0x6B, 0xFF, (a * 255.0) as u8]);
        }
    }
    egui::IconData {
        rgba,
        width: N as u32,
        height: N as u32,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn every_menu_theme_is_here() {
        for n in NAMES {
            assert_eq!(Theme::named(n).name, n);
            assert_eq!(Theme::named(&n.to_uppercase()).name, n);
        }
        assert_eq!(Theme::named("nope").name, "Classic");
    }

    #[test]
    fn menu_colours_are_read_as_argb() {
        let f = Theme::named("Frost");
        assert_eq!(f.accent, Color32::from_rgb(0x2F, 0x6B, 0xFF));
        assert_eq!(f.card.a(), 0xBF);
    }

    #[test]
    fn icon_is_a_gem() {
        let i = icon();
        let px = |x: usize, y: usize| i.rgba[(y * 64 + x) * 4 + 3];
        assert_eq!(px(32, 32), 255);
        assert_eq!(px(1, 1), 0);
    }
}
