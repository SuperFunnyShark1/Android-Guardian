//! URL-path normalization, matching, and hidden baseline rules (platform-agnostic).

/// Built-in default adult store URL-path blocks enforced internally without
/// exposing them in user-editable blocklist UI.
pub const HIDDEN_DEFAULT_URL_PATHS: &[&str] = &[
    "store.steampowered.com/adultonly",
    "store.steampowered.com/account/preferences",
    "store.steampowered.com/category/hentai",
];

pub fn hidden_default_url_paths() -> &'static [&'static str] {
    HIDDEN_DEFAULT_URL_PATHS
}

/// Returns `true` if `canonical_path` is one of the built-in hidden default
/// URL-path blocks.
pub fn is_hidden_default_url_path(canonical_path: &str) -> bool {
    let norm = canonical_path.trim().to_ascii_lowercase();
    HIDDEN_DEFAULT_URL_PATHS.iter().any(|p| *p == norm)
}

/// Normalizes a user-supplied URL-path block entry into canonical lowercase
/// `host/path` form (no scheme, no leading `www.`, no query/fragment, no
/// trailing slash).
pub fn normalize_url_path(raw: &str) -> Result<String, String> {
    let mut s = raw.trim();
    if s.is_empty() {
        return Err("URL path cannot be empty".to_string());
    }
    if s.chars().any(char::is_whitespace) {
        return Err("URL path cannot contain whitespace".to_string());
    }
    if let Some(pos) = s.find("://") {
        let scheme = &s[..pos];
        if !scheme.eq_ignore_ascii_case("http") && !scheme.eq_ignore_ascii_case("https") {
            return Err(format!("Unsupported URL scheme '{scheme}'"));
        }
        s = &s[pos + 3..];
    }
    if let Some(pos) = s.find('#') {
        s = &s[..pos];
    }
    if let Some(pos) = s.find('?') {
        s = &s[..pos];
    }
    let Some(slash_pos) = s.find('/') else {
        return Err(
            "URL path must include a non-empty path after the host (e.g. example.com/section)"
                .to_string(),
        );
    };
    let host_raw = &s[..slash_pos];
    let path_raw = &s[slash_pos..];

    let mut host = host_raw.trim_end_matches('.').to_ascii_lowercase();
    if let Some(stripped) = host.strip_prefix("www.") {
        host = stripped.to_string();
    }
    if host.is_empty() || !host.contains('.') {
        return Err(format!("Invalid host '{host_raw}' in URL path"));
    }

    let trimmed_path = path_raw.trim_end_matches('/').to_ascii_lowercase();
    if trimmed_path.is_empty() || trimmed_path == "/" {
        return Err(
            "URL path must include a non-empty path after the host (e.g. example.com/section)"
                .to_string(),
        );
    }
    if trimmed_path.contains('*') {
        return Err("Wildcards '*' are not allowed in URL path rules".to_string());
    }

    Ok(format!("{host}{trimmed_path}"))
}

/// Checks whether `candidate_url` matches a canonical `host/path` rule on a
/// path segment boundary.
pub fn url_matches_path_rule(candidate_url: &str, rule: &str) -> bool {
    let Ok(canonical_rule) = normalize_url_path(rule) else {
        return false;
    };
    let Ok(canonical_url) = normalize_url_path(candidate_url) else {
        return false;
    };
    let Some((rule_host, rule_path)) = canonical_rule.split_once('/') else {
        return false;
    };
    let Some((cand_host, cand_path)) = canonical_url.split_once('/') else {
        return false;
    };
    let host_matches = cand_host == rule_host
        || (cand_host.len() > rule_host.len()
            && cand_host.ends_with(rule_host)
            && cand_host.as_bytes()[cand_host.len() - rule_host.len() - 1] == b'.');
    if !host_matches {
        return false;
    }
    cand_path == rule_path
        || (cand_path.len() > rule_path.len()
            && cand_path.starts_with(rule_path)
            && cand_path.as_bytes()[rule_path.len()] == b'/')
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn normalizes_and_validates_url_paths() {
        assert_eq!(
            normalize_url_path("HTTPS://www.Example.com/Explore/Reels/?ref=top#frag"),
            Ok("example.com/explore/reels".to_string())
        );
        assert_eq!(
            normalize_url_path("instagram.com/reels/"),
            Ok("instagram.com/reels".to_string())
        );
        assert!(normalize_url_path("example.com").is_err());
        assert!(normalize_url_path("https://example.com/").is_err());
        assert!(normalize_url_path("example.com/foo*").is_err());
        assert!(normalize_url_path("ftp://example.com/path").is_err());
    }

    #[test]
    fn matches_on_segment_boundary() {
        let rule = "instagram.com/reels";
        assert!(url_matches_path_rule("https://instagram.com/reels", rule));
        assert!(url_matches_path_rule(
            "https://www.instagram.com/reels/abc123?hl=en",
            rule
        ));
        assert!(!url_matches_path_rule("https://instagram.com/reelsextra", rule));
        assert!(!url_matches_path_rule("https://instagram.com/profile", rule));
    }

    #[test]
    fn hidden_default_url_path_matches_case_insensitively() {
        for entry in hidden_default_url_paths() {
            assert!(is_hidden_default_url_path(entry));
            assert!(is_hidden_default_url_path(&entry.to_ascii_uppercase()));
        }
        assert!(!is_hidden_default_url_path("example.com/section"));
    }
}
