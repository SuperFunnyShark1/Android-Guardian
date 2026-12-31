//! UniFFI FFI bridge exposing pure-Rust `guardian_core` logic to Android/Kotlin.

use std::collections::BTreeSet;
use std::io::Cursor;
use std::sync::{Arc, Mutex, OnceLock};

use guardian_core::alarm::{
    compute_future_reminder_slots, is_alarm_modification_locked, is_post_wakeup_block_active,
    post_wakeup_block_remaining_ms, ALARM_CANCEL_LOCK_WINDOW_MS, ALARM_POST_WAKEUP_BLOCK_MS,
};
use guardian_core::catguard::{
    ClassificationInput, RuleSet, StubVideoClassifier, VideoClassifier, VideoMetadata,
};
#[cfg(feature = "sqlite-cache")]
use guardian_core::catguard::{ChannelCacheEntry, ScoreCache, SqliteScoreCache};
use guardian_core::challenge::ProtectedAction;
use guardian_core::domain::normalize_domain;
use guardian_core::hmac_util::{compute_hmac_hex, generate_key, verify_hmac_hex};
use guardian_core::keywords::normalize_keyword;
use guardian_core::list_import::parse_import_stream;
use guardian_core::quote_challenge::{
    days_from_civil, select_quote_of_the_day_index, AdvanceOutcome, AudioManifest, QuoteBank,
    QuoteChallengeManager, RecentQuoteHistory, StepSubmission, ENABLE_DEV_SKIP,
    SESSION_INACTIVITY_TIMEOUT_SECS,
};
use guardian_core::schema::{unix_now_secs, BlocklistConfig, StandDownMode, StandDownState};
use guardian_core::speech_verify::{verify_spoken_quote, SpeechVerifyConfig, TranscriptionOutput};
use guardian_core::url_path::{
    hidden_default_url_paths, is_hidden_default_url_path, normalize_url_path, url_matches_path_rule,
};
use guardian_core::youtube::{
    expand_effective_blocked_domains, extract_youtube_video_id, is_valid_youtube_video_id,
    is_youtube_proxy_host, is_youtube_proxy_url, parse_youtube_video_id_or_url,
    YoutubeBudgetStatus, YoutubeWatchBudget, YOUTUBE_INFRA_DOMAINS, YOUTUBE_PROXY_DOMAINS,
};

uniffi::setup_scaffolding!();

#[derive(Debug, uniffi::Error, thiserror::Error)]
pub enum GuardianBridgeError {
    #[error("{reason}")]
    InvalidInput { reason: String },
    #[error("{reason}")]
    StateError { reason: String },
    #[error("{reason}")]
    InternalError { reason: String },
}

fn err_invalid(e: impl ToString) -> GuardianBridgeError {
    GuardianBridgeError::InvalidInput {
        reason: e.to_string(),
    }
}

fn err_state(e: impl ToString) -> GuardianBridgeError {
    GuardianBridgeError::StateError {
        reason: e.to_string(),
    }
}

fn err_internal(e: impl ToString) -> GuardianBridgeError {
    GuardianBridgeError::InternalError {
        reason: e.to_string(),
    }
}

fn challenge_signing_key() -> &'static [u8; 32] {
    static KEY: OnceLock<[u8; 32]> = OnceLock::new();
    KEY.get_or_init(|| generate_key().expect("OS CSPRNG must succeed for signing key"))
}

fn embedded_quote_bank() -> &'static QuoteBank {
    static BANK: OnceLock<QuoteBank> = OnceLock::new();
    BANK.get_or_init(QuoteBank::embedded)
}

fn cached_catguard_classifier(
    rules_toml: &str,
) -> Result<Arc<StubVideoClassifier>, GuardianBridgeError> {
    static CACHE: OnceLock<Mutex<Option<(String, Arc<StubVideoClassifier>)>>> = OnceLock::new();
    let mutex = CACHE.get_or_init(|| Mutex::new(None));
    {
        let guard = mutex
            .lock()
            .map_err(|_| err_internal("catguard classifier cache lock poisoned"))?;
        if let Some((cached_toml, classifier)) = guard.as_ref() {
            if cached_toml == rules_toml {
                return Ok(Arc::clone(classifier));
            }
        }
    }
    let rules = RuleSet::from_str_toml(rules_toml).map_err(err_invalid)?;
    let classifier = Arc::new(StubVideoClassifier::new(rules));
    let mut guard = mutex
        .lock()
        .map_err(|_| err_internal("catguard classifier cache lock poisoned"))?;
    *guard = Some((rules_toml.to_string(), Arc::clone(&classifier)));
    Ok(classifier)
}

fn challenge_manager() -> &'static Mutex<QuoteChallengeManager> {
    static MANAGER: OnceLock<Mutex<QuoteChallengeManager>> = OnceLock::new();
    MANAGER.get_or_init(|| {
        let history = RecentQuoteHistory::new(75);
        let manifest = AudioManifest::default();
        Mutex::new(QuoteChallengeManager::embedded(history, manifest))
    })
}

// ---------------------------------------------------------------------------
// Normalization & matching helpers
// ---------------------------------------------------------------------------

#[uniffi::export]
pub fn bridge_version() -> String {
    env!("CARGO_PKG_VERSION").to_string()
}

#[uniffi::export]
pub fn ping_core() -> String {
    "guardian_core_ok".to_string()
}

#[uniffi::export]
pub fn normalize_domain_str(raw: String) -> Result<String, GuardianBridgeError> {
    normalize_domain(&raw).map_err(err_invalid)
}

#[uniffi::export]
pub fn domain_matches_rule(candidate: String, blocked_domain: String) -> bool {
    let Ok(cand) = normalize_domain(&candidate) else {
        return false;
    };
    let Ok(rule) = normalize_domain(&blocked_domain) else {
        return false;
    };
    cand == rule
        || (cand.len() > rule.len()
            && cand.ends_with(&rule)
            && cand.as_bytes()[cand.len() - rule.len() - 1] == b'.')
}

#[uniffi::export]
pub fn normalize_keyword_str(raw: String) -> Result<String, GuardianBridgeError> {
    normalize_keyword(&raw).map_err(err_invalid)
}

#[uniffi::export]
pub fn normalize_url_path_str(raw: String) -> Result<String, GuardianBridgeError> {
    normalize_url_path(&raw).map_err(err_invalid)
}

#[uniffi::export]
pub fn url_matches_path(candidate_url: String, rule: String) -> bool {
    url_matches_path_rule(&candidate_url, &rule)
}

#[uniffi::export]
pub fn hidden_default_url_paths_list() -> Vec<String> {
    hidden_default_url_paths()
        .iter()
        .map(|s| (*s).to_string())
        .collect()
}

#[uniffi::export]
pub fn is_hidden_default_url_path_str(path: String) -> bool {
    is_hidden_default_url_path(&path)
}

#[uniffi::export]
pub fn parse_bulk_domains_json(raw: String, max_domains: u32) -> String {
    let existing = BTreeSet::new();
    match parse_import_stream(
        Cursor::new(raw.as_bytes()),
        &existing,
        max_domains as usize,
    ) {
        Ok(parsed) => serde_json::to_string(&serde_json::json!({
            "new_domains": parsed.new_domains,
            "skipped_duplicates": parsed.skipped_duplicates,
            "skipped_invalid": parsed.skipped_invalid,
            "skipped_cap": parsed.skipped_cap,
            "warning": parsed.warning,
        }))
        .unwrap_or_else(|_| "{}".to_string()),
        Err(e) => serde_json::to_string(&serde_json::json!({
            "error": e.to_string(),
        }))
        .unwrap_or_else(|_| "{}".to_string()),
    }
}

// ---------------------------------------------------------------------------
// YouTube URL parser & 40m/6h watch budget
// ---------------------------------------------------------------------------

#[uniffi::export]
pub fn is_valid_yt_video_id(id: String) -> bool {
    is_valid_youtube_video_id(&id)
}

#[uniffi::export]
pub fn extract_yt_video_id(raw_url: String) -> Option<String> {
    extract_youtube_video_id(&raw_url)
}

#[uniffi::export]
pub fn parse_yt_video_id_or_url(raw: String) -> Result<String, GuardianBridgeError> {
    parse_youtube_video_id_or_url(&raw).map_err(err_invalid)
}

#[uniffi::export]
pub fn is_yt_proxy_url(raw_url: String) -> bool {
    is_youtube_proxy_url(&raw_url)
}

#[uniffi::export]
pub fn is_yt_proxy_host(host: String) -> bool {
    is_youtube_proxy_host(&host)
}

#[uniffi::export]
pub fn expand_blocked_domains(
    user_domains: Vec<String>,
    youtube_guard_enabled: bool,
) -> Vec<String> {
    expand_effective_blocked_domains(&user_domains, youtube_guard_enabled)
}

#[uniffi::export]
pub fn youtube_proxy_domains() -> Vec<String> {
    YOUTUBE_PROXY_DOMAINS
        .iter()
        .map(|s| (*s).to_string())
        .collect()
}

#[uniffi::export]
pub fn youtube_infra_domains() -> Vec<String> {
    YOUTUBE_INFRA_DOMAINS
        .iter()
        .map(|s| (*s).to_string())
        .collect()
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct BudgetStatusDto {
    pub used_secs: u64,
    pub limit_secs: u64,
    pub window_secs: u64,
    pub window_started_at: Option<u64>,
    pub resets_at: Option<u64>,
    pub blocking_active: bool,
    pub override_video_id: Option<String>,
    pub override_available_at: Option<u64>,
    pub override_available: bool,
}

impl From<YoutubeBudgetStatus> for BudgetStatusDto {
    fn from(s: YoutubeBudgetStatus) -> Self {
        Self {
            used_secs: s.used_secs,
            limit_secs: s.limit_secs,
            window_secs: s.window_secs,
            window_started_at: s.window_started_at,
            resets_at: s.resets_at,
            blocking_active: s.blocking_active,
            override_video_id: s.override_video_id,
            override_available_at: s.override_available_at,
            override_available: s.override_available,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct BudgetUpdateDto {
    pub updated_budget_json: String,
    pub status: BudgetStatusDto,
}

#[uniffi::export]
pub fn yt_budget_default_json() -> String {
    serde_json::to_string(&YoutubeWatchBudget::default()).unwrap_or_else(|_| "{}".to_string())
}

#[uniffi::export]
pub fn yt_budget_status(
    budget_json: String,
    now_secs: u64,
) -> Result<BudgetStatusDto, GuardianBridgeError> {
    let budget: YoutubeWatchBudget = serde_json::from_str(&budget_json).map_err(err_invalid)?;
    Ok(budget.status_at(now_secs).into())
}

#[uniffi::export]
pub fn yt_budget_record_watch(
    budget_json: String,
    delta_secs: u64,
    now_secs: u64,
) -> Result<BudgetUpdateDto, GuardianBridgeError> {
    let mut budget: YoutubeWatchBudget = serde_json::from_str(&budget_json).map_err(err_invalid)?;
    budget.record_watch_secs(delta_secs, now_secs);
    let status = budget.status_at(now_secs).into();
    let updated_budget_json = serde_json::to_string(&budget).map_err(err_internal)?;
    Ok(BudgetUpdateDto {
        updated_budget_json,
        status,
    })
}

#[uniffi::export]
pub fn yt_budget_activate_override(
    budget_json: String,
    video_id_or_url: String,
    now_secs: u64,
) -> Result<BudgetUpdateDto, GuardianBridgeError> {
    let mut budget: YoutubeWatchBudget = serde_json::from_str(&budget_json).map_err(err_invalid)?;
    let video_id = parse_youtube_video_id_or_url(&video_id_or_url).map_err(err_invalid)?;
    budget
        .activate_override(&video_id, now_secs)
        .map_err(err_state)?;
    let status = budget.status_at(now_secs).into();
    let updated_budget_json = serde_json::to_string(&budget).map_err(err_internal)?;
    Ok(BudgetUpdateDto {
        updated_budget_json,
        status,
    })
}

#[uniffi::export]
pub fn yt_budget_is_video_overridden(
    budget_json: String,
    video_id: String,
    now_secs: u64,
) -> Result<bool, GuardianBridgeError> {
    let budget: YoutubeWatchBudget = serde_json::from_str(&budget_json).map_err(err_invalid)?;
    Ok(budget
        .status_at(now_secs)
        .is_video_overridden_at(&video_id, now_secs))
}

// ---------------------------------------------------------------------------
// Quote Challenge v2 Engine
// ---------------------------------------------------------------------------

#[uniffi::export]
pub fn challenge_dev_skip_enabled() -> bool {
    ENABLE_DEV_SKIP
}

#[uniffi::export]
pub fn challenge_inactivity_timeout_secs() -> u64 {
    SESSION_INACTIVITY_TIMEOUT_SECS
}

#[uniffi::export]
pub fn challenge_bank_quote_count() -> u32 {
    embedded_quote_bank().quotes.len() as u32
}

#[uniffi::export]
pub fn qotd_quote_json(
    year: i32,
    month: u32,
    day: u32,
    offset: i32,
) -> Result<String, GuardianBridgeError> {
    let bank = embedded_quote_bank();
    let day_num = days_from_civil(year as i64, month, day);
    let idx = select_quote_of_the_day_index(bank.quotes.len(), day_num, offset as isize)
        .ok_or_else(|| err_state("quote bank is empty"))?;
    let quote = &bank.quotes[idx];
    let val = serde_json::json!({
        "index": idx,
        "total_quotes": bank.quotes.len(),
        "day_num": day_num,
        "quote": quote,
    });
    serde_json::to_string(&val).map_err(err_internal)
}

fn parse_protected_action(
    action_kind: &str,
    target_value: String,
) -> Result<ProtectedAction, GuardianBridgeError> {
    match action_kind.trim().to_ascii_lowercase().as_str() {
        "pause" => {
            let mins = target_value.trim().parse::<u32>().unwrap_or(15);
            Ok(ProtectedAction::Pause { minutes: mins })
        }
        "remove_domain" | "remove_package" => Ok(ProtectedAction::RemoveDomain {
            domain: target_value,
        }),
        "remove_keyword" => Ok(ProtectedAction::RemoveKeyword {
            keyword: target_value,
        }),
        "remove_url_path" => Ok(ProtectedAction::RemoveUrlPath {
            url_path: target_value,
        }),
        "disable_youtube_guard" => Ok(ProtectedAction::DisableYoutubeGuard),
        "alarm_photo_skip" => Ok(ProtectedAction::AlarmPhotoSkip),
        "uninstall" => Ok(ProtectedAction::Uninstall),
        other => Err(err_invalid(format!(
            "Unsupported challenge action kind '{other}'"
        ))),
    }
}

#[uniffi::export]
pub fn challenge_start_session_json(
    action_kind: String,
    target_value: String,
    now_secs: u64,
) -> Result<String, GuardianBridgeError> {
    let action = parse_protected_action(&action_kind, target_value)?;
    let mut mgr = challenge_manager()
        .lock()
        .map_err(|_| err_internal("challenge manager lock poisoned"))?;
    let view = mgr.start_session_at(action, now_secs).map_err(err_state)?;
    serde_json::to_string(&view).map_err(err_internal)
}

#[uniffi::export]
pub fn challenge_start_exact_quote_session_json(
    action_kind: String,
    target_value: String,
    quote_count: u32,
    now_secs: u64,
) -> Result<String, GuardianBridgeError> {
    let action = parse_protected_action(&action_kind, target_value)?;
    let mut mgr = challenge_manager()
        .lock()
        .map_err(|_| err_internal("challenge manager lock poisoned"))?;
    let view = mgr
        .start_exact_count_session_at(action, quote_count.max(1) as usize, now_secs)
        .map_err(err_state)?;
    serde_json::to_string(&view).map_err(err_internal)
}

#[uniffi::export]
pub fn challenge_advance_json(
    session_id: String,
    submission_json: String,
    now_secs: u64,
) -> Result<String, GuardianBridgeError> {
    let submission: StepSubmission = serde_json::from_str(&submission_json).map_err(err_invalid)?;
    let mut mgr = challenge_manager()
        .lock()
        .map_err(|_| err_internal("challenge manager lock poisoned"))?;
    let outcome = mgr
        .advance_at(&session_id, submission, challenge_signing_key(), now_secs)
        .map_err(err_state)?;
    let value = match outcome {
        AdvanceOutcome::InProgress(view) => serde_json::json!({
            "status": "in_progress",
            "session": view,
        }),
        AdvanceOutcome::Completed {
            action,
            completed_quote_ids,
        } => serde_json::json!({
            "status": "completed",
            "action": action,
            "completed_quote_ids": completed_quote_ids,
        }),
    };
    serde_json::to_string(&value).map_err(err_internal)
}

#[uniffi::export]
pub fn verify_spoken_quote_json(
    expected_text: String,
    transcript: String,
    speech_duration_ms: u64,
    total_recording_ms: u64,
    reference_audio_duration_ms: Option<u64>,
    vad_speech_ratio: Option<f32>,
    engine_name: String,
) -> Result<String, GuardianBridgeError> {
    let output = TranscriptionOutput {
        transcript,
        speech_duration_ms,
        total_recording_ms,
        vad_speech_ratio,
        engine_name,
    };
    let result = verify_spoken_quote(
        &expected_text,
        reference_audio_duration_ms,
        &output,
        &SpeechVerifyConfig::default(),
    );
    serde_json::to_string(&result).map_err(err_internal)
}

// ---------------------------------------------------------------------------
// HMAC-SHA256 config sealing & stand-down state
// ---------------------------------------------------------------------------

#[uniffi::export]
pub fn hmac_generate_key_hex() -> Result<String, GuardianBridgeError> {
    let key = generate_key().map_err(err_internal)?;
    Ok(hex::encode(key))
}

#[uniffi::export]
pub fn hmac_sign_hex(key_hex: String, payload: String) -> Result<String, GuardianBridgeError> {
    let key = hex::decode(key_hex.trim()).map_err(err_invalid)?;
    Ok(compute_hmac_hex(&key, payload.as_bytes()))
}

#[uniffi::export]
pub fn hmac_verify(key_hex: String, payload: String, tag_hex: String) -> bool {
    let Ok(key) = hex::decode(key_hex.trim()) else {
        return false;
    };
    verify_hmac_hex(&key, payload.as_bytes(), &tag_hex)
}

#[uniffi::export]
pub fn default_config_json() -> String {
    serde_json::to_string(&BlocklistConfig::default()).unwrap_or_else(|_| "{}".to_string())
}

#[uniffi::export]
pub fn is_stand_down_active(stand_down_json: String, now_secs: u64) -> bool {
    let Ok(state) = serde_json::from_str::<StandDownState>(&stand_down_json) else {
        return false;
    };
    state.is_active(now_secs)
}

#[uniffi::export]
pub fn create_stand_down_json(
    mode: String,
    duration_secs: u64,
    reason: String,
) -> Result<String, GuardianBridgeError> {
    let parsed_mode = match mode.trim().to_ascii_lowercase().as_str() {
        "pause" => StandDownMode::Pause,
        "uninstall" => StandDownMode::Uninstall,
        other => return Err(err_invalid(format!("Invalid stand-down mode '{other}'"))),
    };
    let now = unix_now_secs();
    let nonce_bytes = generate_key().map_err(err_internal)?;
    let state = StandDownState {
        schema_version: 1,
        mode: parsed_mode,
        issued_at: now,
        expires_at: now.saturating_add(duration_secs),
        nonce: hex::encode(&nonce_bytes[..16]),
        reason,
    };
    serde_json::to_string(&state).map_err(err_internal)
}

// ---------------------------------------------------------------------------
// CatGuard pure rules + pre-translated classification + SQLite cache
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, uniffi::Record)]
pub struct CatGuardVerdictDto {
    pub block: bool,
    pub score: f32,
    pub reason: String,
    pub matched_rule: Option<String>,
    pub detected_language: Option<String>,
    pub was_translated: bool,
}

#[uniffi::export]
pub fn catguard_classify_video(
    rules_toml: String,
    video_id: String,
    channel_id: String,
    title: String,
    description: String,
    detected_language: Option<String>,
    translated_title: Option<String>,
    translated_description: Option<String>,
    decision_threshold: f32,
) -> Result<CatGuardVerdictDto, GuardianBridgeError> {
    let classifier = cached_catguard_classifier(&rules_toml)?;
    let input = ClassificationInput {
        metadata: VideoMetadata {
            video_id,
            channel_id,
            channel_name: String::new(),
            title,
            description,
            duration_sec: None,
            is_short: Some(false),
        },
        detected_language,
        translated_title,
        translated_description,
        allow_languages: vec!["it".to_string()],
        decision_threshold,
    };
    let outcome = classifier.classify(&input).map_err(err_internal)?;
    let matched_rule = match &outcome.reason {
        guardian_core::catguard::Reason::HardAllowlist { matched_rule } => {
            Some(matched_rule.clone())
        }
        guardian_core::catguard::Reason::AllowedLanguage { language } => {
            Some(format!("language:{language}"))
        }
        _ => None,
    };
    Ok(CatGuardVerdictDto {
        block: outcome.block,
        score: outcome.final_prob.unwrap_or(0.0),
        reason: format!("{:?}", outcome.reason),
        matched_rule,
        detected_language: outcome.details.detected_language,
        was_translated: outcome.details.was_translated,
    })
}

#[cfg(feature = "sqlite-cache")]
#[uniffi::export]
pub fn catguard_sqlite_cache_put_get_check(
    db_path: String,
    channel_id: String,
    bundle_version: String,
) -> Result<bool, GuardianBridgeError> {
    let cache = SqliteScoreCache::open(&db_path).map_err(err_internal)?;
    let entry = ChannelCacheEntry {
        channel_id: channel_id.clone(),
        bundle_version: bundle_version.clone(),
        cached_at: unix_now_secs() as i64,
        samples: Vec::new(),
        mean_logit: 0.0,
        std_logit: 0.0,
        frac_unproductive: 0.0,
    };
    cache.put(&entry).map_err(err_internal)?;
    let loaded = cache
        .get(&channel_id, &bundle_version)
        .map_err(err_internal)?;
    Ok(loaded.is_some())
}

// ---------------------------------------------------------------------------
// Guardian Alarm pure policy exports
// ---------------------------------------------------------------------------

#[uniffi::export]
pub fn alarm_cancel_lock_window_ms() -> u64 {
    ALARM_CANCEL_LOCK_WINDOW_MS
}

#[uniffi::export]
pub fn alarm_post_wakeup_block_ms() -> u64 {
    ALARM_POST_WAKEUP_BLOCK_MS
}

#[uniffi::export]
pub fn alarm_is_modification_locked(
    next_trigger_epoch_ms: u64,
    effective_now_epoch_ms: u64,
    runtime_active: bool,
) -> bool {
    is_alarm_modification_locked(next_trigger_epoch_ms, effective_now_epoch_ms, runtime_active)
}

#[uniffi::export]
pub fn alarm_post_wakeup_remaining_ms(
    block_until_epoch_ms: u64,
    effective_now_epoch_ms: u64,
) -> u64 {
    post_wakeup_block_remaining_ms(block_until_epoch_ms, effective_now_epoch_ms)
}

#[uniffi::export]
pub fn alarm_is_post_wakeup_block_active(
    block_until_epoch_ms: u64,
    effective_now_epoch_ms: u64,
) -> bool {
    is_post_wakeup_block_active(block_until_epoch_ms, effective_now_epoch_ms)
}

#[uniffi::export]
pub fn alarm_compute_reminder_slots_json(
    next_trigger_epoch_ms: u64,
    effective_now_epoch_ms: u64,
) -> String {
    let slots = compute_future_reminder_slots(next_trigger_epoch_ms, effective_now_epoch_ms);
    serde_json::to_string(&slots).unwrap_or_else(|_| "[]".to_string())
}
