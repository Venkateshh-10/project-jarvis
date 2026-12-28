use jarvis_core::{
    ActionProposal, CapabilityProfile, IntelligenceLevel, RiskTier, TrustLevel,
};
use jarvis_policy::{EmergencyStopController, PolicyConfig, PolicyDecision, PolicyKernel};
use serde::Deserialize;
use std::collections::BTreeMap;

#[derive(Deserialize)]
struct VectorSuite {
    policy_vectors: Vec<PolicyVector>,
    token_vectors: Vec<TokenVector>,
}

#[derive(Deserialize)]
struct PolicyVector {
    id: String,
    tool_id: String,
    risk_tier: RiskTier,
    trust_level: TrustLevel,
    required_profile: CapabilityProfile,
    active_profile: CapabilityProfile,
    requires_unlocked_device: bool,
    device_locked: bool,
    owner_confirmed: bool,
    stopped: bool,
    #[serde(default)]
    auto_approve: bool,
    raw_origin_text: Option<String>,
    expected: String,
    expected_code: Option<String>,
}

#[derive(Deserialize)]
struct TokenVector {
    id: String,
    issued_at_ms: u64,
    ttl_ms: u64,
    check_at_ms: u64,
    stopped_after_mint: bool,
    reset_after_stop: bool,
    expected_valid: bool,
}

#[test]
fn shared_rattle_and_rust_policy_vectors_match() {
    let raw = include_str!("../../../../verification/shared_vectors/policy_vectors.json");
    let suite: VectorSuite = serde_json::from_str(raw).expect("valid vector suite json");

    for v in &suite.policy_vectors {
        let stop = EmergencyStopController::new();
        if v.stopped {
            let _ = stop.trigger();
        }
        let mut cfg = PolicyConfig::default();
        cfg.active_profile = v.active_profile;
        if v.auto_approve {
            cfg.auto_approve_tools.insert(v.tool_id.clone());
        }
        let kernel = PolicyKernel::new(cfg, stop, "vec-salt".into());
        let p = ActionProposal {
            action_id: v.id.clone(),
            tool_id: v.tool_id.clone(),
            target_package: None,
            args: BTreeMap::new(),
            risk_tier: v.risk_tier,
            trust_level: v.trust_level,
            source_level: IntelligenceLevel::Level2LocalLlm,
            preferred_strategy: None,
            required_profile: v.required_profile,
            requires_unlocked_device: v.requires_unlocked_device,
            idempotency_key: None,
            raw_origin_text: v.raw_origin_text.clone(),
            confidence: 1.0,
        };
        let dec = kernel.evaluate(&p, v.device_locked, v.owner_confirmed, 1_000);
        match (v.expected.as_str(), dec) {
            ("allow", PolicyDecision::Allow { .. }) => {}
            ("require_confirmation", PolicyDecision::RequireConfirmation { .. }) => {}
            ("deny", PolicyDecision::Deny { code, .. }) => {
                if let Some(ref ec) = v.expected_code {
                    assert_eq!(&code, ec, "vector {} wrong deny code", v.id);
                }
            }
            (exp, got) => panic!("vector {} mismatch: expected {exp}, got {got:?}", v.id),
        }
    }

    for tv in &suite.token_vectors {
        let stop = EmergencyStopController::new();
        let mut cfg = PolicyConfig::default();
        cfg.token_ttl_ms = tv.ttl_ms;
        let kernel = PolicyKernel::new(cfg, stop.clone(), "vec-salt".into());
        let p = ActionProposal {
            action_id: tv.id.clone(),
            tool_id: "device.battery_status".into(),
            target_package: None,
            args: BTreeMap::new(),
            risk_tier: RiskTier::ReadOnly,
            trust_level: TrustLevel::OwnerDirect,
            source_level: IntelligenceLevel::Level0Deterministic,
            preferred_strategy: None,
            required_profile: CapabilityProfile::StandardUnrooted,
            requires_unlocked_device: false,
            idempotency_key: None,
            raw_origin_text: None,
            confidence: 1.0,
        };
        let tok = match kernel.evaluate(&p, false, false, tv.issued_at_ms) {
            PolicyDecision::Allow { token } => token,
            other => panic!("token vector {} failed to mint: {other:?}", tv.id),
        };
        if tv.stopped_after_mint {
            let _ = stop.trigger();
        }
        if tv.reset_after_stop {
            let _ = stop.reset();
        }
        let valid = kernel.validate_token(&tok, tv.check_at_ms).is_ok();
        assert_eq!(valid, tv.expected_valid, "token vector {} validity mismatch", tv.id);
    }
}
