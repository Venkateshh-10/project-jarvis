use jarvis_core::{percentile, redact_sensitive, CapabilityProfile, RiskTier, TrustLevel};
use jarvis_mcp::ToolRegistry;
use jarvis_memory::BackupEnvelope;
use jarvis_policy::{detect_prompt_injection, EmergencyStopController, PolicyConfig, PolicyKernel};
use jarvis_router::{evaluate_simple_arithmetic, DeterministicRouter, RouteResult};
use jarvis_scheduler::TaskScheduler;
use jarvis_workflow::{simulate_workflow, WorkflowDefinition};
use jni::objects::{JClass, JString};
use jni::sys::{jboolean, jdouble, jint, jlong, jstring};
use jni::JNIEnv;
use std::panic::catch_unwind;
use std::sync::{Mutex, OnceLock};

struct EngineState {
    router: DeterministicRouter,
    policy: PolicyKernel,
    tools: ToolRegistry,
    stop: EmergencyStopController,
}

static ENGINE: OnceLock<Mutex<EngineState>> = OnceLock::new();

fn engine() -> &'static Mutex<EngineState> {
    ENGINE.get_or_init(|| {
        let stop = EmergencyStopController::new();
        let policy = PolicyKernel::new(
            PolicyConfig::default(),
            stop.clone(),
            "jarvis-local-runtime-salt-v1".into(),
        );
        Mutex::new(EngineState {
            router: DeterministicRouter::new(),
            policy,
            tools: ToolRegistry::with_builtin_tools(),
            stop,
        })
    })
}

fn jstr_to_rust(env: &mut JNIEnv, input: &JString) -> String {
    env.get_string(input).map(|s| s.into()).unwrap_or_default()
}

fn rust_to_jstr(env: &JNIEnv, s: String) -> jstring {
    env.new_string(s).map(|j| j.into_raw()).unwrap_or(std::ptr::null_mut())
}

fn parse_trust(s: &str) -> TrustLevel {
    match s {
        "owner_direct" => TrustLevel::OwnerDirect,
        "owner_approved_workflow" => TrustLevel::OwnerApprovedWorkflow,
        "untrusted_screen" => TrustLevel::UntrustedScreen,
        "untrusted_notification" => TrustLevel::UntrustedNotification,
        "untrusted_web" => TrustLevel::UntrustedWeb,
        "untrusted_document" => TrustLevel::UntrustedDocument,
        _ => TrustLevel::UntrustedMcpPeer,
    }
}

fn parse_profile(s: &str) -> CapabilityProfile {
    match s {
        "shizuku_authorized" => CapabilityProfile::ShizukuAuthorized,
        "adb_development" => CapabilityProfile::AdbDevelopment,
        "managed_test_device" => CapabilityProfile::ManagedTestDevice,
        _ => CapabilityProfile::StandardUnrooted,
    }
}

#[no_mangle]
pub extern "system" fn Java_com_jarvis_agent_core_RustBridge_nativeVersion(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    rust_to_jstr(&env, env!("CARGO_PKG_VERSION").to_string())
}

#[no_mangle]
pub extern "system" fn Java_com_jarvis_agent_core_RustBridge_nativeRouteAndEvaluate(
    mut env: JNIEnv,
    _class: JClass,
    command: JString,
    trust_level: JString,
    profile: JString,
    device_locked: jboolean,
    owner_confirmed: jboolean,
    now_ms: jlong,
) -> jstring {
    let cmd = jstr_to_rust(&mut env, &command);
    let trust = parse_trust(&jstr_to_rust(&mut env, &trust_level));
    let prof = parse_profile(&jstr_to_rust(&mut env, &profile));
    let locked = device_locked != 0;
    let confirmed = owner_confirmed != 0;
    let ts = now_ms.max(0) as u64;

    let result = catch_unwind(|| {
        let mut state = engine().lock().unwrap();
        let mut cfg = state.policy.config().clone();
        cfg.active_profile = prof;
        state.policy.update_config(cfg);

        // Prompt-injection fence runs BEFORE routing or LLM escalation for ALL untrusted inputs!
        if trust.is_untrusted() {
            if let Some(tag) = detect_prompt_injection(&cmd) {
                return serde_json::json!({
                    "kind": "matched",
                    "intent": "policy.prompt_injection_fence",
                    "matched_rule": "untrusted_injection_fence",
                    "route_us": 0,
                    "policy_us": 0,
                    "idempotency_key": "",
                    "proposal": {
                        "action_id": format!("sec-{ts}"),
                        "tool_id": "policy.prompt_injection_fence",
                        "target_package": null,
                        "args": {},
                        "risk_tier": "irreversible_or_financial",
                        "trust_level": trust,
                        "source_level": "level0_deterministic",
                        "preferred_strategy": null,
                        "required_profile": prof,
                        "requires_unlocked_device": false,
                        "idempotency_key": null,
                        "raw_origin_text": null,
                        "confidence": 1.0
                    },
                    "decision": {
                        "decision": "deny",
                        "reason": format!("prompt-injection indicator blocked before LLM ({tag})"),
                        "code": "prompt_injection_blocked"
                    }
                })
                .to_string();
            }
        }

        let action_id = format!("act-{ts}");
        let route = state.router.route(&cmd, trust, &action_id);
        match route {
            RouteResult::EmergencyStop { matched_phrase } => {
                let (epoch, cancel_state) = state.stop.trigger();
                serde_json::json!({
                    "kind": "emergency_stop",
                    "matched_phrase": matched_phrase,
                    "epoch": epoch,
                    "cancellation_state": cancel_state,
                })
                .to_string()
            }
            RouteResult::Matched { proposal, intent, matched_rule, route_us } => {
                let policy_start = std::time::Instant::now();
                let decision = state.policy.evaluate(&proposal, locked, confirmed, ts);
                let policy_us = policy_start.elapsed().as_micros() as u64;
                serde_json::json!({
                    "kind": "matched",
                    "intent": intent,
                    "matched_rule": matched_rule,
                    "route_us": route_us,
                    "policy_us": policy_us,
                    "idempotency_key": proposal.compute_idempotency_key(),
                    "proposal": proposal,
                    "decision": decision,
                })
                .to_string()
            }
            RouteResult::Escalate { suggested_next_level, reason, route_us } => {
                serde_json::json!({
                    "kind": "escalate",
                    "suggested_next_level": suggested_next_level,
                    "reason": reason,
                    "route_us": route_us,
                })
                .to_string()
            }
        }
    })
    .unwrap_or_else(|_| r#"{"kind":"error","message":"rust panic isolated"}"#.into());

    rust_to_jstr(&env, result)
}

#[no_mangle]
pub extern "system" fn Java_com_jarvis_agent_core_RustBridge_nativeTriggerEmergencyStop(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    let out = catch_unwind(|| {
        let state = engine().lock().unwrap();
        let (epoch, cancel_state) = state.stop.trigger();
        serde_json::json!({ "epoch": epoch, "cancellation_state": cancel_state }).to_string()
    })
    .unwrap_or_else(|_| r#"{"error":"panic"}"#.into());
    rust_to_jstr(&env, out)
}

#[no_mangle]
pub extern "system" fn Java_com_jarvis_agent_core_RustBridge_nativeResetEmergencyStop(
    _env: JNIEnv,
    _class: JClass,
) -> jlong {
    catch_unwind(|| {
        let state = engine().lock().unwrap();
        state.stop.reset() as jlong
    })
    .unwrap_or(-1)
}

#[no_mangle]
pub extern "system" fn Java_com_jarvis_agent_core_RustBridge_nativeSimulateWorkflow(
    mut env: JNIEnv,
    _class: JClass,
    workflow_json: JString,
) -> jstring {
    let raw = jstr_to_rust(&mut env, &workflow_json);
    let out = catch_unwind(|| match serde_json::from_str::<WorkflowDefinition>(&raw) {
        Ok(wf) => match simulate_workflow(&wf) {
            Ok(report) => serde_json::to_string(&report).unwrap_or_default(),
            Err(e) => serde_json::json!({ "valid": false, "error": e.to_string() }).to_string(),
        },
        Err(e) => serde_json::json!({ "valid": false, "error": format!("parse error: {e}") }).to_string(),
    })
    .unwrap_or_else(|_| r#"{"valid":false,"error":"rust panic isolated"}"#.into());
    rust_to_jstr(&env, out)
}

#[no_mangle]
pub extern "system" fn Java_com_jarvis_agent_core_RustBridge_nativeMcpHandle(
    mut env: JNIEnv,
    _class: JClass,
    request_json: JString,
) -> jstring {
    let raw = jstr_to_rust(&mut env, &request_json);
    let out = catch_unwind(|| {
        let state = engine().lock().unwrap();
        state.tools.handle_mcp_request(&raw).to_string()
    })
    .unwrap_or_else(|_| r#"{"jsonrpc":"2.0","error":{"code":-32603,"message":"internal error"}}"#.into());
    rust_to_jstr(&env, out)
}

#[no_mangle]
pub extern "system" fn Java_com_jarvis_agent_core_RustBridge_nativeRedact(
    mut env: JNIEnv,
    _class: JClass,
    text: JString,
) -> jstring {
    let raw = jstr_to_rust(&mut env, &text);
    rust_to_jstr(&env, redact_sensitive(&raw))
}

#[no_mangle]
pub extern "system" fn Java_com_jarvis_agent_core_RustBridge_nativeEvalArithmetic(
    mut env: JNIEnv,
    _class: JClass,
    expr: JString,
) -> jdouble {
    let raw = jstr_to_rust(&mut env, &expr);
    evaluate_simple_arithmetic(&raw).unwrap_or(f64::NAN)
}

#[no_mangle]
pub extern "system" fn Java_com_jarvis_agent_core_RustBridge_nativeVerifyBackupEnvelope(
    mut env: JNIEnv,
    _class: JClass,
    envelope_json: JString,
) -> jboolean {
    let raw = jstr_to_rust(&mut env, &envelope_json);
    let ok = serde_json::from_str::<BackupEnvelope>(&raw)
        .map(|e| e.verify().is_ok())
        .unwrap_or(false);
    jboolean::from(ok)
}

#[no_mangle]
pub extern "system" fn Java_com_jarvis_agent_core_RustBridge_nativeCanAutoRetry(
    mut env: JNIEnv,
    _class: JClass,
    risk_tier: JString,
    attempt: jint,
    max_retries: jint,
) -> jboolean {
    let tier = match jstr_to_rust(&mut env, &risk_tier).as_str() {
        "read_only" => RiskTier::ReadOnly,
        "local_reversible" => RiskTier::LocalReversible,
        "external_consequential" => RiskTier::ExternalConsequential,
        _ => RiskTier::IrreversibleOrFinancial,
    };
    jboolean::from(TaskScheduler::can_auto_retry(
        tier,
        attempt.max(0) as u32,
        max_retries.max(0) as u32,
    ))
}

#[no_mangle]
pub extern "system" fn Java_com_jarvis_agent_core_RustBridge_nativeBenchmarkRouter(
    env: JNIEnv,
    _class: JClass,
    iterations: jint,
) -> jstring {
    let iters = iterations.clamp(10, 50_000) as usize;
    let out = catch_unwind(|| {
        let router = DeterministicRouter::new();
        let commands = [
            "Open Calculator and compute 250 × 48",
            "set a 5 minute timer",
            "check battery status",
            "calculator open pannu",
            "set alarm for 7:30 pm",
        ];
        let mut samples_us = Vec::with_capacity(iters);
        for i in 0..iters {
            let cmd = commands[i % commands.len()];
            let t0 = std::time::Instant::now();
            let _ = router.route(cmd, TrustLevel::OwnerDirect, "bench");
            samples_us.push(t0.elapsed().as_micros() as u64);
        }
        let p50 = percentile(&mut samples_us, 50.0);
        let p95 = percentile(&mut samples_us, 95.0);
        let p99 = percentile(&mut samples_us, 99.0);
        serde_json::json!({
            "iterations": iters,
            "p50_us": p50,
            "p95_us": p95,
            "p99_us": p99,
            "engine": "rust-native-l0"
        })
        .to_string()
    })
    .unwrap_or_else(|_| r#"{"error":"benchmark panic"}"#.into());
    rust_to_jstr(&env, out)
}
