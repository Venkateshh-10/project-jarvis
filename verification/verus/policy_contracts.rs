use vstd::prelude::*;

verus! {

#[derive(PartialEq, Eq, Structural)]
pub enum RiskTier {
    ReadOnly,
    LocalReversible,
    ExternalConsequential,
    IrreversibleOrFinancial,
}

#[derive(PartialEq, Eq, Structural)]
pub enum Decision {
    Allow,
    RequireConfirmation,
    Deny,
}

pub open spec fn risk_rank(r: RiskTier) -> nat {
    match r {
        RiskTier::ReadOnly => 0,
        RiskTier::LocalReversible => 1,
        RiskTier::ExternalConsequential => 2,
        RiskTier::IrreversibleOrFinancial => 3,
    }
}

pub fn evaluate_policy(
    risk: RiskTier,
    untrusted_origin: bool,
    injection_detected: bool,
    req_profile: u8,
    active_profile: u8,
    device_locked: bool,
    requires_unlocked: bool,
    owner_confirmed: bool,
    emergency_stopped: bool,
    auto_approve: bool,
) -> (out: Decision)
    ensures
        emergency_stopped ==> out == Decision::Deny,
        req_profile > active_profile ==> out == Decision::Deny,
        (untrusted_origin && injection_detected) ==> out == Decision::Deny,
        (untrusted_origin && risk_rank(risk) >= 1 && !owner_confirmed) ==> out == Decision::Deny,
        (device_locked && requires_unlocked) ==> out == Decision::Deny,
        (risk_rank(risk) == 3 && !owner_confirmed) ==> out != Decision::Allow,
        (risk_rank(risk) == 2 && !owner_confirmed && !auto_approve) ==> out != Decision::Allow,
{
    if emergency_stopped {
        return Decision::Deny;
    }
    if req_profile > active_profile {
        return Decision::Deny;
    }
    if untrusted_origin && injection_detected {
        return Decision::Deny;
    }
    if untrusted_origin && (risk != RiskTier::ReadOnly) && !owner_confirmed {
        return Decision::Deny;
    }
    if device_locked && requires_unlocked {
        return Decision::Deny;
    }
    if risk == RiskTier::IrreversibleOrFinancial && !owner_confirmed {
        return Decision::RequireConfirmation;
    }
    if risk == RiskTier::ExternalConsequential && !owner_confirmed && !auto_approve {
        return Decision::RequireConfirmation;
    }
    Decision::Allow
}

pub fn validate_token(
    tok_epoch: u64,
    cur_epoch: u64,
    expires_at_ms: u64,
    now_ms: u64,
    emergency_stopped: bool,
) -> (ok: bool)
    ensures
        emergency_stopped ==> !ok,
        tok_epoch != cur_epoch ==> !ok,
        now_ms > expires_at_ms ==> !ok,
        (!emergency_stopped && tok_epoch == cur_epoch && now_ms <= expires_at_ms) ==> ok,
{
    if emergency_stopped { return false; }
    if tok_epoch != cur_epoch { return false; }
    if now_ms > expires_at_ms { return false; }
    true
}

pub fn can_auto_retry(risk: RiskTier, attempt: u32, max_retries: u32) -> (ok: bool)
    ensures
        risk_rank(risk) >= 2 ==> !ok,
        attempt >= max_retries ==> !ok,
{
    if risk == RiskTier::ExternalConsequential || risk == RiskTier::IrreversibleOrFinancial {
        return false;
    }
    attempt < max_retries
}

pub fn enqueue_sensitive_idempotent(already_committed: bool) -> (accepted: bool)
    ensures
        already_committed ==> !accepted,
        !already_committed ==> accepted,
{
    !already_committed
}

fn main() {}

} // verus!
