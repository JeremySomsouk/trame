use std::collections::HashSet;
use std::io::BufRead;

use url::Url;

use crate::{Catalog, Error, MediaItem, MediaKind, is_web_address};

pub fn parse(source: &[u8], origin: &str, name: &str) -> Result<Catalog, Error> {
    let mut items = Vec::new();
    let mut urls = HashSet::new();
    visit(source, origin, name, |item, manifest| {
        if manifest {
            items.clear();
        }
        if manifest || urls.insert(item.url.clone()) {
            items.push(item);
        }
        Ok(())
    })?;
    Ok(Catalog {
        name: name.to_owned(),
        items,
    })
}

// A late HLS tag supersedes any entries already delivered for this source.
pub(crate) fn visit(
    mut input: impl BufRead,
    origin: &str,
    name: &str,
    mut emit: impl FnMut(MediaItem, bool) -> Result<(), Error>,
) -> Result<(), Error> {
    let origin = Url::parse(origin).map_err(|_| Error::InvalidAddress)?;
    let mut header = false;
    let mut found = false;
    let mut title = String::new();
    let mut group = String::new();
    let mut poster = None;
    let mut tvg_id = None;
    let mut declared_kind = None;
    let mut bytes = Vec::new();
    // Providers commonly emit thousands of consecutive entries in one group.
    let mut last_group = String::new();
    let mut normalized = String::new();
    loop {
        bytes.clear();
        if input
            .read_until(b'\n', &mut bytes)
            .map_err(|_| Error::InvalidResponse)?
            == 0
        {
            break;
        }
        let line = String::from_utf8_lossy(&bytes);
        let line = line.trim();
        if line.is_empty() {
            continue;
        }
        if !header {
            if line
                .trim_start_matches('\u{feff}')
                .split_ascii_whitespace()
                .next()
                != Some("#EXTM3U")
            {
                return Err(Error::InvalidPlaylist);
            }
            header = true;
            continue;
        }
        if line.starts_with("#EXT-X-STREAM-INF:") || line.starts_with("#EXT-X-TARGETDURATION:") {
            if origin.scheme() == "content" {
                return Err(Error::LocalHls);
            }
            return emit(
                MediaItem {
                    kind: MediaKind::Live,
                    opens_episodes: false,
                    facets: Vec::new(),
                    name: name.to_owned(),
                    group: String::new(),
                    url: origin,
                    poster_url: None,
                    tvg_id: None,
                    plot: None,
                    added: None,
                    rating: None,
                    year: None,
                },
                true,
            );
        }
        if let Some(value) = line.strip_prefix("#EXTINF:") {
            let (label, category, kind, logo, id) = metadata(value);
            tvg_id = id.map(str::to_owned);
            poster = crate::poster_url(&origin, logo);
            title.clear();
            title.push_str(label);
            group.clear();
            group.push_str(category);
            declared_kind = kind;
        } else if let Some(value) = line.strip_prefix("#EXTGRP:") {
            group.clear();
            group.push_str(value.trim());
        } else if !line.starts_with('#') {
            if let Ok(url) = origin.join(line)
                && (is_web_address(&url) || (origin.scheme() == "file" && url.scheme() == "file"))
            {
                if title.is_empty() {
                    title.push_str(
                        url.path_segments()
                            .and_then(Iterator::last)
                            .filter(|segment| !segment.is_empty())
                            .or(url.host_str())
                            .unwrap_or("Chaîne"),
                    );
                }
                if last_group != group {
                    normalized = crate::group_path(&group);
                    last_group.clone_from(&group);
                }
                emit(
                    MediaItem {
                        kind: declared_kind.unwrap_or_else(|| kind_for_url(&url)),
                        opens_episodes: false,
                        facets: Vec::new(),
                        name: std::mem::take(&mut title),
                        group: normalized.clone(),
                        url,
                        poster_url: poster.take(),
                        tvg_id: tvg_id.take(),
                        plot: None,
                        added: None,
                        rating: None,
                        year: None,
                    },
                    false,
                )?;
                found = true;
            }
            title.clear();
            group.clear();
            declared_kind = None;
            poster = None;
            tvg_id = None;
        }
    }
    if !header {
        return Err(Error::InvalidPlaylist);
    }
    if !found {
        return Err(Error::EmptyPlaylist);
    }
    Ok(())
}

fn metadata(value: &str) -> (&str, &str, Option<MediaKind>, Option<&str>, Option<&str>) {
    let mut group = "";
    let mut logo = None;
    let mut id = None;
    let mut tvg_name = "";
    let mut kind = None;
    let mut title = "";
    // The duration is followed by attributes and a comma before the display title.
    let separator = |c: char| c.is_whitespace() || c == ',';
    let mut rest = value.trim_start();
    rest = &rest[rest.find(separator).unwrap_or(rest.len())..];
    while !rest.is_empty() {
        rest = rest.trim_start();
        if let Some(label) = rest.strip_prefix(',') {
            title = label.trim();
            break;
        }
        let key_end = rest
            .find(|c| separator(c) || c == '=')
            .unwrap_or(rest.len());
        let key = &rest[..key_end];
        rest = rest[key_end..].trim_start();
        let Some(after_equals) = rest.strip_prefix('=') else {
            continue;
        };
        rest = after_equals.trim_start();
        let (value, tail) = if rest.starts_with(['"', '\'']) {
            let Some(pair) = rest[1..].split_once(&rest[..1]) else {
                break;
            };
            pair
        } else {
            rest.split_at(rest.find(separator).unwrap_or(rest.len()))
        };
        if key.eq_ignore_ascii_case("group-title") {
            group = value.trim();
        } else if key.eq_ignore_ascii_case("tvg-id") {
            id = Some(value.trim()).filter(|s| !s.is_empty());
        } else if key.eq_ignore_ascii_case("tvg-logo") {
            logo = Some(value);
        } else if key.eq_ignore_ascii_case("tvg-name") {
            tvg_name = value.trim();
        } else if key.eq_ignore_ascii_case("type") || key.eq_ignore_ascii_case("tvg-type") {
            kind = match value.trim().to_ascii_lowercase().as_str() {
                "live" | "tv" => Some(MediaKind::Live),
                "movie" | "movies" | "vod" => Some(MediaKind::Movies),
                "series" | "episode" => Some(MediaKind::Series),
                _ => kind,
            };
        }
        rest = tail;
    }
    (
        if title.is_empty() { tvg_name } else { title },
        group,
        kind,
        logo,
        id,
    )
}

pub(crate) fn kind_for_url(url: &Url) -> MediaKind {
    let path = url.path();
    let stream_route = path.split('/').rev().nth(3);
    match stream_route {
        Some("series") => MediaKind::Series,
        Some("live") => MediaKind::Live,
        Some("movie") => MediaKind::Movies,
        _ => {
            let ext = path
                .rsplit('/')
                .next()
                .and_then(|name| name.rsplit_once('.'));
            if ext.is_some_and(|(_, ext)| {
                matches!(
                    ext.to_ascii_lowercase().as_str(),
                    "mp4" | "m4v" | "mov" | "mkv" | "avi" | "webm" | "mpg" | "mpeg"
                )
            }) {
                MediaKind::Movies
            } else {
                MediaKind::Live
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn late_hls_tag_replaces_preceding_channels() {
        let origin = "https://example.test/list.m3u8";
        let catalog = parse(
            b"#EXTM3U\nfirst.ts\n#EXT-X-TARGETDURATION:8\nsecond.ts",
            origin,
            "Live",
        )
        .unwrap();
        assert_eq!(catalog.items.len(), 1);
        assert_eq!(catalog.items[0].url.as_str(), origin);
    }

    #[test]
    fn mixed_playlist_types_do_not_imply_episode_lookup() {
        let catalog = parse(
            br#"#EXTM3U
#EXTINF:-1 tvg-type="movie" tvg-logo="/art.jpg",Film
/watch/1
#EXTINF:-1 type="series",Episode
/episode.mp4
/live/account/token/2.m3u8
"#,
            "https://example.test/catalog.m3u",
            "Test",
        )
        .unwrap();
        let kinds: Vec<_> = catalog.items.iter().map(|item| item.kind).collect();
        assert_eq!(
            kinds,
            [MediaKind::Movies, MediaKind::Series, MediaKind::Live]
        );
        assert!(catalog.items.iter().all(|item| !item.opens_episodes));
        assert_eq!(
            catalog.items[0].poster_url.as_ref().unwrap().path(),
            "/art.jpg"
        );
        assert!(catalog.items[1].poster_url.is_none());
    }

    #[test]
    fn accepts_provider_logo_attributes_without_splitting_quoted_values() {
        let catalog = parse(
            br#"#EXTM3U
#EXTINF:-1 TVG-ID=" News.FR " GROUP-TITLE="L'info, monde" TVG-LOGO = '//cdn.test/a,b.jpg',Titre, suite
first
#EXTINF:0 tvg-type=movie tvg-logo=images/movie.jpg?size=1 tvg-name="Film",
second
#EXTINF:-1 tvg-logo=0,Trois
third"#,
            "https://example.test/list/channels.m3u",
            "Test",
        )
        .unwrap();
        let first = &catalog.items[0];
        assert_eq!(first.name, "Titre, suite");
        assert_eq!(first.tvg_id.as_deref(), Some("News.FR"));
        assert!(catalog.items[1].tvg_id.is_none());
        assert_eq!(first.group, "L'info, monde");
        assert_eq!(
            first.poster_url.as_ref().unwrap().as_str(),
            "https://cdn.test/a,b.jpg"
        );
        let second = &catalog.items[1];
        assert_eq!(second.name, "Film");
        assert_eq!(second.kind, MediaKind::Movies);
        assert_eq!(
            second.poster_url.as_ref().unwrap().as_str(),
            "https://example.test/list/images/movie.jpg?size=1"
        );
        assert!(catalog.items[2].poster_url.is_none());
    }

    #[test]
    fn rejects_remote_file_urls_and_preserves_quoted_commas() {
        let catalog = parse(
            b"#EXTM3U\r\n#EXTINF:-1 group-title=\"Info, monde\",Le direct\r\nlive.m3u8\r\nfile:///tmp/test.mp4",
            "https://example.test/redirected/index.m3u",
            "Test",
        )
        .unwrap();
        assert_eq!(catalog.items.len(), 1);
        let channel = &catalog.items[0];
        assert_eq!(channel.group, "Info, monde");
        assert_eq!(
            channel.url.as_str(),
            "https://example.test/redirected/live.m3u8"
        );
    }
}
