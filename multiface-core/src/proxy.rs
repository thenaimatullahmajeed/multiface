//! Paste a proxy, get every field.
//!
//! Providers hand out proxies in many shapes. [`parse_proxy`] reads one line
//! in any of them; [`parse_proxy_list`] reads a whole pasted list, one proxy
//! per line, so a hundred proxies go in with one paste.
//!
//! Shapes read:
//!
//! | Shape                              | Example                                  |
//! |------------------------------------|------------------------------------------|
//! | `host:port:user:pass`              | `gate.example.com:8000:naimat:s3cret`    |
//! | `user:pass:host:port`              | `naimat:s3cret:gate.example.com:8000`    |
//! | `user:pass@host:port`              | `naimat:s3cret@gate.example.com:8000`    |
//! | `host:port@user:pass`              | `gate.example.com:8000@naimat:s3cret`    |
//! | `scheme://user:pass@host:port`     | `socks5://naimat:s3cret@1.2.3.4:1080`    |
//! | `host:port`                        | `1.2.3.4:8080`                           |
//! | `host port user pass` (spaces/tab) | `1.2.3.4 8080 naimat s3cret`             |
//! | `[ipv6]:port...`                   | `[2001:db8::1]:8080:naimat:s3cret`       |
//!
//! A password may itself hold `:`; whatever follows the username is the
//! password. Percent-encoded user info in a URL is decoded.

use serde::{Deserialize, Serialize};
use std::fmt;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum ProxyScheme {
  Http,
  Https,
  Socks4,
  Socks5,
}

impl ProxyScheme {
  fn from_prefix(prefix: &str) -> Option<Self> {
    match prefix.to_ascii_lowercase().as_str() {
      "http" => Some(Self::Http),
      "https" => Some(Self::Https),
      "socks4" | "socks4a" => Some(Self::Socks4),
      "socks5" | "socks5h" | "socks" => Some(Self::Socks5),
      _ => None,
    }
  }

  pub fn as_str(self) -> &'static str {
    match self {
      Self::Http => "http",
      Self::Https => "https",
      Self::Socks4 => "socks4",
      Self::Socks5 => "socks5",
    }
  }

  /// Whether UDP (QUIC, WebRTC) can pass through this kind of proxy at all.
  pub fn carries_udp(self) -> bool {
    matches!(self, Self::Socks5)
  }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ParsedProxy {
  /// Only set when the line named it (`socks5://...`). The caller's
  /// default applies otherwise.
  pub scheme: Option<ProxyScheme>,
  pub host: String,
  pub port: u16,
  pub username: Option<String>,
  pub password: Option<String>,
}

impl ParsedProxy {
  /// A URL Donut's proxy manager accepts, with user info percent-encoded.
  pub fn to_url(&self, default_scheme: ProxyScheme) -> String {
    let scheme = self.scheme.unwrap_or(default_scheme).as_str();
    let host = if self.host.contains(':') {
      format!("[{}]", self.host)
    } else {
      self.host.clone()
    };
    match (&self.username, &self.password) {
      (Some(u), Some(p)) => format!(
        "{scheme}://{}:{}@{host}:{}",
        encode(u),
        encode(p),
        self.port
      ),
      (Some(u), None) => format!("{scheme}://{}@{host}:{}", encode(u), self.port),
      _ => format!("{scheme}://{host}:{}", self.port),
    }
  }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "code", content = "detail")]
pub enum ProxyParseError {
  Empty,
  UnknownScheme(String),
  MissingPort,
  BadPort(String),
  BadHost(String),
  Unrecognized,
}

impl fmt::Display for ProxyParseError {
  fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
    match self {
      Self::Empty => write!(f, "The line is empty"),
      Self::UnknownScheme(s) => write!(f, "Unknown proxy type \"{s}\""),
      Self::MissingPort => write!(f, "No port found"),
      Self::BadPort(p) => write!(f, "\"{p}\" is not a port (1 to 65535)"),
      Self::BadHost(h) => write!(f, "\"{h}\" is not a host name or IP"),
      Self::Unrecognized => write!(f, "This line is not a proxy format MultiFace knows"),
    }
  }
}

impl std::error::Error for ProxyParseError {}

/// One line of a bulk paste and what it became.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ParsedLine {
  pub line: usize,
  pub input: String,
  pub result: Result<ParsedProxy, ProxyParseError>,
}

/// Every non-empty line of `input`, numbered from 1. Lines starting with `#`
/// are notes and skipped.
pub fn parse_proxy_list(input: &str) -> Vec<ParsedLine> {
  input
    .lines()
    .enumerate()
    .filter_map(|(i, raw)| {
      let line = raw.trim();
      if line.is_empty() || line.starts_with('#') {
        return None;
      }
      Some(ParsedLine {
        line: i + 1,
        input: line.to_string(),
        result: parse_proxy(line),
      })
    })
    .collect()
}

pub fn parse_proxy(input: &str) -> Result<ParsedProxy, ProxyParseError> {
  let mut s = input.trim().trim_matches(|c| c == '"' || c == '\'').trim();
  if s.is_empty() {
    return Err(ProxyParseError::Empty);
  }

  let mut scheme = None;
  if let Some(idx) = s.find("://") {
    let prefix = &s[..idx];
    scheme = Some(
      ProxyScheme::from_prefix(prefix)
        .ok_or_else(|| ProxyParseError::UnknownScheme(prefix.into()))?,
    );
    s = &s[idx + 3..];
    s = s.trim_end_matches('/');
  }

  // `host port user pass`, split by spaces or tabs.
  let words: Vec<&str> = s.split_whitespace().collect();
  if words.len() >= 2 && !s.contains('@') {
    return from_parts(
      scheme,
      &words.iter().map(|w| w.to_string()).collect::<Vec<_>>(),
    );
  }

  if let Some(at) = s.rfind('@') {
    let (left, right) = (&s[..at], &s[at + 1..]);
    // Either side may be the address; the one ending in a port is.
    if let Ok((host, port)) = split_host_port(right) {
      let (user, pass) = split_user_pass(left);
      return finish(scheme, host, port, user, pass, true);
    }
    if let Ok((host, port)) = split_host_port(left) {
      let (user, pass) = split_user_pass(right);
      return finish(scheme, host, port, user, pass, false);
    }
    return Err(ProxyParseError::MissingPort);
  }

  // Bracketed IPv6 first: `[::1]:8080:user:pass`.
  if let Some(rest) = s.strip_prefix('[') {
    let close = rest.find(']').ok_or(ProxyParseError::Unrecognized)?;
    let host = rest[..close].to_string();
    let after = rest[close + 1..]
      .strip_prefix(':')
      .ok_or(ProxyParseError::MissingPort)?;
    let mut parts = vec![host];
    parts.extend(splitn_keep_rest(after, 3));
    return from_parts(scheme, &parts);
  }

  let parts: Vec<String> = s.split(':').map(str::to_string).collect();
  from_parts(scheme, &parts)
}

/// Decides which pieces are host, port, user and password.
fn from_parts(
  scheme: Option<ProxyScheme>,
  parts: &[String],
) -> Result<ParsedProxy, ProxyParseError> {
  match parts.len() {
    0 | 1 => Err(ProxyParseError::MissingPort),
    2 => finish(
      scheme,
      parts[0].clone(),
      parts[1].clone(),
      None,
      None,
      false,
    ),
    3 => finish(
      scheme,
      parts[0].clone(),
      parts[1].clone(),
      Some(parts[2].clone()),
      None,
      false,
    ),
    _ => {
      let port_at_1 = is_port(&parts[1]);
      let last = parts.len() - 1;
      let port_at_end = is_port(&parts[last]);
      let host_first = is_hostlike(&parts[0]);
      let host_third = parts.len() == 4 && is_hostlike(&parts[2]);

      // host:port:user:pass[:more:password]
      let host_port_first = port_at_1 && (host_first || !(port_at_end && host_third));
      if host_port_first {
        return finish(
          scheme,
          parts[0].clone(),
          parts[1].clone(),
          Some(parts[2].clone()),
          Some(parts[3..].join(":")),
          false,
        );
      }
      // user:pass:host:port
      if parts.len() == 4 && port_at_end {
        return finish(
          scheme,
          parts[2].clone(),
          parts[3].clone(),
          Some(parts[0].clone()),
          Some(parts[1].clone()),
          false,
        );
      }
      if !port_at_1 {
        return Err(ProxyParseError::BadPort(parts[1].clone()));
      }
      Err(ProxyParseError::Unrecognized)
    }
  }
}

fn finish(
  scheme: Option<ProxyScheme>,
  host: String,
  port: String,
  user: Option<String>,
  pass: Option<String>,
  decode_userinfo: bool,
) -> Result<ParsedProxy, ProxyParseError> {
  let host = host
    .trim()
    .trim_start_matches('[')
    .trim_end_matches(']')
    .to_string();
  if !is_hostlike(&host) {
    return Err(ProxyParseError::BadHost(host));
  }
  let port_text = port.trim().trim_end_matches('/');
  let port: u16 = port_text
    .parse()
    .ok()
    .filter(|p| *p > 0)
    .ok_or_else(|| ProxyParseError::BadPort(port_text.into()))?;
  let clean = |v: Option<String>| {
    v.map(|s| if decode_userinfo { decode(&s) } else { s })
      .filter(|s| !s.is_empty())
  };
  Ok(ParsedProxy {
    scheme,
    host: host.to_ascii_lowercase(),
    port,
    username: clean(user),
    password: clean(pass),
  })
}

fn split_host_port(s: &str) -> Result<(String, String), ProxyParseError> {
  let s = s.trim().trim_end_matches('/');
  if let Some(rest) = s.strip_prefix('[') {
    let close = rest.find(']').ok_or(ProxyParseError::Unrecognized)?;
    let port = rest[close + 1..]
      .strip_prefix(':')
      .ok_or(ProxyParseError::MissingPort)?;
    if !is_port(port) {
      return Err(ProxyParseError::BadPort(port.into()));
    }
    return Ok((rest[..close].to_string(), port.to_string()));
  }
  let (host, port) = s.rsplit_once(':').ok_or(ProxyParseError::MissingPort)?;
  if !is_port(port) || host.is_empty() || host.contains(':') {
    return Err(ProxyParseError::BadPort(port.into()));
  }
  Ok((host.to_string(), port.to_string()))
}

fn split_user_pass(s: &str) -> (Option<String>, Option<String>) {
  match s.split_once(':') {
    Some((u, p)) => (Some(u.to_string()), Some(p.to_string())),
    None if s.is_empty() => (None, None),
    None => (Some(s.to_string()), None),
  }
}

/// Splits into at most `n` pieces, the last one keeping any further `:`.
fn splitn_keep_rest(s: &str, n: usize) -> Vec<String> {
  s.splitn(n, ':').map(str::to_string).collect()
}

fn is_port(s: &str) -> bool {
  let s = s.trim().trim_end_matches('/');
  !s.is_empty()
    && s.len() <= 5
    && s.bytes().all(|b| b.is_ascii_digit())
    && s.parse::<u32>().is_ok_and(|p| (1..=65535).contains(&p))
}

/// An IPv4 address, an IPv6 address, `localhost`, or a dotted host name.
pub fn is_hostlike(s: &str) -> bool {
  let s = s.trim().trim_start_matches('[').trim_end_matches(']');
  if s.is_empty() || s.len() > 253 {
    return false;
  }
  if s.parse::<std::net::IpAddr>().is_ok() || s.eq_ignore_ascii_case("localhost") {
    return true;
  }
  // A string of digits and dots that did not parse is a broken IP, not a name.
  if s.bytes().all(|b| b.is_ascii_digit() || b == b'.') {
    return false;
  }
  s.contains('.')
    && s.split('.').all(|label| {
      !label.is_empty()
        && label.len() <= 63
        && !label.starts_with('-')
        && !label.ends_with('-')
        && label
          .bytes()
          .all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_')
    })
}

fn encode(s: &str) -> String {
  let mut out = String::with_capacity(s.len());
  for b in s.bytes() {
    if b.is_ascii_alphanumeric() || matches!(b, b'-' | b'.' | b'_' | b'~') {
      out.push(b as char);
    } else {
      out.push_str(&format!("%{b:02X}"));
    }
  }
  out
}

fn decode(s: &str) -> String {
  let bytes = s.as_bytes();
  let mut out = Vec::with_capacity(bytes.len());
  let mut i = 0;
  while i < bytes.len() {
    if bytes[i] == b'%' && i + 2 < bytes.len() {
      if let Ok(v) = u8::from_str_radix(&s[i + 1..i + 3], 16) {
        out.push(v);
        i += 3;
        continue;
      }
    }
    out.push(bytes[i]);
    i += 1;
  }
  String::from_utf8(out).unwrap_or_else(|_| s.to_string())
}

#[cfg(test)]
mod tests {
  use super::*;

  fn p(s: &str) -> ParsedProxy {
    parse_proxy(s).unwrap_or_else(|e| panic!("{s}: {e}"))
  }

  fn full(host: &str, port: u16, user: &str, pass: &str) -> ParsedProxy {
    ParsedProxy {
      scheme: None,
      host: host.into(),
      port,
      username: Some(user.into()),
      password: Some(pass.into()),
    }
  }

  #[test]
  fn host_port_user_pass() {
    assert_eq!(
      p("gate.example.com:8000:naimat:s3cret"),
      full("gate.example.com", 8000, "naimat", "s3cret")
    );
  }

  #[test]
  fn user_pass_host_port() {
    assert_eq!(
      p("naimat:s3cret:gate.example.com:8000"),
      full("gate.example.com", 8000, "naimat", "s3cret")
    );
  }

  #[test]
  fn user_pass_at_host_port() {
    assert_eq!(
      p("naimat:s3cret@1.2.3.4:8000"),
      full("1.2.3.4", 8000, "naimat", "s3cret")
    );
  }

  #[test]
  fn host_port_at_user_pass() {
    assert_eq!(
      p("1.2.3.4:8000@naimat:s3cret"),
      full("1.2.3.4", 8000, "naimat", "s3cret")
    );
  }

  #[test]
  fn url_with_scheme_and_encoded_password() {
    let got = p("socks5://naimat:p%40ss%3Aword@1.2.3.4:1080/");
    assert_eq!(got.scheme, Some(ProxyScheme::Socks5));
    assert_eq!(got.password.as_deref(), Some("p@ss:word"));
    assert_eq!(got.port, 1080);
  }

  #[test]
  fn password_with_colons_is_kept_whole() {
    assert_eq!(
      p("1.2.3.4:8000:naimat:a:b:c"),
      full("1.2.3.4", 8000, "naimat", "a:b:c")
    );
  }

  #[test]
  fn numeric_username_still_reads_as_host_first() {
    // Ports in both the 2nd and 4th place: the dotted host decides.
    assert_eq!(
      p("1.2.3.4:8000:12345:9999"),
      full("1.2.3.4", 8000, "12345", "9999")
    );
    assert_eq!(
      p("12345:9999:1.2.3.4:8000"),
      full("1.2.3.4", 8000, "12345", "9999")
    );
  }

  #[test]
  fn spaces_and_tabs() {
    assert_eq!(
      p("1.2.3.4 8000\tnaimat s3cret"),
      full("1.2.3.4", 8000, "naimat", "s3cret")
    );
  }

  #[test]
  fn plain_host_port() {
    let got = p("  'Gate.Example.com:3128' ");
    assert_eq!(
      (got.host.as_str(), got.port, got.username),
      ("gate.example.com", 3128, None)
    );
  }

  #[test]
  fn ipv6_in_brackets() {
    let got = p("[2001:db8::1]:8080:naimat:s3cret");
    assert_eq!(got.host, "2001:db8::1");
    assert_eq!(
      got.to_url(ProxyScheme::Http),
      "http://naimat:s3cret@[2001:db8::1]:8080"
    );
  }

  #[test]
  fn decodo_style_line_with_plus_in_password() {
    let got = p("dc.example.com:10082:user123:abc+DEF9/xyz");
    assert_eq!(
      got,
      full("dc.example.com", 10082, "user123", "abc+DEF9/xyz")
    );
    assert_eq!(
      got.to_url(ProxyScheme::Http),
      "http://user123:abc%2BDEF9%2Fxyz@dc.example.com:10082"
    );
  }

  #[test]
  fn bad_inputs_say_why() {
    assert_eq!(parse_proxy("   "), Err(ProxyParseError::Empty));
    assert_eq!(
      parse_proxy("gate.example.com"),
      Err(ProxyParseError::MissingPort)
    );
    assert_eq!(
      parse_proxy("gate.example.com:99999"),
      Err(ProxyParseError::BadPort("99999".into()))
    );
    assert_eq!(
      parse_proxy("ftp://1.2.3.4:21"),
      Err(ProxyParseError::UnknownScheme("ftp".into()))
    );
    assert_eq!(
      parse_proxy("999.1.1.1:8080"),
      Err(ProxyParseError::BadHost("999.1.1.1".into()))
    );
  }

  #[test]
  fn url_out_encodes_user_info() {
    let got = full("1.2.3.4", 8000, "na imat", "p@ss");
    assert_eq!(
      got.to_url(ProxyScheme::Socks5),
      "socks5://na%20imat:p%40ss@1.2.3.4:8000"
    );
  }

  #[test]
  fn bulk_list_numbers_lines_and_skips_notes() {
    let list = "# US residential\n1.2.3.4:8000:a:b\n\nnot a proxy\nsocks5://5.6.7.8:1080\n";
    let got = parse_proxy_list(list);
    assert_eq!(got.len(), 3);
    assert_eq!(got[0].line, 2);
    assert!(got[0].result.is_ok());
    assert!(got[1].result.is_err());
    assert_eq!(
      got[2].result.as_ref().unwrap().scheme,
      Some(ProxyScheme::Socks5)
    );
  }
}
