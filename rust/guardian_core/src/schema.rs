use std::time::{SystemTime, UNIX_EPOCH};

use serde::{Deserialize, Serialize};

pub const SCHEMA_VERSION: u32 = 1;
pub const DEFAULT_REELS_DAILY_LIMIT: u32 = 22;

/// Default Android package IDs blocked by Android Guardian.
pub const DEFAULT_BLOCKED_PACKAGES: &[&str] = &[
    "com.zhiliaoapp.musically", // TikTok (global)
    "com.ss.android.ugc.trill", // TikTok (Asia/alternate)
    "com.twitter.android",      // X / Twitter
    "com.reddit.frontpage",     // Reddit
];

fn default_true() -> bool {
    true
}

fn default_reels_limit() -> u32 {
    DEFAULT_REELS_DAILY_LIMIT
}

fn default_blocked_packages() -> Vec<String> {
    DEFAULT_BLOCKED_PACKAGES
        .iter()
        .map(|s| (*s).to_string())
        .collect()
}

pub fn unix_now_secs() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_secs()
}

/// Persisted blocklist configuration stored in app-private JSON and protected by HMAC-SHA256.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct BlocklistConfig {
    pub schema_version: u32,
    #[serde(default = "default_blocked_packages")]
    pub blocked_packages: Vec<String>,
    pub blocked_domains: Vec<String>,
    #[serde(default)]
    pub blocked_keywords: Vec<String>,
    #[serde(default)]
    pub blocked_url_paths: Vec<String>,
    #[serde(default = "default_true")]
    pub youtube_guard_enabled: bool,
    #[serde(default = "default_reels_limit")]
    pub reels_daily_limit: u32,
    pub paused_until: Option<u64>,
    pub updated_at: u64,
}

impl Default for BlocklistConfig {
    fn default() -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            blocked_packages: default_blocked_packages(),
            blocked_domains: Vec::new(),
            blocked_keywords: Vec::new(),
            blocked_url_paths: Vec::new(),
            youtube_guard_enabled: true,
            reels_daily_limit: DEFAULT_REELS_DAILY_LIMIT,
            paused_until: None,
            updated_at: unix_now_secs(),
        }
    }
}

impl BlocklistConfig {
    pub fn is_paused(&self, now: u64) -> bool {
        self.paused_until.map(|until| now < until).unwrap_or(false)
    }

    pub fn is_package_blocked(&self, package_name: &str, now: u64) -> bool {
        if self.is_paused(now) {
            return false;
        }
        let target = package_name.trim().to_ascii_lowercase();
        self.blocked_packages
            .iter()
            .any(|p| p.trim().to_ascii_lowercase() == target)
    }
}

/// Authorized stand-down mode persisted to disk (HMAC-signed).
#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum StandDownMode {
    Pause,
    Uninstall,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct StandDownState {
    pub schema_version: u32,
    pub mode: StandDownMode,
    pub issued_at: u64,
    pub expires_at: u64,
    pub nonce: String,
    pub reason: String,
}

impl StandDownState {
    pub fn is_active(&self, now: u64) -> bool {
        now >= self.issued_at && now < self.expires_at
    }
}
