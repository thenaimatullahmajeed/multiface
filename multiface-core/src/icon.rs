//! Per-profile taskbar icons: the profile's initials on its own colour, as a
//! Windows .ico, drawn without any font or image library.

/// 5×7 glyphs, one row per byte, high bit on the left (bits 4..0).
fn glyph(c: char) -> [u8; 7] {
  match c {
    'A' => [0x0E, 0x11, 0x11, 0x1F, 0x11, 0x11, 0x11],
    'B' => [0x1E, 0x11, 0x11, 0x1E, 0x11, 0x11, 0x1E],
    'C' => [0x0E, 0x11, 0x10, 0x10, 0x10, 0x11, 0x0E],
    'D' => [0x1E, 0x11, 0x11, 0x11, 0x11, 0x11, 0x1E],
    'E' => [0x1F, 0x10, 0x10, 0x1E, 0x10, 0x10, 0x1F],
    'F' => [0x1F, 0x10, 0x10, 0x1E, 0x10, 0x10, 0x10],
    'G' => [0x0E, 0x11, 0x10, 0x17, 0x11, 0x11, 0x0F],
    'H' => [0x11, 0x11, 0x11, 0x1F, 0x11, 0x11, 0x11],
    'I' => [0x0E, 0x04, 0x04, 0x04, 0x04, 0x04, 0x0E],
    'J' => [0x07, 0x02, 0x02, 0x02, 0x02, 0x12, 0x0C],
    'K' => [0x11, 0x12, 0x14, 0x18, 0x14, 0x12, 0x11],
    'L' => [0x10, 0x10, 0x10, 0x10, 0x10, 0x10, 0x1F],
    'M' => [0x11, 0x1B, 0x15, 0x15, 0x11, 0x11, 0x11],
    'N' => [0x11, 0x11, 0x19, 0x15, 0x13, 0x11, 0x11],
    'O' => [0x0E, 0x11, 0x11, 0x11, 0x11, 0x11, 0x0E],
    'P' => [0x1E, 0x11, 0x11, 0x1E, 0x10, 0x10, 0x10],
    'Q' => [0x0E, 0x11, 0x11, 0x11, 0x15, 0x12, 0x0D],
    'R' => [0x1E, 0x11, 0x11, 0x1E, 0x14, 0x12, 0x11],
    'S' => [0x0F, 0x10, 0x10, 0x0E, 0x01, 0x01, 0x1E],
    'T' => [0x1F, 0x04, 0x04, 0x04, 0x04, 0x04, 0x04],
    'U' => [0x11, 0x11, 0x11, 0x11, 0x11, 0x11, 0x0E],
    'V' => [0x11, 0x11, 0x11, 0x11, 0x11, 0x0A, 0x04],
    'W' => [0x11, 0x11, 0x11, 0x15, 0x15, 0x15, 0x0A],
    'X' => [0x11, 0x11, 0x0A, 0x04, 0x0A, 0x11, 0x11],
    'Y' => [0x11, 0x11, 0x0A, 0x04, 0x04, 0x04, 0x04],
    'Z' => [0x1F, 0x01, 0x02, 0x04, 0x08, 0x10, 0x1F],
    '0' => [0x0E, 0x11, 0x13, 0x15, 0x19, 0x11, 0x0E],
    '1' => [0x04, 0x0C, 0x04, 0x04, 0x04, 0x04, 0x0E],
    '2' => [0x0E, 0x11, 0x01, 0x02, 0x04, 0x08, 0x1F],
    '3' => [0x1F, 0x02, 0x04, 0x02, 0x01, 0x11, 0x0E],
    '4' => [0x02, 0x06, 0x0A, 0x12, 0x1F, 0x02, 0x02],
    '5' => [0x1F, 0x10, 0x1E, 0x01, 0x01, 0x11, 0x0E],
    '6' => [0x06, 0x08, 0x10, 0x1E, 0x11, 0x11, 0x0E],
    '7' => [0x1F, 0x01, 0x02, 0x04, 0x08, 0x08, 0x08],
    '8' => [0x0E, 0x11, 0x11, 0x0E, 0x11, 0x11, 0x0E],
    '9' => [0x0E, 0x11, 0x11, 0x0F, 0x01, 0x02, 0x0C],
    _ => [0x00, 0x0A, 0x1F, 0x0E, 0x1F, 0x0A, 0x00],
  }
}

/// Up to two letters: the first letters of the first two words ("Space and
/// Science" → "SS" skipping small words), or the first two letters of a
/// single word ("Test" → "TE").
pub fn initials(name: &str) -> String {
  const SMALL: &[&str] = &["and", "of", "the", "for", "in", "on", "a", "an", "&"];
  let words: Vec<String> = name
    .split(|c: char| !c.is_alphanumeric())
    .filter(|w| !w.is_empty())
    .map(|w| w.to_string())
    .collect();
  let main: Vec<&String> = words
    .iter()
    .filter(|w| !SMALL.contains(&w.to_lowercase().as_str()))
    .collect();
  let pick: Vec<&String> = if main.is_empty() {
    words.iter().collect()
  } else {
    main
  };
  let mut out: String = match pick.len() {
    0 => "MF".into(),
    1 => pick[0].chars().take(2).collect(),
    _ => pick
      .iter()
      .take(2)
      .filter_map(|w| w.chars().next())
      .collect(),
  };
  out = out.to_uppercase();
  out
    .chars()
    .map(|c| if c.is_ascii_alphanumeric() { c } else { '?' })
    .collect()
}

/// A colour that stays the same for the same profile.
pub fn colour_for(key: &str) -> [u8; 3] {
  const PALETTE: [[u8; 3]; 10] = [
    [0x7C, 0x5C, 0xFF],
    [0xE8, 0x4A, 0x5F],
    [0x22, 0xA6, 0x6B],
    [0xF2, 0x9F, 0x05],
    [0x1E, 0x88, 0xE5],
    [0xC2, 0x41, 0xD8],
    [0x00, 0x9E, 0x9A],
    [0xE8, 0x6A, 0x17],
    [0x5C, 0x6B, 0xC0],
    [0x8D, 0x6E, 0x63],
  ];
  let mut h: u32 = 2166136261;
  for b in key.bytes() {
    h = (h ^ b as u32).wrapping_mul(16777619);
  }
  PALETTE[(h % PALETTE.len() as u32) as usize]
}

/// RGBA pixels, `size`×`size`, top row first: a rounded square in `bg`
/// with the initials in white.
pub fn draw(initials: &str, bg: [u8; 3], size: u32) -> Vec<u8> {
  let s = size as i32;
  let mut px = vec![0u8; (size * size * 4) as usize];
  let r = s / 5;
  for y in 0..s {
    for x in 0..s {
      let cx = if x < r {
        r - x
      } else if x >= s - r {
        x - (s - r - 1)
      } else {
        0
      };
      let cy = if y < r {
        r - y
      } else if y >= s - r {
        y - (s - r - 1)
      } else {
        0
      };
      if cx * cx + cy * cy <= r * r {
        let i = ((y * s + x) * 4) as usize;
        px[i..i + 4].copy_from_slice(&[bg[0], bg[1], bg[2], 255]);
      }
    }
  }
  let chars: Vec<char> = initials.chars().take(2).collect();
  if chars.is_empty() {
    return px;
  }
  let n = chars.len() as i32;
  // Glyph cell 5×7 plus 1 column gap; scale to fill ~70% of the width.
  let cell_w = 5 * n + (n - 1);
  let scale = ((s * 7 / 10) / cell_w).max(1).min((s * 6 / 10) / 7).max(1);
  let w = cell_w * scale;
  let h = 7 * scale;
  let ox = (s - w) / 2;
  let oy = (s - h) / 2;
  for (k, c) in chars.iter().enumerate() {
    let g = glyph(*c);
    let gx = ox + k as i32 * 6 * scale;
    for (row, bits) in g.iter().enumerate() {
      for col in 0..5 {
        if bits & (0x10 >> col) != 0 {
          for dy in 0..scale {
            for dx in 0..scale {
              let x = gx + col * scale + dx;
              let y = oy + row as i32 * scale + dy;
              if (0..s).contains(&x) && (0..s).contains(&y) {
                let i = ((y * s + x) * 4) as usize;
                px[i..i + 4].copy_from_slice(&[255, 255, 255, 255]);
              }
            }
          }
        }
      }
    }
  }
  px
}

/// The icon image as Windows wants it inside an .ico (and for
/// CreateIconFromResourceEx): a BITMAPINFOHEADER, BGRA rows bottom-up, then
/// an AND mask.
pub fn ico_image(rgba: &[u8], size: u32) -> Vec<u8> {
  let mut out = Vec::new();
  let push32 = |o: &mut Vec<u8>, v: u32| o.extend_from_slice(&v.to_le_bytes());
  let push16 = |o: &mut Vec<u8>, v: u16| o.extend_from_slice(&v.to_le_bytes());
  push32(&mut out, 40);
  push32(&mut out, size);
  push32(&mut out, size * 2);
  push16(&mut out, 1);
  push16(&mut out, 32);
  push32(&mut out, 0);
  push32(&mut out, size * size * 4);
  push32(&mut out, 0);
  push32(&mut out, 0);
  push32(&mut out, 0);
  push32(&mut out, 0);
  for y in (0..size).rev() {
    for x in 0..size {
      let i = ((y * size + x) * 4) as usize;
      out.extend_from_slice(&[rgba[i + 2], rgba[i + 1], rgba[i], rgba[i + 3]]);
    }
  }
  let row_bytes = (size.div_ceil(32) * 4) as usize;
  out.extend(std::iter::repeat_n(0u8, row_bytes * size as usize));
  out
}

/// A complete .ico file holding the given sizes.
pub fn ico_file(initials: &str, bg: [u8; 3], sizes: &[u32]) -> Vec<u8> {
  let images: Vec<(u32, Vec<u8>)> = sizes
    .iter()
    .map(|s| (*s, ico_image(&draw(initials, bg, *s), *s)))
    .collect();
  let mut out = Vec::new();
  out.extend_from_slice(&0u16.to_le_bytes());
  out.extend_from_slice(&1u16.to_le_bytes());
  out.extend_from_slice(&(images.len() as u16).to_le_bytes());
  let mut offset = 6 + 16 * images.len() as u32;
  for (s, img) in &images {
    out.push(if *s >= 256 { 0 } else { *s as u8 });
    out.push(if *s >= 256 { 0 } else { *s as u8 });
    out.push(0);
    out.push(0);
    out.extend_from_slice(&1u16.to_le_bytes());
    out.extend_from_slice(&32u16.to_le_bytes());
    out.extend_from_slice(&(img.len() as u32).to_le_bytes());
    out.extend_from_slice(&offset.to_le_bytes());
    offset += img.len() as u32;
  }
  for (_, img) in images {
    out.extend(img);
  }
  out
}

/// Window title with the profile's name in front, once.
pub fn prefixed_title(name: &str, title: &str) -> String {
  let prefix = format!("{name} – ");
  if title.starts_with(&prefix) || title == name {
    title.to_string()
  } else if title.is_empty() {
    name.to_string()
  } else {
    format!("{prefix}{title}")
  }
}

#[cfg(test)]
mod tests {
  use super::*;

  #[test]
  fn initials_from_names() {
    assert_eq!(initials("Test"), "TE");
    assert_eq!(initials("Space and Science"), "SS");
    assert_eq!(initials("test2"), "TE");
    assert_eq!(initials("office brand 3"), "OB");
    assert_eq!(initials("  "), "MF");
    assert_eq!(initials("ابو"), "??");
  }

  #[test]
  fn colour_is_stable() {
    assert_eq!(colour_for("abc"), colour_for("abc"));
  }

  #[test]
  fn draws_letters_on_background() {
    let px = draw("TE", [10, 20, 30], 32);
    assert_eq!(px.len(), 32 * 32 * 4);
    let white = px.chunks(4).filter(|p| p == &[255, 255, 255, 255]).count();
    let bg = px.chunks(4).filter(|p| p == &[10, 20, 30, 255]).count();
    assert!(white > 20 && bg > 500, "white={white} bg={bg}");
    // Corners stay transparent (rounded).
    assert_eq!(&px[0..4], &[0, 0, 0, 0]);
  }

  #[test]
  fn ico_layout() {
    let f = ico_file("SS", [1, 2, 3], &[16, 32, 48]);
    assert_eq!(&f[0..6], &[0, 0, 1, 0, 3, 0]);
    let first_size = u32::from_le_bytes([f[14], f[15], f[16], f[17]]);
    assert_eq!(first_size as usize, 40 + 16 * 16 * 4 + 4 * 16);
    let off = u32::from_le_bytes([f[18], f[19], f[20], f[21]]);
    assert_eq!(off, 6 + 16 * 3);
  }

  #[test]
  fn title_prefix_once() {
    assert_eq!(
      prefixed_title("Test", "YouTube Studio"),
      "Test – YouTube Studio"
    );
    assert_eq!(
      prefixed_title("Test", "Test – YouTube Studio"),
      "Test – YouTube Studio"
    );
    assert_eq!(prefixed_title("Test", ""), "Test");
  }
}
