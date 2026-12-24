mod bindings;
mod catalog_groups;
mod playlist;
mod xtream;

use serde::Serialize;
use url::Url;

#[derive(Debug, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub enum Error {
    InvalidAddress,
    InvalidPlaylist,
    LocalHls,
    EmptyPlaylist,
    InvalidResponse,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize)]
#[serde(rename_all = "lowercase")]
pub enum MediaKind {
    Live,
    Movies,
    Series,
}

impl MediaKind {
    fn parse(value: &str) -> Result<Self, Error> {
        match value {
            "live" => Ok(Self::Live),
            "movies" => Ok(Self::Movies),
            "series" => Ok(Self::Series),
            _ => Err(Error::InvalidResponse),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct MediaItem {
    pub name: String,
    pub group: String,
    pub kind: MediaKind,
    pub url: Url,
    pub opens_episodes: bool,
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub facets: Vec<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub tvg_id: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub poster_url: Option<Url>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub plot: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub added: Option<i64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub rating: Option<f32>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub year: Option<u16>,
}

#[derive(Serialize)]
pub struct Catalog {
    pub name: String,
    pub items: Vec<MediaItem>,
}

fn is_web_address(url: &Url) -> bool {
    matches!(url.scheme(), "http" | "https") && url.has_host()
}

// Providers also encode hierarchy in display names when parent IDs are absent.
fn group_path(label: &str) -> String {
    if !label.contains(['›', '|', '/', '>']) {
        return label.trim().to_owned();
    }
    label
        .replace(" | ", " › ")
        .replace(" / ", " › ")
        .replace(" > ", " › ")
        .split('›')
        .map(str::trim)
        .filter(|part| !part.is_empty())
        .collect::<Vec<_>>()
        .join(" › ")
}

fn poster_url(origin: &Url, value: Option<&str>) -> Option<Url> {
    let value = value?.trim();
    if value.is_empty()
        || ["0", "null", "n/a"]
            .iter()
            .any(|s| value.eq_ignore_ascii_case(s))
    {
        return None;
    }
    origin.join(value).ok().filter(is_web_address)
}

pub(crate) fn clean_summary(value: Option<&str>) -> Option<String> {
    let raw = value?.trim();
    if raw.is_empty() {
        return None;
    }
    // Strip basic HTML tags providers occasionally embed in plot fields.
    let mut plain = String::with_capacity(raw.len());
    let mut in_tag = false;
    for ch in raw.chars() {
        match ch {
            '<' => in_tag = true,
            '>' => {
                in_tag = false;
                plain.push(' ');
            }
            _ if !in_tag => plain.push(ch),
            _ => {}
        }
    }
    let normalized = plain.split_whitespace().collect::<Vec<_>>().join(" ");
    if normalized.is_empty()
        || ["0", "null", "n/a", "none", "-"]
            .iter()
            .any(|s| normalized.eq_ignore_ascii_case(s))
    {
        return None;
    }
    Some(normalized)
}

fn web_address(value: &str) -> Result<Url, Error> {
    Url::parse(value.trim())
        .ok()
        .filter(is_web_address)
        .ok_or(Error::InvalidAddress)
}

// Both platform bindings depend on this API. Network I/O belongs to the caller.
pub use playlist::parse as parse_playlist;
pub use xtream::{Endpoints, Episode, episodes as xtream_episodes};

pub fn xtream_login(
    server: &str,
    username: &str,
    password: &str,
    section: &str,
) -> Result<Url, Error> {
    Ok(xtream::Server::new(server, username, password)?.source_url(MediaKind::parse(section)?))
}

pub fn xtream_endpoints(login: &str) -> Result<Endpoints, Error> {
    let server = xtream::Server::from_login(login)?;
    Ok(server.endpoints(server.kind))
}

pub fn xtream_catalog(login: &str, streams: &[u8], categories: &[u8]) -> Result<Catalog, Error> {
    let server = xtream::Server::from_login(login)?;
    server.catalog(server.kind, streams, categories)
}

#[cfg(test)]
mod performance;
