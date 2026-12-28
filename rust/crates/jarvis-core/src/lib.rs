use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::BTreeMap;
use thiserror::Error;

/// Unified typed error across all Jarvis Rust crates.
#[derive(Debug, Error, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub enum JarvisError {
    #[error("invalid input: {0}")]
    InvalidInput(String),
    #[error("policy denied: {0}")]
    PolicyDenied(String),
    #[error("confirmation required: {0}")]
    ConfirmationRequired(String),
    #[error("emergency stop active (epoch {0})")]
    EmergencyStopActive(u64),
    #[error("duplicate action suppressed for idempotency key: {0}")]
    DuplicateAction(String),
    #[error("capability unavailable: {0}")]
    CapabilityUnavailable(String),
    #[error("workflow error: {0}")]
    WorkflowError(String),
    #[error("scheduler conflict: {0}")]
    SchedulerConflict(String),
    #[error("schema validation error: {0}")]
    SchemaError(String),
    #[error("not found: {0}")]
    NotFound(String),
    #[error("serialization error: {0}")]
    Serialization(String),
}

/// Supported device capability profiles ordered from least to most privileged.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum CapabilityProfile {
    StandardUnrooted,
    ShizukuAuthorized,
    AdbDevelopment,
    ManagedTestDevice,
}

/// Universal Execution Engine strategies in dynamic priority order.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ExecutionStrategy {
    NativeSdk,
    IntentOrDeepLink,
    AppFunctionOrMcp,
    AccessibilityTree,
    OcrOrVisionFallback,
    ShizukuElevated,
    AuthenticatedAdb,
}

/// Risk tiers enforced independently of any LLM.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum RiskTier {
    /// Non-mutating reads (battery, time, UI inspection, search).
    ReadOnly,
    /// Reversible local actions (open app, set timer/alarm, volume, draft).
    LocalReversible,
    /// External side effects (send message/email, inline reply, call, upload).
    ExternalConsequential,
    /// Irreversible or financial actions (payment, delete, security/account edit).
    IrreversibleOrFinancial,
}

/// Provenance trust tag used to fence untrusted data against prompt injection.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum TrustLevel {
    OwnerDirect,
    OwnerApprovedWorkflow,
    UntrustedScreen,
    UntrustedNotification,
    UntrustedWeb,
    UntrustedDocument,
    UntrustedMcpPeer,
}

impl TrustLevel {
    pub fn is_untrusted(self) -> bool {
        !matches!(self, TrustLevel::OwnerDirect | TrustLevel::OwnerApprovedWorkflow)
    }
}

/// Intelligence tier responsible for producing an ActionProposal.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum IntelligenceLevel {
    Level0Deterministic,
    Level1LightweightMl,
    Level2LocalLlm,
    Level3CloudLlm,
}

/// Adaptive power/thermal mode.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum PowerMode {
    Performance,
    Balanced,
    Battery,
}

impl PowerMode {
    pub fn max_parallel_tasks(self) -> usize {
        match self {
            PowerMode::Performance => 4,
            PowerMode::Balanced => 2,
            PowerMode::Battery => 1,
        }
    }

    pub fn allow_local_llm(self) -> bool {
        !matches!(self, PowerMode::Battery)
    }
}

/// Explicit cancellation state distinguishing requested vs confirmed vs unconfirmed.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum CancellationState {
    None,
    CancellationRequested,
    CancellationConfirmed,
    CancellationUnconfirmed,
}

/// Typed action proposal emitted by L0/L1/L2/L3 before authorization.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ActionProposal {
    pub action_id: String,
    pub tool_id: String,
    pub target_package: Option<String>,
    pub args: BTreeMap<String, serde_json::Value>,
    pub risk_tier: RiskTier,
    pub trust_level: TrustLevel,
    pub source_level: IntelligenceLevel,
    pub preferred_strategy: Option<ExecutionStrategy>,
    pub required_profile: CapabilityProfile,
    pub requires_unlocked_device: bool,
    pub idempotency_key: Option<String>,
    pub raw_origin_text: Option<String>,
    pub confidence: f32,
}

impl ActionProposal {
    /// Computes a deterministic idempotency key from tool, package, and sorted args.
    pub fn compute_idempotency_key(&self) -> String {
        if let Some(ref existing) = self.idempotency_key {
            return existing.clone();
        }
        let payload = serde_json::json!({
            "tool_id": self.tool_id,
            "target_package": self.target_package,
            "args": self.args,
        });
        sha256_hex(payload.to_string().as_bytes())
    }
}

/// Timing breakdown across every stage of command execution.
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct StageTimings {
    pub stt_ms: u64,
    pub route_ms: u64,
    pub policy_ms: u64,
    pub plan_ms: u64,
    pub inference_ms: u64,
    pub exec_ms: u64,
    pub verify_ms: u64,
}

impl StageTimings {
    pub fn total_ms(&self) -> u64 {
        self.stt_ms
            + self.route_ms
            + self.policy_ms
            + self.plan_ms
            + self.inference_ms
            + self.exec_ms
            + self.verify_ms
    }
}

/// Verifiable execution receipt stored in the redacted local audit trail.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ActionReceipt {
    pub action_id: String,
    pub tool_id: String,
    pub strategy_used: Option<ExecutionStrategy>,
    pub status: String,
    pub committed: bool,
    pub verified: bool,
    pub cancellation_state: CancellationState,
    pub message: String,
    pub idempotency_key: String,
    pub timings: StageTimings,
    pub timestamp_ms: u64,
}

/// Runtime-detected device capability snapshot (never hardcoded claims).
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct DeviceProbeInfo {
    pub manufacturer: String,
    pub model: String,
    pub soc_model: String,
    pub abi: String,
    pub android_release: String,
    pub sdk_int: u32,
    pub hyperos_version: Option<String>,
    pub total_ram_bytes: u64,
    pub available_ram_bytes: u64,
    pub available_storage_bytes: u64,
    pub battery_percent: i32,
    pub thermal_status: u32,
    pub active_profile: CapabilityProfile,
    pub is_device_locked: bool,
}

/// Computes SHA-256 hex digest.
pub fn sha256_hex(bytes: &[u8]) -> String {
    let mut hasher = Sha256::new();
    hasher.update(bytes);
    hex::encode(hasher.finalize())
}

/// Redacts secrets, bearer tokens, OTPs, passwords, and long card-like numbers
/// before logging, auditing, exporting, or sending optional cloud context.
pub fn redact_sensitive(input: &str) -> String {
    let mut out = input.to_string();

    // Redact known key=value or key: value secret patterns case-insensitively.
    let secret_markers = [
        "api_key",
        "apikey",
        "authorization",
        "bearer",
        "password",
        "passwd",
        "secret",
        "token",
        "otp",
        "pin",
    ];

    for line in input.lines() {
        let lower = line.to_ascii_lowercase();
        for marker in &secret_markers {
            if *marker == "bearer" {
                let mut search_from = 0;
                while let Some(rel) = lower[search_from..].find("bearer ") {
                    let abs = search_from + rel + "bearer ".len();
                    let after = &line[abs..];
                    let trimmed = after.trim_start();
                    let val_end = trimmed
                        .find(|c: char| c.is_whitespace() || c == ',' || c == ';' || c == '"' || c == '}')
                        .unwrap_or(trimmed.len());
                    if val_end >= 4 {
                        out = out.replace(&trimmed[..val_end], "[REDACTED]");
                    }
                    search_from = abs;
                }
                continue;
            }
            let mut search_from = 0;
            while let Some(rel) = lower[search_from..].find(marker) {
                let idx = search_from + rel;
                let after_marker = &line[idx + marker.len()..];
                let ws_trimmed = after_marker.trim_start();
                if let Some(rest) = ws_trimmed.strip_prefix([':', '=']) {
                    let trimmed = rest.trim_start();
                    let val_end = trimmed
                        .find(|c: char| c.is_whitespace() || c == ',' || c == ';' || c == '"' || c == '}')
                        .unwrap_or(trimmed.len());
                    if val_end >= 3 {
                        let secret_slice = &trimmed[..val_end];
                        out = out.replace(secret_slice, "[REDACTED]");
                    }
                }
                search_from = idx + marker.len();
            }
        }
    }

    // Mask sk-... style API keys.
    out = mask_prefixed_tokens(&out, "sk-");
    out = mask_prefixed_tokens(&out, "gho_");
    out = mask_prefixed_tokens(&out, "ghp_");

    // Mask 13-19 consecutive digits (potential payment card numbers).
    let mut masked = String::with_capacity(out.len());
    let chars: Vec<char> = out.chars().collect();
    let mut i = 0;
    while i < chars.len() {
        if chars[i].is_ascii_digit() {
            let start = i;
            while i < chars.len() && chars[i].is_ascii_digit() {
                i += 1;
            }
            let len = i - start;
            if (13..=19).contains(&len) {
                masked.push_str("[REDACTED_NUMBER]");
            } else {
                for &c in &chars[start..i] {
                    masked.push(c);
                }
            }
        } else {
            masked.push(chars[i]);
            i += 1;
        }
    }
    masked
}

fn mask_prefixed_tokens(input: &str, prefix: &str) -> String {
    let mut result = String::with_capacity(input.len());
    let mut rest = input;
    while let Some(pos) = rest.find(prefix) {
        result.push_str(&rest[..pos]);
        let after = &rest[pos + prefix.len()..];
        let end = after
            .find(|c: char| !(c.is_ascii_alphanumeric() || c == '-' || c == '_'))
            .unwrap_or(after.len());
        if end >= 8 {
            result.push_str("[REDACTED_TOKEN]");
            rest = &after[end..];
        } else {
            result.push_str(prefix);
            rest = after;
        }
    }
    result.push_str(rest);
    result
}

/// Computes percentile (0.0..=100.0) on a slice of latency samples in ms.
pub fn percentile(samples: &mut [u64], p: f64) -> u64 {
    if samples.is_empty() {
        return 0;
    }
    samples.sort_unstable();
    let clamped = p.clamp(0.0, 100.0);
    let idx = ((clamped / 100.0) * ((samples.len() - 1) as f64)).floor() as usize;
    samples[idx.min(samples.len() - 1)]
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn redacts_secrets_and_card_numbers() {
        let raw = "Authorization: Bearer abcdef1234567890 api_key=sk-1234567890abcdef card 4111222233334444 otp=482910";
        let redacted = redact_sensitive(raw);
        assert!(!redacted.contains("abcdef1234567890"));
        assert!(!redacted.contains("sk-1234567890abcdef"));
        assert!(!redacted.contains("4111222233334444"));
        assert!(!redacted.contains("482910"));
        assert!(redacted.contains("[REDACTED]"));
        assert!(redacted.contains("[REDACTED_NUMBER]"));
    }

    #[test]
    fn idempotency_key_is_deterministic_across_insertion_order() {
        let mut args1 = BTreeMap::new();
        args1.insert("a".into(), serde_json::json!(1));
        args1.insert("b".into(), serde_json::json!("x"));
        let mut args2 = BTreeMap::new();
        args2.insert("b".into(), serde_json::json!("x"));
        args2.insert("a".into(), serde_json::json!(1));

        let p1 = ActionProposal {
            action_id: "1".into(),
            tool_id: "sms.send".into(),
            target_package: Some("com.android.mms".into()),
            args: args1,
            risk_tier: RiskTier::ExternalConsequential,
            trust_level: TrustLevel::OwnerDirect,
            source_level: IntelligenceLevel::Level0Deterministic,
            preferred_strategy: None,
            required_profile: CapabilityProfile::StandardUnrooted,
            requires_unlocked_device: true,
            idempotency_key: None,
            raw_origin_text: None,
            confidence: 1.0,
        };
        let mut p2 = p1.clone();
        p2.action_id = "2".into();
        p2.args = args2;

        assert_eq!(p1.compute_idempotency_key(), p2.compute_idempotency_key());
    }

    #[test]
    fn computes_percentiles() {
        let mut vals = vec![50, 10, 20, 40, 30, 100, 60, 70, 80, 90];
        assert_eq!(percentile(&mut vals, 50.0), 50);
        assert_eq!(percentile(&mut vals, 95.0), 90);
        assert_eq!(percentile(&mut vals, 100.0), 100);
        assert_eq!(percentile(&mut vals, 0.0), 10);
    }
}
