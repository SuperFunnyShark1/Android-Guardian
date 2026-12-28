//! Pure-Rust CatGuard preprocessing, Tier-1 allowlist rules, 7-day SQLite cache,
//! and VideoClassifier trait (no `lingua` or `opus-mt` dependencies).

pub mod bundle;
pub mod cache;
pub mod error;
pub mod models;
pub mod override_log;
pub mod pipeline;
pub mod preprocess;
pub mod rules;
pub mod traits;

pub use bundle::{BundleLoader, LoadedBundle, compute_file_sha256, compute_sha256_hex};
pub use cache::InMemoryScoreCache;
#[cfg(feature = "sqlite-cache")]
pub use cache::SqliteScoreCache;
pub use error::{
    CODE_ALLOW, CODE_BLOCK, ERR_BUNDLE_CHECKSUM_MISMATCH, ERR_BUNDLE_LOAD_FAILED,
    ERR_CHANNEL_VIDEOS_FETCH_FAILED, ERR_INFERENCE_ERROR, ERR_METADATA_FETCH_FAILED,
    ERR_METADATA_INVALID, ERR_METADATA_TIMEOUT, ERR_RULES_LOAD_FAILED, ERR_TOKENIZER_ERROR,
    PipelineError, ProviderError,
};
pub use models::{
    BundleManifest, ChannelCacheEntry, DebugDetails, EvalOutcome, FusionConfig, FusionMode,
    ImageLayout, PipelineConfig, PreprocessedImage, PreprocessingConfig, Reason, ResizeMode,
    RuntimeConfig, SampledScore, TokenizedText, TranslationConfig, VideoMetadata, sigmoid,
};
pub use override_log::{OverrideEntry, OverrideLogger};
pub use pipeline::{ClassificationInput, StubVideoClassifier, VideoClassifier};
pub use preprocess::{
    clean_hashtags, clean_text, collapse_whitespace, extract_first_sentences_cleaned,
    format_model_text, is_emoji_glue, replace_timestamps, replace_urls, strip_emojis,
};
pub use rules::{
    AllowlistMatch, ChannelOverride, FuzzyDefaults, FuzzyWordEntry, RuleSet, SoftBoostRule,
    normalize_for_rules,
};
pub use traits::{
    DetectedLanguage, LanguageDetection, LanguageDetector, MetadataProvider, ScoreCache,
    TextEncoder, TextTranslator, ThumbnailModel, ThumbnailProvider, TranslationError,
};
