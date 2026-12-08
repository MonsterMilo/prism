//! Plugin icons: Prism's icon set (the same prism/icons.txt the in-game menu draws), and a
//! plugin's own PNG (icon=<file>.png in its plugin.properties).

use eframe::egui::{self, pos2, vec2, Color32, Pos2, Rect, Shape};
use std::collections::HashMap;
use std::sync::OnceLock;

use crate::theme;

const SET_TEXT: &str = include_str!("../../../java/core/src/main/resources/prism/icons.txt");

/// Half the box an icon is drawn in, in icons.txt units (as in the in-game menu's Icons.HALF).
const HALF: f32 = 5.6;
/// Line width in icons.txt units (the menu's 1.15 GUI units).
const LINE: f32 = 1.15;

enum Part {
    /// points, closed
    Line(Vec<Pos2>, bool),
    Fill(Vec<Pos2>),
    Ring(Pos2, f32),
    Dot(Pos2, f32),
    /// x, y, w, h, corner radius; filled
    Box([f32; 5], bool),
}

/// Every icon in icons.txt by name, and the names in the file's order.
type Set = (HashMap<String, Vec<Part>>, Vec<String>);

fn set() -> &'static Set {
    static SET: OnceLock<Set> = OnceLock::new();
    SET.get_or_init(|| parse(SET_TEXT).expect("prism/icons.txt"))
}

fn parse(text: &str) -> Result<Set, String> {
    let mut map: HashMap<String, Vec<Part>> = HashMap::new();
    let mut order = Vec::new();
    let mut cur: Option<String> = None;
    for (n, line) in text.lines().enumerate() {
        let trimmed = line.trim();
        if trimmed.is_empty() || trimmed.starts_with('#') {
            continue;
        }
        if !line.starts_with(char::is_whitespace) {
            map.insert(trimmed.to_string(), Vec::new());
            order.push(trimmed.to_string());
            cur = Some(trimmed.to_string());
        } else if let Some(name) = &cur {
            let parts = part(trimmed).map_err(|e| format!("icons.txt line {}: {e}", n + 1))?;
            map.get_mut(name).unwrap().extend(parts);
        }
    }
    Ok((map, order))
}

fn part(line: &str) -> Result<Vec<Part>, String> {
    let (kind, rest) = line.split_once(char::is_whitespace).unwrap_or((line, ""));
    if kind == "path" || kind == "fill" {
        let subs = path(rest)?;
        return Ok(subs
            .into_iter()
            .map(|(pts, closed)| if kind == "fill" { Part::Fill(pts) } else { Part::Line(pts, closed) })
            .collect());
    }
    let a: Vec<f32> = rest
        .split_whitespace()
        .map(|w| w.parse::<f32>().map_err(|_| format!("'{w}' is not a number")))
        .collect::<Result<_, _>>()?;
    let need = |n: usize| if a.len() == n { Ok(()) } else { Err(format!("{kind} takes {n} numbers")) };
    Ok(vec![match kind {
        "circle" => {
            need(3)?;
            Part::Ring(pos2(a[0], a[1]), a[2])
        }
        "dot" => {
            need(3)?;
            Part::Dot(pos2(a[0], a[1]), a[2])
        }
        "rect" | "box" => {
            need(5)?;
            Part::Box([a[0], a[1], a[2], a[3], a[4]], kind == "box")
        }
        "arc" => {
            need(5)?;
            Part::Line(arc(pos2(a[0], a[1]), a[2], a[3], a[4]), false)
        }
        _ => return Err(format!("unknown shape '{kind}'")),
    }])
}

/// SVG path data (absolute M L Q C Z) as polylines: (points, closed) per subpath.
fn path(d: &str) -> Result<Vec<(Vec<Pos2>, bool)>, String> {
    let d = d.replace(',', " ");
    let w: Vec<&str> = d.split_whitespace().collect();
    let num = |i: usize| -> Result<f32, String> {
        w.get(i).ok_or("a number is missing at the end")?.parse::<f32>().map_err(|_| format!("'{}' is not a number", w[i]))
    };
    let mut out = Vec::new();
    let mut pts: Vec<Pos2> = Vec::new();
    let mut cmd = ' ';
    let mut i = 0;
    while i < w.len() {
        let t = w[i];
        if t.len() == 1 && t.chars().next().unwrap().is_ascii_alphabetic() {
            cmd = t.chars().next().unwrap();
            i += 1;
            if cmd == 'Z' {
                if pts.len() > 1 {
                    out.push((std::mem::take(&mut pts), true));
                }
                continue;
            }
        }
        let last = pts.last().copied().unwrap_or(Pos2::ZERO);
        match cmd {
            'M' => {
                if pts.len() > 1 {
                    out.push((std::mem::take(&mut pts), false));
                }
                pts.clear();
                pts.push(pos2(num(i)?, num(i + 1)?));
                i += 2;
                cmd = 'L';
            }
            'L' => {
                pts.push(pos2(num(i)?, num(i + 1)?));
                i += 2;
            }
            'Q' => {
                let (c, e) = (pos2(num(i)?, num(i + 1)?), pos2(num(i + 2)?, num(i + 3)?));
                for k in 1..=12 {
                    let t = k as f32 / 12.0;
                    let u = 1.0 - t;
                    pts.push((last.to_vec2() * u * u + c.to_vec2() * 2.0 * u * t + e.to_vec2() * t * t).to_pos2());
                }
                i += 4;
            }
            'C' => {
                let c1 = pos2(num(i)?, num(i + 1)?);
                let c2 = pos2(num(i + 2)?, num(i + 3)?);
                let e = pos2(num(i + 4)?, num(i + 5)?);
                for k in 1..=16 {
                    let t = k as f32 / 16.0;
                    let u = 1.0 - t;
                    let v = last.to_vec2() * u * u * u
                        + c1.to_vec2() * 3.0 * u * u * t
                        + c2.to_vec2() * 3.0 * u * t * t
                        + e.to_vec2() * t * t * t;
                    pts.push(v.to_pos2());
                }
                i += 6;
            }
            _ => return Err(format!("path: '{t}' (use M L Q C Z)")),
        }
    }
    if pts.len() > 1 {
        out.push((pts, false));
    }
    Ok(out)
}

/// Points along a circle from `from` to `to` degrees (0 = right, clockwise on screen).
fn arc(c: Pos2, r: f32, from: f32, to: f32) -> Vec<Pos2> {
    let n = 24;
    (0..=n)
        .map(|i| {
            let a = (from + (to - from) * i as f32 / n as f32).to_radians();
            c + egui::Vec2::angled(a) * r
        })
        .collect()
}

/// Draws icon `name` from the set in `rect` (the default icon if it isn't in the set).
pub fn paint_named(p: &egui::Painter, rect: Rect, name: &str, color: Color32) {
    let (map, _) = set();
    let Some(parts) = map.get(name).or_else(|| map.get("block")) else {
        return;
    };
    let unit = rect.width().min(rect.height()) / (HALF * 2.0);
    let c = rect.center();
    let at = |q: Pos2| c + q.to_vec2() * unit;
    let stroke = theme::stroke((LINE * unit).max(1.2), color);
    for part in parts {
        match part {
            Part::Line(pts, closed) => {
                let v: Vec<Pos2> = pts.iter().map(|&q| at(q)).collect();
                p.add(if *closed { Shape::closed_line(v, stroke) } else { Shape::line(v, stroke) });
            }
            Part::Fill(pts) => {
                let v: Vec<Pos2> = pts.iter().map(|&q| at(q)).collect();
                p.add(Shape::convex_polygon(v, color, egui::Stroke::NONE));
            }
            Part::Ring(q, r) => {
                p.circle_stroke(at(*q), r * unit, stroke);
            }
            Part::Dot(q, r) => {
                p.circle_filled(at(*q), r * unit, color);
            }
            Part::Box([x, y, w, h, r], filled) => {
                let b = Rect::from_min_size(at(pos2(*x, *y)), vec2(w * unit, h * unit));
                if *filled {
                    p.rect_filled(b, r * unit, color);
                } else {
                    p.rect_stroke(b, r * unit, stroke);
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// a plugin's own picture

/// A plugin's PNG icon: white with the picture's alpha, so it's tinted like the drawn icons.
pub struct Picture {
    /// tells pictures apart (the jar's file name, size and time)
    pub key: String,
    pub size: [usize; 2],
    pub rgba: Vec<u8>,
}

/// Biggest PNG read (bytes, and pixels across), as in the core's PluginManager.
pub const MAX_BYTES: u64 = 256 * 1024;
const MAX_PIXELS: u32 = 512;

/// Decodes a PNG icon into a [`Picture`]. None if it isn't a PNG Prism takes.
pub fn decode(key: String, bytes: &[u8]) -> Option<Picture> {
    let mut dec = png::Decoder::new(std::io::Cursor::new(bytes));
    dec.set_transformations(png::Transformations::EXPAND | png::Transformations::STRIP_16);
    let mut reader = dec.read_info().ok()?;
    let info = reader.info();
    if info.width > MAX_PIXELS || info.height > MAX_PIXELS {
        return None;
    }
    let mut buf = vec![0; reader.output_buffer_size()?];
    let frame = reader.next_frame(&mut buf).ok()?;
    let (w, h) = (frame.width as usize, frame.height as usize);
    let channels = frame.color_type.samples();
    let alpha: Vec<u8> = (0..w * h)
        .map(|i| {
            let px = &buf[i * channels..(i + 1) * channels];
            match frame.color_type {
                png::ColorType::Rgba | png::ColorType::GrayscaleAlpha => px[channels - 1],
                _ => 255,
            }
        })
        .collect();
    let rgba = alpha.iter().flat_map(|&a| [255, 255, 255, a]).collect();
    Some(Picture { key, size: [w, h], rgba })
}

/// Draws a picture's texture in `rect`, kept square-ish like the drawn icons, tinted `color`.
pub fn paint_picture(p: &egui::Painter, rect: Rect, tex: &egui::TextureHandle, color: Color32) {
    let [w, h] = tex.size();
    // drawn icons reach about 4.8 of their 5.6 half-box
    let side = rect.width().min(rect.height()) * 4.8 / HALF;
    let k = side / w.max(h) as f32;
    let r = Rect::from_center_size(rect.center(), vec2(w as f32 * k, h as f32 * k));
    p.image(tex.id(), r, Rect::from_min_max(pos2(0.0, 0.0), pos2(1.0, 1.0)), color);
}

/// Texture options for pictures: mipmaps, so a big PNG stays smooth at sidebar size.
pub fn picture_options() -> egui::TextureOptions {
    egui::TextureOptions { mipmap_mode: Some(egui::TextureFilter::Linear), ..egui::TextureOptions::LINEAR }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_whole_set_parses() {
        let (map, order) = parse(SET_TEXT).unwrap();
        assert!(order.len() >= 40);
        assert!(map.contains_key("block"));
        for name in &order {
            assert!(!map[name].is_empty(), "{name} draws nothing");
        }
    }
}
