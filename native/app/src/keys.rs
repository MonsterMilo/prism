//! Key bindings use LWJGL 2 key codes (what Minecraft 1.8.9 and Prism's KeyEvent use).

use eframe::egui::Key;

/// (LWJGL code, name)
const NAMES: &[(u32, &str)] = &[
    (1, "Escape"), (2, "1"), (3, "2"), (4, "3"), (5, "4"), (6, "5"), (7, "6"), (8, "7"), (9, "8"),
    (10, "9"), (11, "0"), (12, "-"), (13, "="), (14, "Backspace"), (15, "Tab"), (16, "Q"), (17, "W"),
    (18, "E"), (19, "R"), (20, "T"), (21, "Y"), (22, "U"), (23, "I"), (24, "O"), (25, "P"), (26, "["),
    (27, "]"), (28, "Enter"), (29, "Left Ctrl"), (30, "A"), (31, "S"), (32, "D"), (33, "F"), (34, "G"),
    (35, "H"), (36, "J"), (37, "K"), (38, "L"), (39, ";"), (40, "'"), (41, "`"), (42, "Left Shift"),
    (43, "\\"), (44, "Z"), (45, "X"), (46, "C"), (47, "V"), (48, "B"), (49, "N"), (50, "M"), (51, ","),
    (52, "."), (53, "/"), (54, "Right Shift"), (55, "Numpad *"), (56, "Left Alt"), (57, "Space"),
    (58, "Caps Lock"), (59, "F1"), (60, "F2"), (61, "F3"), (62, "F4"), (63, "F5"), (64, "F6"),
    (65, "F7"), (66, "F8"), (67, "F9"), (68, "F10"), (69, "Num Lock"), (70, "Scroll Lock"),
    (71, "Numpad 7"), (72, "Numpad 8"), (73, "Numpad 9"), (74, "Numpad -"), (75, "Numpad 4"),
    (76, "Numpad 5"), (77, "Numpad 6"), (78, "Numpad +"), (79, "Numpad 1"), (80, "Numpad 2"),
    (81, "Numpad 3"), (82, "Numpad 0"), (83, "Numpad ."), (87, "F11"), (88, "F12"),
    (156, "Numpad Enter"), (157, "Right Ctrl"), (181, "Numpad /"), (184, "Right Alt"), (197, "Pause"),
    (199, "Home"), (200, "Up"), (201, "Page Up"), (203, "Left"), (205, "Right"), (207, "End"),
    (208, "Down"), (209, "Page Down"), (210, "Insert"), (211, "Delete"),
];

pub fn name(code: u32) -> String {
    if code == 0 {
        return "None".into();
    }
    NAMES
        .iter()
        .find(|(c, _)| *c == code)
        .map(|(_, n)| n.to_string())
        .unwrap_or_else(|| format!("Key {code}"))
}

/// egui key -> LWJGL code.
pub fn from_egui(key: Key) -> Option<u32> {
    use Key::*;
    let letters = [
        (A, 30), (B, 48), (C, 46), (D, 32), (E, 18), (F, 33), (G, 34), (H, 35), (I, 23), (J, 36),
        (K, 37), (L, 38), (M, 50), (N, 49), (O, 24), (P, 25), (Q, 16), (R, 19), (S, 31), (T, 20),
        (U, 22), (V, 47), (W, 17), (X, 45), (Y, 21), (Z, 44),
    ];
    if let Some((_, c)) = letters.iter().find(|(k, _)| *k == key) {
        return Some(*c);
    }
    Some(match key {
        Num1 => 2, Num2 => 3, Num3 => 4, Num4 => 5, Num5 => 6, Num6 => 7, Num7 => 8, Num8 => 9,
        Num9 => 10, Num0 => 11, Minus => 12, Equals | Plus => 13, Backspace => 14, Tab => 15,
        OpenBracket => 26, CloseBracket => 27, Enter => 28, Semicolon | Colon => 39, Quote => 40,
        Backtick => 41, Backslash | Pipe => 43, Comma => 51, Period => 52, Slash | Questionmark => 53,
        Space => 57, F1 => 59, F2 => 60, F3 => 61, F4 => 62, F5 => 63, F6 => 64, F7 => 65, F8 => 66,
        F9 => 67, F10 => 68, F11 => 87, F12 => 88, Home => 199, ArrowUp => 200, PageUp => 201,
        ArrowLeft => 203, ArrowRight => 205, End => 207, ArrowDown => 208, PageDown => 209,
        Insert => 210, Delete => 211, Escape => 1,
        _ => return None,
    })
}

/// Shift, Ctrl and Alt aren't egui keys: read them from Windows, telling left from right. Only
/// asked while the app's window has focus and a key setting waits for a key; GetKeyState only sees
/// keys typed into this app.
#[cfg(windows)]
pub fn modifier_down() -> Option<u32> {
    use windows_sys::Win32::UI::Input::KeyboardAndMouse::GetKeyState;
    // (virtual key, LWJGL code)
    const MODS: [(i32, u32); 6] = [
        (0xA0, 42), (0xA1, 54), (0xA2, 29), (0xA3, 157), (0xA4, 56), (0xA5, 184),
    ];
    MODS.iter()
        .find(|(vk, _)| unsafe { GetKeyState(*vk) } as u16 & 0x8000 != 0)
        .map(|(_, c)| *c)
}

#[cfg(not(windows))]
pub fn modifier_down() -> Option<u32> {
    None
}
