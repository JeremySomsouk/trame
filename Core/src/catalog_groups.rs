// Provider labels are editorial classifications, not evidence of an audio language.
pub(crate) fn organize(label: &str) -> String {
    if label.contains('›') {
        return label.to_owned();
    }
    let label = label.trim();
    let explicit = label.split_once('|').or_else(|| label.split_once(" - "));
    let Some((prefix, rest)) = explicit.or_else(|| label.split_once(' ')) else {
        return label.to_owned();
    };
    let prefix = prefix.trim();
    let root = match prefix {
        "FR" | "FRANCE" => "France",
        "DE" | "GERMANY" => "Allemagne",
        "ES" | "ESPAÑA" => "Espagne",
        "IT" | "ITALY" => "Italie",
        "US" => "États-Unis",
        "UK" => "Royaume-Uni",
        "EN" | "ENGLISH" => "Anglophone",
        "GR" | "GREECE" | "GREEK" => "Grèce",
        "QC" | "QUÉBEC" => "Québec",
        "NL" | "NETHERLANDS" => "Pays-Bas",
        "BE" | "BELGIUM" => "Belgique",
        "PT/BR" => "PT/BR",
        "NORDIC" | "NETFLIX" | "DISNEY+" | "AMAZON" | "APPLE+" | "HBO" | "VIAPLAY" => prefix,
        _ if explicit.is_some()
            && (2..=5).contains(&prefix.len())
            && prefix
                .bytes()
                .all(|c| c.is_ascii_uppercase() || c.is_ascii_digit()) =>
        {
            prefix
        }
        _ => return label.to_owned(),
    };
    let first = rest.split_whitespace().next().unwrap_or("");
    let topic = match first {
        "NETFLIX" | "DISNEY" | "DISNEY+" | "AMAZON" | "AMAZONE" | "PRIME" | "PARAMOUNT+" => {
            "Plateformes"
        }
        "SPORT" | "SPORTS" | "LIGUE1+" | "FOOTBALL" | "SOCCER" | "RUGBY" | "GOLF" | "F1"
        | "WRC" | "DAZN" | "BASKETBALL" | "HANDBALL" | "CYCLISME" => "Sport",
        "ENFANTS" | "ANIMATION" | "ANIME" | "ANIMEE" | "MANGA" => "Jeunesse et animation",
        "COMEDIE" | "DRAMA" | "DRAME" | "ACTION" | "THRILLER" | "CRIME" | "HORREUR"
        | "SCIENCE-FICTION" | "FANTASTIQUE" | "HISTORIQUE" | "GUERRE" => "Genres",
        "VOSTFR" | "AUDIO-DESCRIPTION" => "Versions",
        "DOCUMENTAIRS" | "DOCUMENTAIRE" => "Documentaires",
        _ => "",
    };
    if topic.is_empty() {
        format!("{root} › {label}")
    } else {
        format!("{root} › {topic} › {label}")
    }
}

// These describe the provider's advertised edition, not verified stream properties.
pub(crate) fn formats(label: &str) -> Vec<String> {
    let upper = label.to_uppercase();
    let tokens: Vec<_> = upper.split(|c: char| !c.is_alphanumeric()).collect();
    let mut result = Vec::new();
    for (facet, spellings) in [
        ("4K", &["4K", "⁴ᴷ", "³⁸⁴⁰ᴾ"][..]),
        ("HDR", &["HDR", "ᴴᴰᴿ"]),
        ("HEVC", &["HEVC"]),
        ("VOSTFR", &["VOSTFR"]),
    ] {
        if spellings.iter().any(|word| tokens.contains(word)) {
            result.push(format!("Éditions annoncées › {facet}"));
        }
    }
    if upper.contains("DOLBY AUDIO") || upper.contains("ᴰᴼᴸᴮʸ ᴬᵁᴰᴵᴼ") {
        result.push("Éditions annoncées › Dolby Audio".to_owned());
    }
    result
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn reads_advertised_formats_from_stylized_provider_labels() {
        assert_eq!(
            formats("FR - FILM ⁴ᴷ ᴴᴰᴿ ᴰᴼᴸᴮʸ ᴬᵁᴰᴵᴼ"),
            [
                "Éditions annoncées › 4K",
                "Éditions annoncées › HDR",
                "Éditions annoncées › Dolby Audio"
            ]
        );
        assert!(formats("FR - ACTION").is_empty());
    }
    #[test]
    fn handles_provider_formats_without_rewriting_existing_paths() {
        for (raw, expected) in [
            ("FR| SPORT HD/4K", "France › Sport › FR| SPORT HD/4K"),
            ("FR - ACTION", "France › Genres › FR - ACTION"),
            (
                "FRANCE NETFLIX 2025",
                "France › Plateformes › FRANCE NETFLIX 2025",
            ),
            ("PT/BR - FILMES", "PT/BR › PT/BR - FILMES"),
            ("France › Action", "France › Action"),
            ("Un groupe libre", "Un groupe libre"),
        ] {
            assert_eq!(organize(raw), expected);
            assert_eq!(organize(expected), expected);
        }
    }
}
