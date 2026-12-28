//! Deterministic text cleaning and emoji stripping matching Desktop Guardian's
//! preprocessing pipeline. Image resizing & WordPiece tokenization are kept out
//! of the default Android scaffold so `guardian_core` compiles cleanly with zero
//! C++/Onig dependencies on all ABIs.

use std::sync::LazyLock;

use regex::Regex;

/// Maximum Unicode scalar value length tried when performing longest-match emoji lookup.
const MAX_EMOJI_CHAR_LEN: usize = 12;

static URL_RE: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(concat!(
        r"(?i)(?:",
        r"https?://[^\s<>]+",
        r"|\bwww\.[^\s<>]+",
        r"|\b(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+",
        r"(?:com|org|net|edu|gov|io|co|uk|de|fr|jp|br|ai|app|dev|tv|me|gg|be|info|biz|xyz|live|news|shop|site|tech|online|store|blog|cloud|link|wiki)",
        r"(?:/[^\s<>]*)?\b",
        r")",
    ))
    .expect("valid URL regex")
});

static TIMESTAMP_RE: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"\b\d{1,2}:\d{2}(?::\d{2})?\b").expect("valid timestamp regex"));

static HASHTAG_TOKEN_RE: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"^#[\p{L}\p{N}_]*\p{L}[\p{L}\p{N}_]*$").expect("valid hashtag regex")
});

static WHITESPACE_RE: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"\s+").expect("valid whitespace regex"));

static HSPACE_RE: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"[^\S\r\n]+").expect("valid horizontal whitespace regex"));

#[inline]
pub fn is_emoji_glue(c: char) -> bool {
    matches!(
        c,
        '\u{FE0F}'
            | '\u{200D}'
            | '\u{20E3}'
            | '\u{1F3FB}'..='\u{1F3FF}'
            | '\u{1F1E6}'..='\u{1F1FF}'
    )
}

pub fn replace_urls(text: &str) -> String {
    URL_RE.replace_all(text, " ").into_owned()
}

pub fn replace_timestamps(text: &str) -> String {
    TIMESTAMP_RE.replace_all(text, " ").into_owned()
}

fn is_word_hashtag(token: &str) -> bool {
    let trimmed = token.trim_end_matches(|c: char| !c.is_alphanumeric() && c != '_' && c != '#');
    HASHTAG_TOKEN_RE.is_match(trimmed)
}

fn strip_hashtag_prefix(token: &str) -> &str {
    token.strip_prefix('#').unwrap_or(token)
}

pub fn clean_hashtags(text: &str, min_run: usize, preserve_newlines: bool) -> String {
    let min_run = min_run.max(1);
    let process_line = |line: &str| -> String {
        let tokens: Vec<&str> = line.split_whitespace().collect();
        let mut out: Vec<String> = Vec::with_capacity(tokens.len());
        let mut i = 0;

        while i < tokens.len() {
            if is_word_hashtag(tokens[i]) {
                let start = i;
                while i < tokens.len() && is_word_hashtag(tokens[i]) {
                    i += 1;
                }
                let run_len = i - start;
                if run_len < min_run {
                    for tok in &tokens[start..i] {
                        out.push(strip_hashtag_prefix(tok).to_string());
                    }
                }
            } else {
                out.push(tokens[i].to_string());
                i += 1;
            }
        }
        out.join(" ")
    };

    if preserve_newlines {
        text.lines().map(process_line).collect::<Vec<_>>().join("\n")
    } else {
        process_line(text)
    }
}

pub fn strip_emojis(text: &str) -> String {
    let chars: Vec<(usize, char)> = text.char_indices().collect();
    let mut out = String::with_capacity(text.len());
    let mut i = 0;
    while i < chars.len() {
        let (byte_start, ch) = chars[i];
        if is_emoji_glue(ch) {
            i += 1;
            continue;
        }
        let max_end = (i + MAX_EMOJI_CHAR_LEN).min(chars.len());
        let mut matched_len = 0usize;
        for end in (i + 1..=max_end).rev() {
            let byte_end = if end < chars.len() {
                chars[end].0
            } else {
                text.len()
            };
            if emojis::get(&text[byte_start..byte_end]).is_some() {
                matched_len = end - i;
                break;
            }
        }
        if matched_len > 0 {
            out.push(' ');
            i += matched_len;
        } else {
            out.push(ch);
            i += 1;
        }
    }
    out
}

pub fn collapse_whitespace(text: &str) -> String {
    WHITESPACE_RE.replace_all(text.trim(), " ").into_owned()
}

pub fn clean_text(text: &str, hashtag_wall_min_run: usize) -> String {
    let s = replace_urls(text);
    let s = replace_timestamps(&s);
    let s = clean_hashtags(&s, hashtag_wall_min_run, false);
    let s = strip_emojis(&s);
    collapse_whitespace(&s)
}

pub fn extract_first_sentences_cleaned(
    description: &str,
    max_sentences: usize,
    hashtag_wall_min_run: usize,
) -> String {
    if max_sentences == 0 || description.trim().is_empty() {
        return String::new();
    }
    let s = replace_urls(description);
    let s = replace_timestamps(&s);
    let s = clean_hashtags(&s, hashtag_wall_min_run, true);
    let s = strip_emojis(&s);
    let mut parts: Vec<String> = Vec::new();
    for line in s.lines() {
        let trimmed = HSPACE_RE.replace_all(line.trim(), " ").into_owned();
        if trimmed.is_empty() {
            continue;
        }
        for seg in trimmed.split_inclusive(&['.', '!', '?'][..]) {
            let cleaned = seg.trim();
            if !cleaned.is_empty() {
                parts.push(cleaned.to_string());
                if parts.len() >= max_sentences {
                    return parts.join(" ");
                }
            }
        }
    }
    parts.join(" ")
}

pub fn format_model_text(title: &str, channel: &str, description_excerpt: &str) -> String {
    format!(
        "title: {title} | channel: {channel} | desc: {description_excerpt}"
    )
}
