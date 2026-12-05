//! The dashboard's paper: a warm black board, torn scraps of newsprint and ochre with print
//! grain, and the dusk horizon across the top that says whether a tablet is streaming. Rendered
//! as pixels once per window size and state, then reused; text and buttons go on top with GDI.
//! Colours match client/app/src/main/java/com/xdisplay/Ui.kt.

pub type Rgb = (u8, u8, u8);

pub const BOARD: Rgb = (27, 21, 18);
pub const NEWSPRINT: Rgb = (220, 207, 184);
pub const OCHRE: Rgb = (239, 190, 44);
pub const INK: Rgb = (35, 25, 21);
pub const INK_FADED: Rgb = (94, 78, 64);
pub const RUST: Rgb = (142, 52, 18);
pub const FIBRE: Rgb = (246, 239, 224);
pub const ON_BOARD: Rgb = (234, 223, 202);
pub const ON_BOARD_MUTED: Rgb = (166, 152, 130);
pub const SKY_TOP: Rgb = (12, 17, 32);

const SKY_LIT: [Rgb; 7] = [SKY_TOP, (36, 72, 122), (84, 128, 184), (150, 146, 178), (222, 140, 92), (232, 96, 44), (40, 24, 20)];
const SKY_NIGHT: [Rgb; 7] = [SKY_TOP, (16, 28, 52), (28, 46, 80), (44, 54, 86), (70, 52, 60), (120, 52, 30), (30, 20, 17)];
const SKY_STOPS: [f32; 7] = [0.0, 0.22, 0.46, 0.64, 0.80, 0.88, 1.0];

/// A scrap of paper pasted on the board.
#[derive(Clone, Copy, PartialEq, Eq, Hash, Debug)]
pub struct Scrap {
    pub left: i32,
    pub top: i32,
    pub right: i32,
    pub bottom: i32,
    pub color: Rgb,
    pub seed: u32,
    /// How deep the torn edge bites, in pixels.
    pub tear: i32,
}

fn hash(mut x: u32) -> u32 {
    x ^= x >> 16;
    x = x.wrapping_mul(0x7feb_352d);
    x ^= x >> 15;
    x = x.wrapping_mul(0x846c_a68b);
    x ^ (x >> 16)
}

fn rand01(seed: u32, i: u32) -> f32 {
    (hash(seed.wrapping_mul(0x9e37_79b9) ^ i) & 0xFFFF) as f32 / 65535.0
}

/// How far the torn edge bites in at each step along an edge of `len` pixels.
fn bites(seed: u32, len: i32, tear: i32) -> Vec<f32> {
    let step = (tear as f32 * 2.2).max(3.0);
    let n = (len as f32 / step).ceil() as u32 + 2;
    (0..n)
        .map(|i| {
            let big = if rand01(seed ^ 0xb17e, i) < 0.12 { 1.6 } else { 1.0 };
            tear as f32 * (0.15 + 0.85 * rand01(seed, i)) * big
        })
        .collect()
}

/// The bite at `pos` along an edge, interpolated between steps.
fn bite_at(b: &[f32], pos: i32, tear: i32) -> f32 {
    let step = (tear as f32 * 2.2).max(3.0);
    let f = pos.max(0) as f32 / step;
    let i = (f as usize).min(b.len() - 2);
    let t = f - i as f32;
    b[i] + (b[i + 1] - b[i]) * t
}

/// The outline of `s` as a polygon (for GDI shapes drawn over the paper, like buttons).
pub fn torn_polygon(s: &Scrap) -> Vec<(i32, i32)> {
    let (w, h) = (s.right - s.left, s.bottom - s.top);
    let (top, right, bottom, left) = edges(s);
    let step = ((s.tear as f32 * 2.2).max(3.0)) as i32;
    let mut pts = Vec::new();
    let mut x = 0;
    while x < w { pts.push((s.left + x, s.top + bite_at(&top, x, s.tear) as i32)); x += step; }
    let mut y = 0;
    while y < h { pts.push((s.right - bite_at(&right, y, s.tear) as i32, s.top + y)); y += step; }
    let mut x = w;
    while x > 0 { pts.push((s.left + x, s.bottom - bite_at(&bottom, x, s.tear) as i32)); x -= step; }
    let mut y = h;
    while y > 0 { pts.push((s.left + bite_at(&left, y, s.tear) as i32, s.top + y)); y -= step; }
    pts
}

fn edges(s: &Scrap) -> (Vec<f32>, Vec<f32>, Vec<f32>, Vec<f32>) {
    let (w, h) = (s.right - s.left, s.bottom - s.top);
    (bites(s.seed, w, s.tear), bites(s.seed ^ 0x51, h, s.tear), bites(s.seed ^ 0xa2, w, s.tear), bites(s.seed ^ 0xf3, h, s.tear))
}

fn mix(a: Rgb, b: Rgb, t: f32) -> Rgb {
    let m = |x: u8, y: u8| (x as f32 + (y as f32 - x as f32) * t).round().clamp(0.0, 255.0) as u8;
    (m(a.0, b.0), m(a.1, b.1), m(a.2, b.2))
}

fn shade(c: Rgb, d: i32) -> Rgb {
    let f = |x: u8| (x as i32 + d).clamp(0, 255) as u8;
    (f(c.0), f(c.1), f(c.2))
}

/// The sky colour `t` (0 top .. 1 bottom) of the way down, `lit` 0 = night, 1 = dusk.
pub fn sky(t: f32, lit: f32) -> Rgb {
    let t = t.clamp(0.0, 1.0);
    let mut i = 0;
    while i + 2 < SKY_STOPS.len() && t > SKY_STOPS[i + 1] {
        i += 1;
    }
    let u = (t - SKY_STOPS[i]) / (SKY_STOPS[i + 1] - SKY_STOPS[i]);
    let lit_c = mix(SKY_LIT[i], SKY_LIT[i + 1], u);
    let night_c = mix(SKY_NIGHT[i], SKY_NIGHT[i + 1], u);
    mix(night_c, lit_c, lit.clamp(0.0, 1.0))
}

/// Print grain: a few dark and light specks, the same for every redraw.
fn grain(c: Rgb, x: i32, y: i32) -> Rgb {
    let r = hash((x as u32).wrapping_mul(73_856_093) ^ (y as u32).wrapping_mul(19_349_663));
    match r & 0xFF {
        0..=40 => shade(c, -((r >> 8 & 0xF) as i32) - 4),
        41..=60 => shade(c, ((r >> 8 & 0x7) as i32) + 3),
        _ => c,
    }
}

/// Paper mottling: soft, low-frequency unevenness in the fill.
fn mottle(c: Rgb, x: i32, y: i32, seed: u32) -> Rgb {
    let cell = |cx: i32, cy: i32| rand01(seed, (cx as u32).wrapping_mul(7919) ^ (cy as u32).wrapping_mul(104_729)) - 0.5;
    let (gx, gy) = (x as f32 / 23.0, y as f32 / 23.0);
    let (ix, iy) = (gx.floor() as i32, gy.floor() as i32);
    let (fx, fy) = (gx - ix as f32, gy - iy as f32);
    let top = cell(ix, iy) + (cell(ix + 1, iy) - cell(ix, iy)) * fx;
    let bot = cell(ix, iy + 1) + (cell(ix + 1, iy + 1) - cell(ix, iy + 1)) * fx;
    shade(c, ((top + (bot - top) * fy) * 9.0) as i32)
}

/// Renders the board, the horizon (`header_h` pixels tall, `lit` 0..1) and `scraps` into
/// top-down BGRA pixels for a `w` x `h` window.
pub fn render(w: i32, h: i32, header_h: i32, lit: f32, scraps: &[Scrap]) -> Vec<u32> {
    let mut px = vec![0u32; (w.max(0) * h.max(0)) as usize];
    let put = |px: &mut Vec<u32>, x: i32, y: i32, c: Rgb| {
        px[(y * w + x) as usize] = (c.2 as u32) | ((c.1 as u32) << 8) | ((c.0 as u32) << 16) | 0xFF00_0000;
    };

    // Board, with the horizon strip across the top (torn along its bottom edge).
    let horizon = bites(41, w, 7);
    for y in 0..h {
        for x in 0..w {
            let edge = header_h as f32 - bite_at(&horizon, x, 7);
            let c = if (y as f32) < edge {
                let c = sky(y as f32 / header_h as f32, lit);
                if (y as f32) > edge - 1.5 { mix(c, FIBRE, 0.55) } else { c }
            } else {
                BOARD
            };
            put(&mut px, x, y, grain(c, x, y));
        }
    }

    for s in scraps {
        let (top, right, bottom, left) = edges(s);
        let inside = |x: i32, y: i32| -> Option<f32> {
            if x < s.left || x >= s.right || y < s.top || y >= s.bottom {
                return None;
            }
            let (lx, ly) = (x - s.left, y - s.top);
            let d = [
                (y - s.top) as f32 - bite_at(&top, lx, s.tear),
                (s.right - 1 - x) as f32 - bite_at(&right, ly, s.tear),
                (s.bottom - 1 - y) as f32 - bite_at(&bottom, lx, s.tear),
                (x - s.left) as f32 - bite_at(&left, ly, s.tear),
            ];
            let m = d.iter().cloned().fold(f32::MAX, f32::min);
            (m >= 0.0).then_some(m)
        };
        // Shadow first: the scrap shifted down and right, darkening the board under it.
        let (sx, sy) = (2, 3);
        for y in (s.top + sy).max(0)..(s.bottom + sy).min(h) {
            for x in (s.left + sx).max(0)..(s.right + sx).min(w) {
                if inside(x - sx, y - sy).is_some() && inside(x, y).is_none() {
                    let i = (y * w + x) as usize;
                    let p = px[i];
                    let dim = |v: u32| (v as f32 * 0.55) as u32;
                    px[i] = 0xFF00_0000 | dim(p & 0xFF) | (dim(p >> 8 & 0xFF) << 8) | (dim(p >> 16 & 0xFF) << 16);
                }
            }
        }
        for y in s.top.max(0)..s.bottom.min(h) {
            for x in s.left.max(0)..s.right.min(w) {
                if let Some(depth) = inside(x, y) {
                    let base = mottle(s.color, x, y, s.seed);
                    // The pale torn core along the edge.
                    let c = if depth < 1.2 { mix(base, FIBRE, 0.6) } else { base };
                    put(&mut px, x, y, grain(c, x, y));
                }
            }
        }
    }
    px
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sky_runs_from_night_top_to_dark_ground() {
        assert_eq!(sky(0.0, 0.0), SKY_TOP);
        assert_eq!(sky(0.0, 1.0), SKY_TOP);
        assert_eq!(sky(1.0, 1.0), (40, 24, 20));
        // Lit dusk is brighter than night at the glow line.
        let lit = sky(0.86, 1.0);
        let night = sky(0.86, 0.0);
        assert!(lit.0 as u32 + lit.1 as u32 > night.0 as u32 + night.1 as u32);
    }

    #[test]
    fn scrap_fills_its_middle_and_leaves_board_outside() {
        let s = Scrap { left: 10, top: 10, right: 110, bottom: 60, color: OCHRE, seed: 3, tear: 4 };
        let px = render(130, 80, 0, 0.0, &[s]);
        let at = |x: i32, y: i32| {
            let p = px[(y * 130 + x) as usize];
            ((p >> 16 & 0xFF) as i32, (p >> 8 & 0xFF) as i32, (p & 0xFF) as i32)
        };
        let mid = at(60, 35);
        assert!((mid.0 - OCHRE.0 as i32).abs() < 30 && (mid.2 - OCHRE.2 as i32).abs() < 30, "{mid:?}");
        let out = at(125, 5);
        assert!(out.0 < 60, "{out:?}");
    }

    #[test]
    fn torn_polygon_stays_within_its_rect() {
        let s = Scrap { left: 0, top: 0, right: 200, bottom: 40, color: NEWSPRINT, seed: 9, tear: 4 };
        let pts = torn_polygon(&s);
        assert!(pts.len() > 20);
        assert!(pts.iter().all(|&(x, y)| (0..=200).contains(&x) && (0..=40).contains(&y)));
    }
}
