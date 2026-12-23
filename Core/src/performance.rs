//! Run with cargo test --release catalog_timings -- --ignored --nocapture
use crate::{MediaKind, playlist, xtream::Server};
use std::fmt::Write;
use std::time::Instant;

#[test]
#[ignore = "synthetic release-mode benchmark"]
fn catalog_timings() {
    let origin = "https://example.test/";
    let server = Server::new(origin, "viewer", "fixture").unwrap();
    let groups = br#"[{"category_id":"1","category_name":"Sports | Live"}]"#;
    for size in [10_000, 100_000] {
        let mut m3u = String::from("#EXTM3U\n");
        let mut streams = String::from("[");
        for id in 1..=size {
            writeln!(
                m3u,
                "#EXTINF:-1 group-title=\"Sports | Live\",Channel {id}\n{origin}live/{id}.ts"
            )
            .unwrap();
            if id > 1 {
                streams.push(',');
            }
            write!(
                streams,
                r#"{{"stream_id":{id},"name":"Channel {id}","category_id":"1"}}"#
            )
            .unwrap();
        }
        streams.push(']');
        for mode in [
            "playlist visit",
            "playlist JSON",
            "xtream visit",
            "xtream JSON",
        ] {
            let mut timings = Vec::new();
            for run in 0..6 {
                let start = Instant::now();
                let mut count = 0;
                match mode {
                    "playlist visit" => {
                        playlist::visit(m3u.as_bytes(), origin, "test", |item, _| {
                            std::hint::black_box(item);
                            count += 1;
                            Ok(())
                        })
                        .unwrap()
                    }
                    "xtream visit" => server
                        .visit_catalog(
                            MediaKind::Live,
                            serde_json::Deserializer::from_slice(streams.as_bytes()),
                            serde_json::Deserializer::from_slice(groups),
                            |item| {
                                std::hint::black_box(item);
                                count += 1;
                                Ok(())
                            },
                        )
                        .unwrap(),
                    _ => {
                        let data = if mode == "playlist JSON" {
                            playlist::parse(m3u.as_bytes(), origin, "test")
                        } else {
                            server.catalog(MediaKind::Live, streams.as_bytes(), groups)
                        }
                        .unwrap();
                        count = data.items.len();
                        std::hint::black_box(serde_json::to_vec(&data).unwrap());
                    }
                }
                assert_eq!(count, size);
                if run > 0 {
                    timings.push(start.elapsed().as_micros());
                }
            }
            timings.sort_unstable();
            println!("{size} {mode}: {timings:?} us");
        }
    }
}
