use serde::Deserialize;
use std::collections::HashMap;
use std::sync::OnceLock;

/// The window uses the same files. The keys are the English texts.
const CATALOGS: [(&str, &str); 4] = [
    ("zh-CN", include_str!("../../src/locales/zh-CN.json")),
    ("zh-TW", include_str!("../../src/locales/zh-TW.json")),
    ("ja", include_str!("../../src/locales/ja.json")),
    ("ru", include_str!("../../src/locales/ru.json")),
];

/// `None` is English.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Language(Option<usize>);

impl Language {
    /// Reads the setting, where `system` follows the language of the system.
    pub fn from_setting(setting: &str) -> Self {
        if setting == "system" {
            return Self::from_tag(&sys_locale::get_locale().unwrap_or_default());
        }
        Self::from_tag(setting)
    }

    fn from_tag(tag: &str) -> Self {
        let tag = tag.to_ascii_lowercase();
        let mut parts = tag.split(['-', '_', '.']);
        let id = match parts.next() {
            Some("zh") if parts.any(|part| matches!(part, "hant" | "tw" | "hk" | "mo")) => "zh-TW",
            Some("zh") => "zh-CN",
            Some(base) => base,
            None => "",
        };
        Self(CATALOGS.iter().position(|(name, _)| *name == id))
    }
}

/// Translates an English text. `{0}`, `{1}`… stand for the arguments.
pub fn tr(language: Language, text: &str, args: &[&str]) -> String {
    static PARSED: OnceLock<Vec<HashMap<String, String>>> = OnceLock::new();
    let parsed = PARSED.get_or_init(|| {
        CATALOGS
            .iter()
            .map(|(_, json)| {
                let mut reader = serde_json::Deserializer::from_str(json);
                HashMap::deserialize(&mut reader).unwrap_or_default()
            })
            .collect()
    });
    let text = language
        .0
        .and_then(|index| parsed[index].get(text))
        .map_or(text, String::as_str);
    // The arguments may contain braces themselves, so each place is filled once.
    let mut out = String::with_capacity(text.len());
    let mut rest = text;
    while let Some(start) = rest.find('{') {
        out.push_str(&rest[..start]);
        rest = &rest[start..];
        let place = rest
            .find('}')
            .and_then(|end| Some((end, args.get(rest[1..end].parse::<usize>().ok()?)?)));
        match place {
            Some((end, arg)) => {
                out.push_str(arg);
                rest = &rest[end + 1..];
            }
            None => {
                out.push('{');
                rest = &rest[1..];
            }
        }
    }
    out + rest
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn picks_the_language_of_a_tag() {
        for (tag, id) in [
            ("zh-CN", Some("zh-CN")),
            ("zh_TW.UTF-8", Some("zh-TW")),
            ("zh-Hant-HK", Some("zh-TW")),
            ("ja-JP", Some("ja")),
            ("ru", Some("ru")),
            ("en-US", None),
            ("de-DE", None),
            ("", None),
        ] {
            let found = Language::from_tag(tag).0.map(|index| CATALOGS[index].0);
            assert_eq!(found, id, "{tag}");
        }
    }

    #[test]
    fn every_catalog_loads() {
        for (tag, _) in CATALOGS {
            assert_ne!(
                tr(Language::from_tag(tag), "Settings", &[]),
                "Settings",
                "{tag}"
            );
        }
    }

    #[test]
    fn fills_in_arguments_once() {
        let english = Language::from_tag("en");
        assert_eq!(tr(english, "{1} and {0}", &["{1}", "b"]), "b and {1}");
        assert_eq!(tr(english, "{x} {0} {", &["a"]), "{x} a {");
    }
}
