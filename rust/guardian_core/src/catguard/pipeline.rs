//! Android-clean CatGuard classification pipeline.
//!
//! Kotlin supplies:
//! - `detected_language`: ISO 639-1 code from ML Kit Language ID (e.g. `"en"`, `"es"`, `"it"`)
//! - `translated_title` / `translated_description`: optional English text from ML Kit Translate
//!   (no `lingua` or `opus-mt` inside Rust!)
//!
//! Rust executes:
//! 1. Channel overrides (`Whitelist` / `Blacklist`).
//! 2. Language allowlist (`allow_languages: ["it"]` bypasses blocking).
//! 3. Tier-1 allowlist (`rules.toml`) on both original and pre-translated text.
//! 4. Soft-boost scoring / pluggable `VideoClassifier` backend (`StubVideoClassifier` by default).

use serde::{Deserialize, Serialize};

use crate::catguard::error::PipelineError;
use crate::catguard::models::{DebugDetails, EvalOutcome, Reason, VideoMetadata};
use crate::catguard::preprocess::{clean_text, extract_first_sentences_cleaned};
use crate::catguard::rules::{ChannelOverride, RuleSet};

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ClassificationInput {
    pub metadata: VideoMetadata,
    pub detected_language: Option<String>,
    pub translated_title: Option<String>,
    pub translated_description: Option<String>,
    pub allow_languages: Vec<String>,
    pub decision_threshold: f32,
}

impl ClassificationInput {
    pub fn effective_title(&self) -> &str {
        self.translated_title
            .as_deref()
            .filter(|s| !s.trim().is_empty())
            .unwrap_or(&self.metadata.title)
    }

    pub fn effective_description(&self) -> &str {
        self.translated_description
            .as_deref()
            .filter(|s| !s.trim().is_empty())
            .unwrap_or(&self.metadata.description)
    }
}

/// Pluggable classifier trait allowing `StubVideoClassifier` during scaffold builds
/// and ONNX Runtime Mobile / LiteRT backends to be plugged in later.
pub trait VideoClassifier: Send + Sync {
    fn classify(&self, input: &ClassificationInput) -> Result<EvalOutcome, PipelineError>;
}

pub struct StubVideoClassifier {
    rules: RuleSet,
    allowlist_description_sentences: usize,
    hashtag_wall_min_run: usize,
}

impl StubVideoClassifier {
    pub fn new(rules: RuleSet) -> Self {
        Self {
            rules,
            allowlist_description_sentences: 2,
            hashtag_wall_min_run: 3,
        }
    }

    pub fn rules(&self) -> &RuleSet {
        &self.rules
    }
}

impl VideoClassifier for StubVideoClassifier {
    fn classify(&self, input: &ClassificationInput) -> Result<EvalOutcome, PipelineError> {
        let mut details = DebugDetails::default();
        details.video_id = input.metadata.video_id.clone();
        details.channel_id = Some(input.metadata.channel_id.clone());
        details.detected_language = input.detected_language.clone();
        details.was_translated = input.translated_title.is_some();
        details.translated_title = input.translated_title.clone();

        // 1. Channel override check
        if let Some(ov) = self.rules.check_channel_override(&input.metadata.channel_id) {
            return match ov {
                ChannelOverride::Whitelist => Ok(EvalOutcome {
                    block: false,
                    reason: Reason::UserWhitelist {
                        channel_id: input.metadata.channel_id.clone(),
                    },
                    final_logit: None,
                    final_prob: Some(0.0),
                    details,
                }),
                ChannelOverride::Blacklist => Ok(EvalOutcome {
                    block: true,
                    reason: Reason::UserBlacklist {
                        channel_id: input.metadata.channel_id.clone(),
                    },
                    final_logit: None,
                    final_prob: Some(1.0),
                    details,
                }),
            };
        }

        // 2. Language allowlist check (e.g. Italian "it")
        if let Some(lang) = input.detected_language.as_deref() {
            let code = lang.trim().to_ascii_lowercase();
            if input
                .allow_languages
                .iter()
                .any(|allowed| allowed.trim().eq_ignore_ascii_case(&code))
            {
                return Ok(EvalOutcome {
                    block: false,
                    reason: Reason::AllowedLanguage { language: code },
                    final_logit: None,
                    final_prob: Some(0.0),
                    details,
                });
            }
        }

        // 3. Tier-1 allowlist check on both original and pre-translated text
        let raw_title = clean_text(&input.metadata.title, self.hashtag_wall_min_run);
        let raw_desc = extract_first_sentences_cleaned(
            &input.metadata.description,
            self.allowlist_description_sentences,
            self.hashtag_wall_min_run,
        );
        let eff_title = clean_text(input.effective_title(), self.hashtag_wall_min_run);
        let eff_desc = extract_first_sentences_cleaned(
            input.effective_description(),
            self.allowlist_description_sentences,
            self.hashtag_wall_min_run,
        );
        let raw_combined = format!("{raw_title} {raw_desc}");
        let eff_combined = format!("{eff_title} {eff_desc}");
        details.cleaned_text = Some(eff_combined.clone());

        let allow_hit = self
            .rules
            .check_tier1_allowlist(&eff_combined)
            .or_else(|| self.rules.check_tier1_allowlist(&raw_combined));

        if let Some(hit) = allow_hit {
            return Ok(EvalOutcome {
                block: false,
                reason: Reason::HardAllowlist {
                    matched_rule: hit.rule,
                },
                final_logit: None,
                final_prob: Some(0.0),
                details,
            });
        }

        // 4. Soft boost heuristic fallback until ONNX Runtime Mobile is plugged in
        let (boost, terms) = self.rules.compute_soft_boost(&eff_combined, 2.0);
        details.soft_boost_sum = boost;
        details.soft_boost_terms = terms;
        let score = (0.50 + boost * 0.15).clamp(0.0, 1.0);
        let block = score >= input.decision_threshold;

        Ok(EvalOutcome {
            block,
            reason: Reason::ModelDecision,
            final_logit: None,
            final_prob: Some(score),
            details,
        })
    }
}
