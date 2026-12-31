use guardian_core::alarm::{
    compute_future_reminder_slots, is_alarm_modification_locked, is_post_wakeup_block_active,
    post_wakeup_block_remaining_ms, ALARM_CANCEL_LOCK_WINDOW_MS, ALARM_CHALLENGE_IDLE_TIMEOUT_MS,
    ALARM_IMPORTANT_DEEP_SLEEP_EXTRA_MS, ALARM_POST_WAKEUP_BLOCK_MS, ALARM_SNOOZE_DURATION_MS,
};
use guardian_core::catguard::{
    ChannelCacheEntry, ClassificationInput, RuleSet, SampledScore, ScoreCache, SqliteScoreCache,
    StubVideoClassifier, VideoClassifier, VideoMetadata,
};
use guardian_core::challenge::ProtectedAction;
use guardian_core::domain::normalize_domain;
use guardian_core::hmac_util::{compute_hmac_hex, generate_key, verify_hmac_hex};
use guardian_core::keywords::normalize_keyword;
use guardian_core::quote_challenge::{
    base_quote_count, days_from_civil, select_quote_of_the_day_index, AudioManifest,
    MicSkipExtraQuoteMode, QuoteBank, QuoteCategory, QuoteChallengeManager, RecentQuoteHistory,
    DEFAULT_PAUSE_BUMP_QUOTES, DEFAULT_PAUSE_MIN_QUOTES, DEFAULT_RECENT_HISTORY_SIZE,
    DEFAULT_SEGMENT_COOLDOWN_SECS, DEFAULT_UNINSTALL_QUOTES, SESSION_INACTIVITY_TIMEOUT_SECS,
};
use guardian_core::challenge::ChallengeActionKind;
use guardian_core::speech_verify::{verify_spoken_quote, SpeechVerifyConfig, TranscriptionOutput};
use guardian_core::url_path::{is_hidden_default_url_path, normalize_url_path, url_matches_path_rule};
use guardian_core::youtube::{
    expand_effective_blocked_domains, extract_youtube_video_id, is_youtube_proxy_url,
    YoutubeWatchBudget, DEFAULT_YT_BUDGET_WINDOW_SECS, DEFAULT_YT_OVERRIDE_COOLDOWN_SECS,
    DEFAULT_YT_UNPRODUCTIVE_LIMIT_SECS,
};

#[test]
fn android_core_normalizers_and_url_rules() {
    assert_eq!(normalize_domain("HTTPS://WWW.TikTok.com/").unwrap(), "tiktok.com");
    assert_eq!(normalize_keyword("  Doom  Scroll  ").unwrap(), "doom scroll");
    assert_eq!(
        normalize_url_path("https://www.instagram.com/Reels/xyz/?hl=en").unwrap(),
        "instagram.com/reels/xyz"
    );
    assert!(url_matches_path_rule(
        "https://instagram.com/reels/abc123",
        "instagram.com/reels"
    ));
    assert!(!url_matches_path_rule(
        "https://instagram.com/reelsextra",
        "instagram.com/reels"
    ));
}

#[test]
fn android_core_quote_bank_v2_policy_contract() {
    let bank = QuoteBank::embedded();
    assert_eq!(bank.schema_version, 2);
    assert_eq!(bank.quotes.len(), 338);
    assert_eq!(base_quote_count(&bank, ChallengeActionKind::RemoveDomain), 5);
    assert_eq!(base_quote_count(&bank, ChallengeActionKind::RemoveUrlPath), 5);
    assert_eq!(bank.policy.pause_min_quotes, DEFAULT_PAUSE_MIN_QUOTES);
    assert_eq!(bank.policy.pause_short_bump_quotes, DEFAULT_PAUSE_BUMP_QUOTES);
    assert_eq!(bank.policy.uninstall_quotes, DEFAULT_UNINSTALL_QUOTES);
    assert_eq!(bank.policy.segment_cooldown_seconds, DEFAULT_SEGMENT_COOLDOWN_SECS);
    assert_eq!(bank.policy.recent_history_size, DEFAULT_RECENT_HISTORY_SIZE);
    assert_eq!(
        bank.policy.mic_skip_extra_quote_mode,
        MicSkipExtraQuoteMode::OncePerSession
    );
    assert_eq!(SESSION_INACTIVITY_TIMEOUT_SECS, 300);

    let day = days_from_civil(2026, 12, 29);
    assert!(select_quote_of_the_day_index(bank.quotes.len(), day, 0).is_some());
    assert!(is_hidden_default_url_path("store.steampowered.com/adultonly"));
    assert!(is_youtube_proxy_url("https://yewtu.be/watch?v=dQw4w9WgXcQ"));
    let expanded = expand_effective_blocked_domains(&[], true);
    assert!(expanded.contains(&"yewtu.be".to_string()));
    assert!(!expanded.contains(&"youtube.com".to_string()));

    let mut mgr = QuoteChallengeManager::embedded(
        RecentQuoteHistory::new(75),
        AudioManifest::default(),
    );
    let session = mgr
        .start_session_at(ProtectedAction::Pause { minutes: 15 }, 1_000)
        .expect("pause session should start");
    assert!(
        session.total_quotes >= 4 && session.total_quotes <= 5,
        "pause must require 4 or 5 quotes"
    );
    assert_eq!(
        session.current_quote.category,
        QuoteCategory::Bible,
        "first quote must be Bible-first"
    );
}

#[test]
fn android_core_speech_verify_allows_none_vad_ratio() {
    let expected = "Discipline is choosing between what you want now and what you want most.";
    let output = TranscriptionOutput {
        transcript: expected.to_string(),
        speech_duration_ms: 4200,
        total_recording_ms: 4500,
        vad_speech_ratio: None, // Android SpeechRecognizer passes None
        engine_name: "android.speech.SpeechRecognizer".to_string(),
    };
    let res = verify_spoken_quote(expected, Some(4500), &output, &SpeechVerifyConfig::default());
    assert!(res.passed, "expected pass with vad_speech_ratio=None: {res:?}");
}

#[test]
fn android_core_youtube_budget_40m_6h_and_4d_override() {
    assert_eq!(
        extract_youtube_video_id("https://m.youtube.com/shorts/dQw4w9WgXcQ?feature=share"),
        Some("dQw4w9WgXcQ".to_string())
    );
    assert_eq!(DEFAULT_YT_UNPRODUCTIVE_LIMIT_SECS, 2400);
    assert_eq!(DEFAULT_YT_BUDGET_WINDOW_SECS, 21600);
    assert_eq!(DEFAULT_YT_OVERRIDE_COOLDOWN_SECS, 345600);

    let mut budget = YoutubeWatchBudget::default();
    let t0 = 1_700_000_000u64;
    for i in 0..40 {
        budget.record_watch_secs(60, t0 + i * 60);
    }
    let st = budget.status_at(t0 + 2400);
    assert!(st.blocking_active);
    assert!(st.override_available);

    budget.activate_override("dQw4w9WgXcQ", t0 + 2400).unwrap();
    let st2 = budget.status_at(t0 + 2401);
    assert!(st2.is_video_overridden_at("dQw4w9WgXcQ", t0 + 2401));
    assert!(!st2.override_available);
    assert!(budget
        .activate_override("abcdefghijk", t0 + 86400)
        .is_err());
}

#[test]
fn android_core_catguard_tier1_allow_it_and_sqlite_cache() {
    let rules_toml = include_str!("fixtures/rules.toml");
    let rules = RuleSet::from_str_toml(rules_toml).expect("rules.toml must parse");
    let classifier = StubVideoClassifier::new(rules);

    // Italian language bypass (allow_languages: ["it"])
    let it_verdict = classifier
        .classify(&ClassificationInput {
            metadata: VideoMetadata {
                video_id: "vid_it_0001".to_string(),
                channel_id: "UC_it".to_string(),
                channel_name: "Canale".to_string(),
                title: "Video divertente in italiano".to_string(),
                description: "Descrizione casuale".to_string(),
                duration_sec: Some(180),
                is_short: Some(false),
            },
            detected_language: Some("it".to_string()),
            translated_title: None,
            translated_description: None,
            allow_languages: vec!["it".to_string()],
            decision_threshold: 0.60,
        })
        .unwrap();
    assert!(!it_verdict.block);

    // Recipe/dish/exercise Tier-1 allowlist check
    for sample in [
        "Easy pasta recipe in 15 minutes",
        "Morning exercise routine for mobility",
    ] {
        let v = classifier
            .classify(&ClassificationInput {
                metadata: VideoMetadata {
                    video_id: "vid_allow_1".to_string(),
                    channel_id: "UC_cook".to_string(),
                    channel_name: "Kitchen".to_string(),
                    title: sample.to_string(),
                    description: "Step by step guide.".to_string(),
                    duration_sec: Some(300),
                    is_short: Some(false),
                },
                detected_language: Some("en".to_string()),
                translated_title: None,
                translated_description: None,
                allow_languages: vec!["it".to_string()],
                decision_threshold: 0.60,
            })
            .unwrap();
        assert!(!v.block, "expected Tier-1 allow for '{sample}', got {v:?}");
    }

    // 7-day SQLite channel cache round-trip
    let cache = SqliteScoreCache::open_in_memory().unwrap();
    let entry = ChannelCacheEntry {
        channel_id: "UC_cache_test".to_string(),
        bundle_version: "1.0.0".to_string(),
        cached_at: 1_700_000_000,
        samples: vec![SampledScore {
            video_id: "dQw4w9WgXcQ".to_string(),
            logit: 0.42,
        }],
        mean_logit: 0.42,
        std_logit: 0.0,
        frac_unproductive: 0.0,
    };
    cache.put(&entry).unwrap();
    let fetched = cache.get("UC_cache_test", "1.0.0").unwrap();
    assert!(fetched.is_some());
    assert_eq!(fetched.unwrap().channel_id, "UC_cache_test");
}

#[test]
fn android_core_hmac_tamper_detection() {
    let key = generate_key().unwrap();
    let payload = br#"{"blocked_packages":["com.twitter.android"]}"#;
    let tag = compute_hmac_hex(&key, payload);
    assert!(verify_hmac_hex(&key, payload, &tag));
    assert!(!verify_hmac_hex(&key, b"tampered", &tag));
}

#[test]
fn android_core_alarm_policy_contract() {
    assert_eq!(ALARM_CANCEL_LOCK_WINDOW_MS, 1_200_000);
    assert_eq!(ALARM_CHALLENGE_IDLE_TIMEOUT_MS, 120_000);
    assert_eq!(ALARM_SNOOZE_DURATION_MS, 600_000);
    assert_eq!(ALARM_IMPORTANT_DEEP_SLEEP_EXTRA_MS, 600_000);
    assert_eq!(ALARM_POST_WAKEUP_BLOCK_MS, 1_800_000);

    let trigger_ms = 1_800_000_000_000u64;
    assert!(!is_alarm_modification_locked(
        trigger_ms,
        trigger_ms - ALARM_CANCEL_LOCK_WINDOW_MS,
        false
    ));
    assert!(is_alarm_modification_locked(
        trigger_ms,
        trigger_ms - ALARM_CANCEL_LOCK_WINDOW_MS + 1,
        false
    ));
    assert!(is_alarm_modification_locked(
        trigger_ms,
        trigger_ms - 10 * 3_600_000,
        true
    ));

    let lock_until = 1_800_001_800_000u64;
    assert_eq!(post_wakeup_block_remaining_ms(lock_until, lock_until - 42_000), 42_000);
    assert!(is_post_wakeup_block_active(lock_until, lock_until - 1));
    assert!(!is_post_wakeup_block_active(lock_until, lock_until));

    let slots = compute_future_reminder_slots(trigger_ms, trigger_ms - 7 * 3_600_000);
    assert_eq!(
        slots.iter().map(|s| s.offset_hours).collect::<Vec<_>>(),
        vec![6, 2]
    );
}

#[test]
fn android_core_exact_quote_count_sessions() {
    let mut mgr = QuoteChallengeManager::embedded(
        RecentQuoteHistory::new(75),
        AudioManifest::default(),
    );
    for (action, count) in [
        (ProtectedAction::AlarmPhotoSkip, 2usize),
        (ProtectedAction::Pause { minutes: 15 }, 4usize),
        (ProtectedAction::Pause { minutes: 15 }, 7usize),
    ] {
        let session = mgr
            .start_exact_count_session_at(action, count, 1_000)
            .expect("exact count session should start");
        assert_eq!(session.total_quotes, count);
        assert_eq!(session.current_quote.category, QuoteCategory::Bible);
        assert!(!session.pause_bumped_to_five);
        if count >= 2 {
            assert_ne!(
                Some(&session.current_quote.id),
                session.next_quote_id.as_ref()
            );
        }
    }
}
