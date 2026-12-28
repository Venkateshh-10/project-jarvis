use super::*;
use jarvis_core::{IntelligenceLevel, TrustLevel};

/// Deterministic stub for SHA-256 inside CBMC so Kani verifies ALL policy control-flow
/// without unwinding 64 cryptographic compression rounds. Cryptographic collision resistance
/// of `sha2::Sha256` is assumed and tested separately by concrete unit tests & shared vectors.
fn stub_sha256_hex(_bytes: &[u8]) -> String {
    String::from("0123456789abcdef0123456789abcdef")
}

fn any_risk() -> RiskTier {
    match kani::any::<u8>() % 4 {
        0 => RiskTier::ReadOnly,
        1 => RiskTier::LocalReversible,
        2 => RiskTier::ExternalConsequential,
        _ => RiskTier::IrreversibleOrFinancial,
    }
}

fn any_trust() -> TrustLevel {
    match kani::any::<u8>() % 7 {
        0 => TrustLevel::OwnerDirect,
        1 => TrustLevel::OwnerApprovedWorkflow,
        2 => TrustLevel::UntrustedScreen,
        3 => TrustLevel::UntrustedNotification,
        4 => TrustLevel::UntrustedWeb,
        5 => TrustLevel::UntrustedDocument,
        _ => TrustLevel::UntrustedMcpPeer,
    }
}

fn any_profile() -> CapabilityProfile {
    match kani::any::<u8>() % 4 {
        0 => CapabilityProfile::StandardUnrooted,
        1 => CapabilityProfile::ShizukuAuthorized,
        2 => CapabilityProfile::AdbDevelopment,
        _ => CapabilityProfile::ManagedTestDevice,
    }
}

fn symbolic_proposal(risk: RiskTier, trust: TrustLevel, req: CapabilityProfile) -> ActionProposal {
    ActionProposal {
        action_id: String::from("a"),
        tool_id: String::from("t"),
        target_package: None,
        args: BTreeMap::new(),
        risk_tier: risk,
        trust_level: trust,
        source_level: IntelligenceLevel::Level2LocalLlm,
        preferred_strategy: None,
        required_profile: req,
        requires_unlocked_device: kani::any(),
        idempotency_key: None,
        raw_origin_text: None,
        confidence: 1.0,
    }
}

/// Property 1: Emergency stop always denies new evaluate() calls regardless of confirmation/risk/profile.
#[kani::proof]
#[kani::stub(jarvis_core::sha256_hex, stub_sha256_hex)]
#[kani::unwind(4)]
fn proof_emergency_stop_blocks_evaluate() {
    let stop = EmergencyStopController::new();
    let _ = stop.trigger();
    let kernel = PolicyKernel::new(PolicyConfig::default(), stop, String::from("s"));
    let p = symbolic_proposal(any_risk(), any_trust(), any_profile());
    let locked: bool = kani::any();
    let confirmed: bool = kani::any();
    let now: u64 = kani::any();
    let dec = kernel.evaluate(&p, locked, confirmed, now);
    assert!(matches!(dec, PolicyDecision::Deny { code, .. } if code == "emergency_stop"));
}

/// Property 2: No silent privilege escalation across CapabilityProfile levels.
#[kani::proof]
#[kani::stub(jarvis_core::sha256_hex, stub_sha256_hex)]
#[kani::unwind(4)]
fn proof_no_silent_profile_escalation() {
    let active = any_profile();
    let required = any_profile();
    kani::assume(required > active);
    let mut cfg = PolicyConfig::default();
    cfg.active_profile = active;
    let kernel = PolicyKernel::new(cfg, EmergencyStopController::new(), String::from("s"));
    let p = symbolic_proposal(any_risk(), any_trust(), required);
    let dec = kernel.evaluate(&p, kani::any(), kani::any(), kani::any());
    assert!(matches!(dec, PolicyDecision::Deny { .. }));
}

/// Property 3: Untrusted origins (screen, web, notification, doc, MCP) cannot trigger mutating actions without owner confirmation.
#[kani::proof]
#[kani::stub(jarvis_core::sha256_hex, stub_sha256_hex)]
#[kani::unwind(4)]
fn proof_untrusted_origin_cannot_trigger_mutating() {
    let trust = any_trust();
    kani::assume(trust.is_untrusted());
    let risk = any_risk();
    kani::assume(risk >= RiskTier::LocalReversible);
    let kernel = PolicyKernel::new(PolicyConfig::default(), EmergencyStopController::new(), String::from("s"));
    let p = symbolic_proposal(risk, trust, CapabilityProfile::StandardUnrooted);
    let dec = kernel.evaluate(&p, kani::any(), false, kani::any());
    assert!(matches!(dec, PolicyDecision::Deny { .. }));
}

/// Property 4: ExternalConsequential and IrreversibleOrFinancial never return Allow without owner confirmation (default config).
#[kani::proof]
#[kani::stub(jarvis_core::sha256_hex, stub_sha256_hex)]
#[kani::unwind(4)]
fn proof_restricted_actions_require_confirmation() {
    let risk = any_risk();
    kani::assume(risk >= RiskTier::ExternalConsequential);
    let kernel = PolicyKernel::new(PolicyConfig::default(), EmergencyStopController::new(), String::from("s"));
    let p = symbolic_proposal(risk, TrustLevel::OwnerDirect, CapabilityProfile::StandardUnrooted);
    let dec = kernel.evaluate(&p, kani::any(), false, kani::any());
    assert!(!matches!(dec, PolicyDecision::Allow { .. }));
}

/// Property 5: Irreversible/financial actions require fresh owner confirmation EVEN if listed in auto_approve_tools.
#[kani::proof]
#[kani::stub(jarvis_core::sha256_hex, stub_sha256_hex)]
#[kani::unwind(4)]
fn proof_irreversible_always_requires_confirmation() {
    let mut cfg = PolicyConfig::default();
    cfg.auto_approve_tools.insert(String::from("t"));
    let kernel = PolicyKernel::new(cfg, EmergencyStopController::new(), String::from("s"));
    let p = symbolic_proposal(
        RiskTier::IrreversibleOrFinancial,
        TrustLevel::OwnerDirect,
        CapabilityProfile::StandardUnrooted,
    );
    let dec = kernel.evaluate(&p, kani::any(), false, kani::any());
    assert!(!matches!(dec, PolicyDecision::Allow { .. }));
}

/// Property 6: Expired approval tokens can never pass validate_token().
#[kani::proof]
#[kani::stub(jarvis_core::sha256_hex, stub_sha256_hex)]
#[kani::unwind(4)]
fn proof_expired_token_rejected() {
    let stop = EmergencyStopController::new();
    let kernel = PolicyKernel::new(PolicyConfig::default(), stop.clone(), String::from("s"));
    let expires: u64 = kani::any();
    let now: u64 = kani::any();
    kani::assume(now > expires);
    let token = ScopedToken {
        token_id: String::from("tok"),
        tool_id: String::from("t"),
        action_id: String::from("a"),
        issued_at_ms: 0,
        expires_at_ms: expires,
        epoch: stop.current_epoch(),
        signature: String::from("sig"),
    };
    assert!(kernel.validate_token(&token, now).is_err());
}

/// Property 7: Tokens from an invalidated epoch (post-stop/reset) can never pass validate_token().
#[kani::proof]
#[kani::stub(jarvis_core::sha256_hex, stub_sha256_hex)]
#[kani::unwind(4)]
fn proof_stale_epoch_token_rejected() {
    let stop = EmergencyStopController::new();
    let old_epoch = stop.current_epoch();
    let _ = stop.trigger();
    let _ = stop.reset(); // Now active again, but epoch incremented!
    let kernel = PolicyKernel::new(PolicyConfig::default(), stop, String::from("s"));
    let token = ScopedToken {
        token_id: String::from("tok"),
        tool_id: String::from("t"),
        action_id: String::from("a"),
        issued_at_ms: 0,
        expires_at_ms: u64::MAX,
        epoch: old_epoch,
        signature: String::from("sig"),
    };
    assert!(kernel.validate_token(&token, 1).is_err());
}

/// Property 8: Device-locked state always denies unlocked-only actions regardless of confirmation.
#[kani::proof]
#[kani::stub(jarvis_core::sha256_hex, stub_sha256_hex)]
#[kani::unwind(4)]
fn proof_locked_device_denies_protected_actions() {
    let kernel = PolicyKernel::new(PolicyConfig::default(), EmergencyStopController::new(), String::from("s"));
    let mut p = symbolic_proposal(any_risk(), TrustLevel::OwnerDirect, CapabilityProfile::StandardUnrooted);
    p.requires_unlocked_device = true;
    let dec = kernel.evaluate(&p, true, kani::any(), kani::any());
    assert!(matches!(dec, PolicyDecision::Deny { code, .. } if code == "device_locked"));
}
