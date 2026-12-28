use jarvis_core::{
    ActionProposal, CapabilityProfile, ExecutionStrategy, IntelligenceLevel, RiskTier, TrustLevel,
};
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

/// Outcome of the Level 0 deterministic router.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(tag = "outcome", rename_all = "snake_case")]
pub enum RouteResult {
    Matched {
        proposal: ActionProposal,
        intent: String,
        matched_rule: String,
        route_us: u64,
    },
    EmergencyStop {
        matched_phrase: String,
    },
    /// No deterministic match; escalate to L1/L2/L3 without crashing or faking.
    Escalate {
        suggested_next_level: IntelligenceLevel,
        reason: String,
        route_us: u64,
    },
}

/// Fast deterministic Level 0 command router. Zero LLM calls.
/// App package resolution is intentionally delegated to Android's dynamic `AppResolver`
/// (except owner-configured `custom_aliases`) so JARVIS works across any installed apps and OEMs.
pub struct DeterministicRouter {
    custom_aliases: BTreeMap<String, String>,
    cached_workflows: BTreeMap<String, String>,
}

impl Default for DeterministicRouter {
    fn default() -> Self {
        Self::new()
    }
}

impl DeterministicRouter {
    pub fn new() -> Self {
        Self {
            custom_aliases: BTreeMap::new(),
            cached_workflows: BTreeMap::new(),
        }
    }

    pub fn add_alias(&mut self, alias: String, target: String) {
        self.custom_aliases.insert(alias.to_ascii_lowercase(), target);
    }

    pub fn register_workflow_trigger(&mut self, phrase: String, workflow_id: String) {
        self.cached_workflows
            .insert(phrase.trim().to_ascii_lowercase(), workflow_id);
    }

    pub fn route(&self, raw_input: &str, trust_level: TrustLevel, action_id: &str) -> RouteResult {
        let start = std::time::Instant::now();
        let trimmed = raw_input.trim();
        let lower = normalize_command(trimmed);

        // 0. Emergency stop phrases (English + Tamil/Tanglish).
        let stop_phrases = [
            "jarvis stop",
            "emergency stop",
            "stop everything",
            "abort now",
            "cancel everything",
            "niruthu",
            "stop pannu",
            "நிறுத்து",
        ];
        for phrase in &stop_phrases {
            if lower == *phrase || lower.starts_with(phrase) {
                return RouteResult::EmergencyStop {
                    matched_phrase: (*phrase).to_string(),
                };
            }
        }

        // 1. Cached owner-approved workflows (Teach Once, Run Forever).
        if let Some(wf_id) = self.cached_workflows.get(&lower) {
            let mut args = BTreeMap::new();
            args.insert("workflow_id".into(), serde_json::json!(wf_id));
            return self.matched(
                action_id,
                "workflow.run",
                None,
                args,
                RiskTier::LocalReversible,
                trust_level,
                ExecutionStrategy::AppFunctionOrMcp,
                false,
                "workflow.cached",
                "cached_workflow_exact",
                start,
            );
        }

        // 2. Calculator math expression (e.g., "open calculator and compute 250 × 48", "calc 12*8").
        if let Some(expr) = extract_math_expression(&lower) {
            let mut args = BTreeMap::new();
            args.insert("expression".into(), serde_json::json!(expr));
            if let Some(val) = evaluate_simple_arithmetic(&expr) {
                args.insert("computed_result".into(), serde_json::json!(val));
            }
            return self.matched(
                action_id,
                "calculator.compute",
                None,
                args,
                RiskTier::LocalReversible,
                trust_level,
                ExecutionStrategy::NativeSdk,
                false,
                "calculator.compute",
                "math_expression_grammar",
                start,
            );
        }

        // 3. Timer commands (English + Tanglish: "set a 5 minute timer", "5 nimisham timer vai").
        if lower.contains("timer") {
            if let Some(seconds) = extract_duration_seconds(&lower) {
                let mut args = BTreeMap::new();
                args.insert("seconds".into(), serde_json::json!(seconds));
                args.insert("label".into(), serde_json::json!("Jarvis Timer"));
                return self.matched(
                    action_id,
                    "clock.set_timer",
                    None,
                    args,
                    RiskTier::LocalReversible,
                    trust_level,
                    ExecutionStrategy::IntentOrDeepLink,
                    false,
                    "clock.set_timer",
                    "timer_grammar",
                    start,
                );
            }
        }

        // 4. Alarm commands (e.g. "set alarm for 7:30 am", "alarm vai 6:00").
        if lower.contains("alarm") {
            if let Some((hour, minute)) = extract_time_hh_mm(&lower) {
                let mut args = BTreeMap::new();
                args.insert("hour".into(), serde_json::json!(hour));
                args.insert("minute".into(), serde_json::json!(minute));
                args.insert("label".into(), serde_json::json!("Jarvis Alarm"));
                return self.matched(
                    action_id,
                    "clock.set_alarm",
                    None,
                    args,
                    RiskTier::LocalReversible,
                    trust_level,
                    ExecutionStrategy::IntentOrDeepLink,
                    false,
                    "clock.set_alarm",
                    "alarm_grammar",
                    start,
                );
            }
        }

        let is_analytical = lower.starts_with("compare ")
            || lower.starts_with("explain ")
            || lower.starts_with("why ")
            || lower.starts_with("analyze ")
            || lower.starts_with("summarize ");
        let is_compound = lower.contains(" and ")
            || lower.contains(" then ")
            || lower.contains(',')
            || lower.contains(';');
        let is_concise = lower.split_whitespace().count() <= 7 && !is_analytical && !is_compound;

        // 5. Device status / battery / storage / thermal queries.
        if is_concise && (lower.contains("battery") || lower.contains("charge") || lower.contains("charging")) {
            return self.matched(
                action_id,
                "device.battery_status",
                None,
                BTreeMap::new(),
                RiskTier::ReadOnly,
                trust_level,
                ExecutionStrategy::NativeSdk,
                false,
                "device.battery_status",
                "battery_status_grammar",
                start,
            );
        }

        if lower.contains("torch") || lower.contains("flashlight") || lower.contains("flash light") {
            let enable = !(lower.contains("off") || lower.contains("disable") || lower.contains("niruthu"));
            let mut args = BTreeMap::new();
            args.insert("enabled".into(), serde_json::json!(enable));
            return self.matched(
                action_id,
                "hardware.torch",
                None,
                args,
                RiskTier::LocalReversible,
                trust_level,
                ExecutionStrategy::NativeSdk,
                false,
                "hardware.torch",
                "torch_grammar",
                start,
            );
        }

        // 6. Calendar lookup / synthetic event check.
        if lower.contains("calendar") || lower.contains("next event") || lower.contains("my events") {
            let mut args = BTreeMap::new();
            args.insert("query".into(), serde_json::json!(trimmed));
            return self.matched(
                action_id,
                "calendar.list_events",
                None,
                args,
                RiskTier::ReadOnly,
                trust_level,
                ExecutionStrategy::NativeSdk,
                true,
                "calendar.list_events",
                "calendar_query_grammar",
                start,
            );
        }

        // 7. Notifications read / inline reply (ExternalConsequential for replies!).
        if lower.contains("reply") && lower.contains("notification") {
            let mut args = BTreeMap::new();
            args.insert("reply_text".into(), serde_json::json!(extract_quoted_or_after(&lower, "with").unwrap_or_default()));
            return self.matched(
                action_id,
                "notification.inline_reply",
                None,
                args,
                RiskTier::ExternalConsequential,
                trust_level,
                ExecutionStrategy::NativeSdk,
                true,
                "notification.inline_reply",
                "notification_reply_grammar",
                start,
            );
        }
        if lower.contains("notifications") || lower.contains("read notification") {
            return self.matched(
                action_id,
                "notification.list",
                None,
                BTreeMap::new(),
                RiskTier::ReadOnly,
                trust_level,
                ExecutionStrategy::NativeSdk,
                true,
                "notification.list",
                "notification_list_grammar",
                start,
            );
        }

        // 8. Global navigation actions.
        for (phrase, action) in [
            ("go home", "HOME"),
            ("home screen", "HOME"),
            ("go back", "BACK"),
            ("open recents", "RECENTS"),
            ("recent apps", "RECENTS"),
            ("quick settings", "QUICK_SETTINGS"),
        ] {
            if lower == phrase || lower == format!("jarvis {phrase}") {
                let mut args = BTreeMap::new();
                args.insert("global_action".into(), serde_json::json!(action));
                return self.matched(
                    action_id,
                    "system.global_action",
                    None,
                    args,
                    RiskTier::LocalReversible,
                    trust_level,
                    ExecutionStrategy::AccessibilityTree,
                    true,
                    "system.global_action",
                    "global_action_grammar",
                    start,
                );
            }
        }

        // 9. Dynamic app launch (English + Tanglish "open X" / "launch X" / "X open pannu" / "X thiru").
        // Only matches concise single-app requests (never compound goals or prose sentences),
        // passing `app_name` with `target_package = None` so Android's `AppResolver` resolves ANY
        // installed app dynamically (including DocumentsUI fallback for Files).
        if !lower.contains(" and ")
            && !lower.contains(" then ")
            && !lower.contains(',')
            && !lower.contains(';')
            && !lower.contains("http://")
            && !lower.contains("https://")
        {
            if let Some(app_name) = extract_app_launch_target(&lower) {
                let words: Vec<&str> = app_name.split_whitespace().collect();
                let is_prose_or_generic = words.is_empty()
                    || words.len() > 4
                    || matches!(words[0], "it" | "this" | "that" | "a" | "an" | "my" | "the" | "some" | "new" | "url" | "link" | "website" | "page");
                if !is_prose_or_generic {
                    let pkg = self.resolve_app(&app_name);
                    let mut args = BTreeMap::new();
                    args.insert("app_name".into(), serde_json::json!(app_name));
                    if let Some(ref p) = pkg {
                        args.insert("package".into(), serde_json::json!(p));
                    }
                    let rule = if pkg.is_some() {
                        "app_launch_custom_alias"
                    } else {
                        "app_launch_dynamic"
                    };
                    return self.matched(
                        action_id,
                        "app.launch",
                        pkg,
                        args,
                        RiskTier::LocalReversible,
                        trust_level,
                        ExecutionStrategy::IntentOrDeepLink,
                        true,
                        "app.launch",
                        rule,
                        start,
                    );
                }
            }
        }

        // 10. SMS / Send message detection (routes safely with ExternalConsequential risk tier).
        if lower.starts_with("send sms ") || lower.starts_with("text ") || lower.starts_with("message ") {
            let mut args = BTreeMap::new();
            args.insert("raw_command".into(), serde_json::json!(trimmed));
            return self.matched(
                action_id,
                "comm.send_message",
                None,
                args,
                RiskTier::ExternalConsequential,
                trust_level,
                ExecutionStrategy::IntentOrDeepLink,
                true,
                "comm.send_message",
                "message_intent_grammar",
                start,
            );
        }

        // 11. Volume / DND / Brightness.
        if lower.contains("volume") {
            let mut args = BTreeMap::new();
            let dir = if lower.contains("mute") {
                "mute"
            } else if lower.contains("up") || lower.contains("increase") || lower.contains("higher") {
                "up"
            } else if lower.contains("down") || lower.contains("decrease") || lower.contains("lower") {
                "down"
            } else {
                "get"
            };
            args.insert("direction".into(), serde_json::json!(dir));
            let risk = if dir == "get" { RiskTier::ReadOnly } else { RiskTier::LocalReversible };
            return self.matched(
                action_id,
                "device.volume",
                None,
                args,
                risk,
                trust_level,
                ExecutionStrategy::NativeSdk,
                false,
                "device.volume",
                "volume_grammar",
                start,
            );
        }

        if lower.contains("do not disturb") || lower == "dnd on" || lower == "dnd off" {
            let enable = !lower.contains("off");
            let mut args = BTreeMap::new();
            args.insert("enabled".into(), serde_json::json!(enable));
            return self.matched(
                action_id,
                "device.dnd",
                None,
                args,
                RiskTier::LocalReversible,
                trust_level,
                ExecutionStrategy::NativeSdk,
                false,
                "device.dnd",
                "dnd_grammar",
                start,
            );
        }

        if is_concise && (lower.contains("read screen") || lower.contains("what is on screen") || lower.contains("inspect screen")) {
            return self.matched(
                action_id,
                "ui.inspect_tree",
                None,
                BTreeMap::new(),
                RiskTier::ReadOnly,
                trust_level,
                ExecutionStrategy::AccessibilityTree,
                true,
                "ui.inspect_tree",
                "screen_inspect_grammar",
                start,
            );
        }

        // 12. Connectivity, brightness, ringer, settings shortcuts.
        if is_concise && (lower.contains("connectivity") || lower.contains("network status") || lower == "wifi status" || lower == "bluetooth status") {
            return self.matched(
                action_id, "device.connectivity", None, BTreeMap::new(),
                RiskTier::ReadOnly, trust_level, ExecutionStrategy::NativeSdk, false,
                "device.connectivity", "connectivity_grammar", start,
            );
        }
        if is_concise && (lower.contains("list apps") || lower.contains("installed apps") || lower.contains("discover apps")) {
            return self.matched(
                action_id, "app.discover", None, BTreeMap::new(),
                RiskTier::ReadOnly, trust_level, ExecutionStrategy::NativeSdk, true,
                "app.discover", "app_discover_grammar", start,
            );
        }
        if is_concise && lower.contains("brightness") {
            let mut args = BTreeMap::new();
            let level = lower.split_whitespace().find_map(|t| t.trim_end_matches('%').parse::<u32>().ok());
            args.insert("level".into(), serde_json::json!(level.map(|v| v.min(100).to_string()).unwrap_or_else(|| "get".into())));
            let risk = if level.is_some() { RiskTier::LocalReversible } else { RiskTier::ReadOnly };
            return self.matched(
                action_id, "device.brightness", None, args,
                risk, trust_level, ExecutionStrategy::NativeSdk, false,
                "device.brightness", "brightness_grammar", start,
            );
        }
        if is_concise && (lower.contains("vibrate") || lower.contains("silent mode") || lower.contains("ringer")) {
            let mode = if lower.contains("vibrate") { "vibrate" } else if lower.contains("silent") { "silent" } else { "normal" };
            let mut args = BTreeMap::new();
            args.insert("mode".into(), serde_json::json!(mode));
            return self.matched(
                action_id, "device.ringer_mode", None, args,
                RiskTier::LocalReversible, trust_level, ExecutionStrategy::NativeSdk, false,
                "device.ringer_mode", "ringer_mode_grammar", start,
            );
        }
        for (kw, section) in [
            ("wifi settings", "wifi"),
            ("bluetooth settings", "bluetooth"),
            ("nfc settings", "nfc"),
            ("display settings", "display"),
            ("battery settings", "battery"),
            ("accessibility settings", "accessibility"),
            ("notification settings", "notifications"),
        ] {
            if lower.contains(kw) {
                let mut args = BTreeMap::new();
                args.insert("section".into(), serde_json::json!(section));
                return self.matched(
                    action_id, "device.settings_open", Some("com.android.settings".into()), args,
                    RiskTier::LocalReversible, trust_level, ExecutionStrategy::IntentOrDeepLink, true,
                    "device.settings_open", "settings_section_grammar", start,
                );
            }
        }

        // 13. Browser URL, dialer, email, contacts, files, clipboard, sensors, UI actions.
        if let Some(url) = extract_url(trimmed) {
            let mut args = BTreeMap::new();
            args.insert("url".into(), serde_json::json!(url));
            return self.matched(
                action_id, "browser.open_url", None, args,
                RiskTier::LocalReversible, trust_level, ExecutionStrategy::IntentOrDeepLink, true,
                "browser.open_url", "url_grammar", start,
            );
        }
        if let Some(target) = lower.strip_prefix("call ").or_else(|| lower.strip_prefix("dial ")) {
            let mut args = BTreeMap::new();
            args.insert("target".into(), serde_json::json!(target.trim()));
            return self.matched(
                action_id, "comm.dial", None, args,
                RiskTier::LocalReversible, trust_level, ExecutionStrategy::IntentOrDeepLink, true,
                "comm.dial", "dial_grammar", start,
            );
        }
        if let Some(q) = lower.strip_prefix("find contact ").or_else(|| lower.strip_prefix("search contact ")) {
            let mut args = BTreeMap::new();
            args.insert("query".into(), serde_json::json!(q.trim()));
            return self.matched(
                action_id, "contacts.search", None, args,
                RiskTier::ReadOnly, trust_level, ExecutionStrategy::NativeSdk, true,
                "contacts.search", "contacts_search_grammar", start,
            );
        }
        if let Some(q) = lower.strip_prefix("find file ").or_else(|| lower.strip_prefix("search file ")) {
            let mut args = BTreeMap::new();
            args.insert("query".into(), serde_json::json!(q.trim()));
            return self.matched(
                action_id, "files.search", None, args,
                RiskTier::ReadOnly, trust_level, ExecutionStrategy::NativeSdk, true,
                "files.search", "files_search_grammar", start,
            );
        }
        if is_concise && (lower.contains("read clipboard") || lower == "clipboard") {
            return self.matched(
                action_id, "clipboard.read", None, BTreeMap::new(),
                RiskTier::ReadOnly, trust_level, ExecutionStrategy::NativeSdk, true,
                "clipboard.read", "clipboard_read_grammar", start,
            );
        }
        if let Some(txt) = trimmed.strip_prefix("copy ").or_else(|| trimmed.strip_prefix("Copy ")) {
            let mut args = BTreeMap::new();
            args.insert("text".into(), serde_json::json!(txt.trim()));
            return self.matched(
                action_id, "clipboard.write", None, args,
                RiskTier::LocalReversible, trust_level, ExecutionStrategy::NativeSdk, true,
                "clipboard.write", "clipboard_write_grammar", start,
            );
        }
        if is_concise && (lower.contains("sensors") || lower.contains("ir blaster")) {
            return self.matched(
                action_id, "sensors.snapshot", None, BTreeMap::new(),
                RiskTier::ReadOnly, trust_level, ExecutionStrategy::NativeSdk, false,
                "sensors.snapshot", "sensors_grammar", start,
            );
        }
        if is_concise && (lower == "scroll down" || lower == "scroll up") {
            let dir = if lower.contains("up") { "backward" } else { "forward" };
            let mut args = BTreeMap::new();
            args.insert("direction".into(), serde_json::json!(dir));
            return self.matched(
                action_id, "ui.scroll", None, args,
                RiskTier::LocalReversible, trust_level, ExecutionStrategy::AccessibilityTree, true,
                "ui.scroll", "ui_scroll_grammar", start,
            );
        }
        if is_concise && (lower == "swipe up" || lower == "swipe down" || lower == "swipe left" || lower == "swipe right") {
            let dir = lower.strip_prefix("swipe ").unwrap_or("up");
            let mut args = BTreeMap::new();
            args.insert("direction".into(), serde_json::json!(dir));
            return self.matched(
                action_id, "ui.swipe", None, args,
                RiskTier::LocalReversible, trust_level, ExecutionStrategy::AccessibilityTree, true,
                "ui.swipe", "ui_swipe_grammar", start,
            );
        }
        if let Some(sel) = trimmed.strip_prefix("tap ").or_else(|| trimmed.strip_prefix("Tap ")) {
            let mut args = BTreeMap::new();
            args.insert("selector".into(), serde_json::json!(sel.trim()));
            return self.matched(
                action_id, "ui.tap_node", None, args,
                RiskTier::LocalReversible, trust_level, ExecutionStrategy::AccessibilityTree, true,
                "ui.tap_node", "ui_tap_grammar", start,
            );
        }
        if let Some(txt) = trimmed.strip_prefix("type ").or_else(|| trimmed.strip_prefix("Type ")) {
            let mut args = BTreeMap::new();
            args.insert("text".into(), serde_json::json!(txt.trim()));
            return self.matched(
                action_id, "ui.type_text", None, args,
                RiskTier::LocalReversible, trust_level, ExecutionStrategy::AccessibilityTree, true,
                "ui.type_text", "ui_type_grammar", start,
            );
        }
        if is_concise && (lower.contains("shizuku") || lower.contains("privilege profile")) {
            return self.matched(
                action_id, "shizuku.status", None, BTreeMap::new(),
                RiskTier::ReadOnly, trust_level, ExecutionStrategy::ShizukuElevated, false,
                "shizuku.status", "shizuku_status_grammar", start,
            );
        }
        if is_concise && (lower.contains("device health") || lower.contains("device info") || lower.contains("system specs")) {
            return self.matched(
                action_id, "device.health_probe", None, BTreeMap::new(),
                RiskTier::ReadOnly, trust_level, ExecutionStrategy::NativeSdk, false,
                "device.health_probe", "device_health_grammar", start,
            );
        }
        if is_concise && (lower == "play" || lower == "pause" || lower == "pause music" || lower == "next track" || lower == "previous track") {
            let act = if lower.contains("next") { "next" } else if lower.contains("prev") { "previous" } else if lower.contains("pause") { "pause" } else { "play" };
            let mut args = BTreeMap::new();
            args.insert("action".into(), serde_json::json!(act));
            return self.matched(
                action_id, "media.control", None, args,
                RiskTier::LocalReversible, trust_level, ExecutionStrategy::NativeSdk, false,
                "media.control", "media_control_grammar", start,
            );
        }

        // Level 1 lightweight local semantic intent matcher (zero LLM, high precision threshold).
        if is_concise {
            if let Some((intent, tool_id, risk, strategy)) = classify_l1_similarity(&lower) {
                return self.matched(
                    action_id, tool_id, None, BTreeMap::new(),
                    risk, trust_level, strategy, matches!(strategy, ExecutionStrategy::AccessibilityTree),
                    intent, "l1_local_similarity", start,
                );
            }
        }

        RouteResult::Escalate {
            suggested_next_level: if trimmed.split_whitespace().count() <= 8 {
                IntelligenceLevel::Level1LightweightMl
            } else {
                IntelligenceLevel::Level2LocalLlm
            },
            reason: "no deterministic Level 0 grammar match".into(),
            route_us: start.elapsed().as_micros() as u64,
        }
    }

    #[allow(clippy::too_many_arguments)]
    fn matched(
        &self,
        action_id: &str,
        tool_id: &str,
        target_package: Option<String>,
        args: BTreeMap<String, serde_json::Value>,
        risk_tier: RiskTier,
        trust_level: TrustLevel,
        preferred_strategy: ExecutionStrategy,
        requires_unlocked_device: bool,
        intent: &str,
        matched_rule: &str,
        start: std::time::Instant,
    ) -> RouteResult {
        let proposal = ActionProposal {
            action_id: action_id.to_string(),
            tool_id: tool_id.to_string(),
            target_package,
            args,
            risk_tier,
            trust_level,
            source_level: IntelligenceLevel::Level0Deterministic,
            preferred_strategy: Some(preferred_strategy),
            required_profile: CapabilityProfile::StandardUnrooted,
            requires_unlocked_device,
            idempotency_key: None,
            raw_origin_text: None,
            confidence: 1.0,
        };
        RouteResult::Matched {
            proposal,
            intent: intent.to_string(),
            matched_rule: matched_rule.to_string(),
            route_us: start.elapsed().as_micros() as u64,
        }
    }

    fn resolve_app(&self, query: &str) -> Option<String> {
        let q = query.trim().to_ascii_lowercase();
        if let Some(target) = self.custom_aliases.get(&q) {
            return Some(target.clone());
        }
        // Fuzzy match owner-configured custom aliases only; installed apps are resolved dynamically in Kotlin AppResolver.
        if q.len() >= 4 {
            let mut best: Option<(&str, usize)> = None;
            for (alias, pkg) in &self.custom_aliases {
                let d = levenshtein(&q, alias);
                if d <= 2 && best.map(|(_, bd)| d < bd).unwrap_or(true) {
                    best = Some((pkg.as_str(), d));
                }
            }
            if let Some((pkg, _)) = best {
                return Some(pkg.to_string());
            }
        }
        None
    }
}

fn normalize_command(input: &str) -> String {
    input
        .to_ascii_lowercase()
        .replace('×', "*")
        .replace('÷', "/")
        .replace('−', "-")
        .replace("hey jarvis", "")
        .replace("ok jarvis", "")
        .replace("please", "")
        .split_whitespace()
        .collect::<Vec<_>>()
        .join(" ")
}

fn extract_app_launch_target(lower: &str) -> Option<String> {
    if let Some(rest) = lower.strip_prefix("open ") {
        return Some(rest.split(" and ").next().unwrap_or(rest).trim().to_string());
    }
    if let Some(rest) = lower.strip_prefix("launch ") {
        return Some(rest.split(" and ").next().unwrap_or(rest).trim().to_string());
    }
    if let Some(rest) = lower.strip_suffix(" open pannu") {
        return Some(rest.trim().to_string());
    }
    if let Some(rest) = lower.strip_suffix(" thiru") {
        return Some(rest.trim().to_string());
    }
    None
}

fn extract_math_expression(lower: &str) -> Option<String> {
    let trigger = if lower.contains("compute ") {
        "compute "
    } else if lower.contains("calculate ") {
        "calculate "
    } else if let Some(rest) = lower.strip_prefix("calc ") {
        return sanitize_math(rest);
    } else {
        return None;
    };
    let idx = lower.find(trigger)?;
    sanitize_math(&lower[idx + trigger.len()..])
}

fn sanitize_math(raw: &str) -> Option<String> {
    let cleaned: String = raw
        .replace("plus", "+")
        .replace("minus", "-")
        .replace("times", "*")
        .replace("divided by", "/")
        .replace(" x ", " * ")
        .chars()
        .filter(|c| c.is_ascii_digit() || matches!(c, '+' | '-' | '*' | '/' | '.' | ' ' | '(' | ')'))
        .collect();
    let trimmed = cleaned.trim().to_string();
    if trimmed.chars().any(|c| c.is_ascii_digit())
        && trimmed.chars().any(|c| matches!(c, '+' | '-' | '*' | '/'))
    {
        Some(trimmed)
    } else {
        None
    }
}

/// Evaluates simple binary/chained arithmetic (`+`, `-`, `*`, `/`) cleanly with precedence.
pub fn evaluate_simple_arithmetic(expr: &str) -> Option<f64> {
    let tokens: Vec<String> = tokenize_expr(expr)?;
    let mut values: Vec<f64> = Vec::new();
    let mut ops: Vec<char> = Vec::new();

    let prec = |op: char| -> u8 {
        match op {
            '+' | '-' => 1,
            '*' | '/' => 2,
            _ => 0,
        }
    };
    let apply = |vals: &mut Vec<f64>, ops: &mut Vec<char>| -> Option<()> {
        let op = ops.pop()?;
        let b = vals.pop()?;
        let a = vals.pop()?;
        let r = match op {
            '+' => a + b,
            '-' => a - b,
            '*' => a * b,
            '/' => {
                if b == 0.0 {
                    return None;
                }
                a / b
            }
            _ => return None,
        };
        vals.push(r);
        Some(())
    };

    for tok in tokens {
        if let Ok(num) = tok.parse::<f64>() {
            values.push(num);
        } else if tok.len() == 1 {
            let op = tok.chars().next()?;
            while let Some(&top) = ops.last() {
                if prec(top) >= prec(op) {
                    apply(&mut values, &mut ops)?;
                } else {
                    break;
                }
            }
            ops.push(op);
        } else {
            return None;
        }
    }
    while !ops.is_empty() {
        apply(&mut values, &mut ops)?;
    }
    values.pop()
}

fn tokenize_expr(expr: &str) -> Option<Vec<String>> {
    let mut tokens = Vec::new();
    let mut cur = String::new();
    for ch in expr.chars() {
        if ch.is_ascii_digit() || ch == '.' {
            cur.push(ch);
        } else if matches!(ch, '+' | '-' | '*' | '/') {
            if !cur.is_empty() {
                tokens.push(std::mem::take(&mut cur));
            }
            tokens.push(ch.to_string());
        } else if !ch.is_whitespace() {
            return None;
        }
    }
    if !cur.is_empty() {
        tokens.push(cur);
    }
    if tokens.is_empty() { None } else { Some(tokens) }
}

fn extract_duration_seconds(lower: &str) -> Option<u64> {
    let words: Vec<&str> = lower.split_whitespace().collect();
    for (i, w) in words.iter().enumerate() {
        if let Ok(n) = w.parse::<u64>() {
            let unit = words.get(i + 1).copied().unwrap_or("minutes");
            if unit.starts_with("sec") || unit == "s" {
                return Some(n);
            } else if unit.starts_with("hour") || unit.starts_with("hr") || unit == "mani" {
                return Some(n * 3600);
            } else if unit.starts_with("min") || unit.starts_with("nimish") || unit == "m" {
                return Some(n * 60);
            }
        }
    }
    None
}

fn extract_time_hh_mm(lower: &str) -> Option<(u32, u32)> {
    for token in lower.split_whitespace() {
        if let Some((h_str, m_str)) = token.split_once(':') {
            let m_clean: String = m_str.chars().take_while(|c| c.is_ascii_digit()).collect();
            if let (Ok(mut h), Ok(m)) = (h_str.parse::<u32>(), m_clean.parse::<u32>()) {
                let is_pm = m_str.contains("pm") || lower.contains(" pm");
                let is_am = m_str.contains("am") || lower.contains(" am");
                if is_pm && h < 12 {
                    h += 12;
                } else if is_am && h == 12 {
                    h = 0;
                }
                if h < 24 && m < 60 {
                    return Some((h, m));
                }
            }
        }
    }
    None
}

fn extract_url(raw: &str) -> Option<String> {
    raw.split_whitespace()
        .find(|tok| tok.starts_with("https://") || tok.starts_with("http://"))
        .map(|s| s.trim_end_matches(['.', ',', ';', ')']).to_string())
}

/// Level 1 lightweight local token-overlap classifier (Jaccard similarity, zero LLM).
fn classify_l1_similarity(lower: &str) -> Option<(&'static str, &'static str, RiskTier, ExecutionStrategy)> {
    let query_tokens: Vec<&str> = lower.split_whitespace().collect();
    if query_tokens.is_empty() {
        return None;
    }
    let prototypes: &[(&[&str], &'static str, &'static str, RiskTier, ExecutionStrategy)] = &[
        (&["how", "much", "power", "left"], "device.battery_status", "device.battery_status", RiskTier::ReadOnly, ExecutionStrategy::NativeSdk),
        (&["phone", "status", "specs", "ram"], "device.health_probe", "device.health_probe", RiskTier::ReadOnly, ExecutionStrategy::NativeSdk),
        (&["internet", "online", "wifi", "connected"], "device.connectivity", "device.connectivity", RiskTier::ReadOnly, ExecutionStrategy::NativeSdk),
        (&["show", "active", "alerts", "unread"], "notification.list", "notification.list", RiskTier::ReadOnly, ExecutionStrategy::NativeSdk),
        (&["turn", "on", "light", "lamp"], "hardware.torch", "hardware.torch", RiskTier::LocalReversible, ExecutionStrategy::NativeSdk),
        (&["what", "apps", "installed", "list"], "app.discover", "app.discover", RiskTier::ReadOnly, ExecutionStrategy::NativeSdk),
        (&["scan", "text", "on", "screen", "ocr"], "ui.screenshot_ocr", "ui.screenshot_ocr", RiskTier::ReadOnly, ExecutionStrategy::OcrOrVisionFallback),
    ];
    let mut best: Option<(f32, &'static str, &'static str, RiskTier, ExecutionStrategy)> = None;
    for &(proto, intent, tool, risk, strat) in prototypes {
        let hits = query_tokens.iter().filter(|t| proto.contains(t)).count();
        let score = hits as f32 / (proto.len().max(query_tokens.len()) as f32);
        if score >= 0.5 && best.map(|b| score > b.0).unwrap_or(true) {
            best = Some((score, intent, tool, risk, strat));
        }
    }
    best.map(|(_, i, t, r, s)| (i, t, r, s))
}

fn extract_quoted_or_after(lower: &str, marker: &str) -> Option<String> {
    let idx = lower.find(marker)?;
    let rest = lower[idx + marker.len()..].trim().trim_matches('"').trim_matches('\'');
    if rest.is_empty() { None } else { Some(rest.to_string()) }
}

fn levenshtein(a: &str, b: &str) -> usize {
    let a: Vec<char> = a.chars().collect();
    let b: Vec<char> = b.chars().collect();
    let mut prev: Vec<usize> = (0..=b.len()).collect();
    let mut curr = vec![0; b.len() + 1];
    for (i, &ca) in a.iter().enumerate() {
        curr[0] = i + 1;
        for (j, &cb) in b.iter().enumerate() {
            let cost = usize::from(ca != cb);
            curr[j + 1] = (prev[j + 1] + 1).min(curr[j] + 1).min(prev[j] + cost);
        }
        std::mem::swap(&mut prev, &mut curr);
    }
    prev[b.len()]
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn routes_calculator_250_times_48_deterministically() {
        let router = DeterministicRouter::new();
        let res = router.route("Open Calculator and compute 250 × 48", TrustLevel::OwnerDirect, "a1");
        match res {
            RouteResult::Matched { proposal, .. } => {
                assert_eq!(proposal.tool_id, "calculator.compute");
                assert_eq!(proposal.args.get("computed_result").unwrap().as_f64().unwrap(), 12000.0);
                assert_eq!(proposal.source_level, IntelligenceLevel::Level0Deterministic);
            }
            other => panic!("unexpected route: {other:?}"),
        }
    }

    #[test]
    fn routes_tanglish_and_tamil_stop_commands() {
        let router = DeterministicRouter::new();
        assert!(matches!(
            router.route("calculator open pannu", TrustLevel::OwnerDirect, "a2"),
            RouteResult::Matched { proposal, .. } if proposal.tool_id == "app.launch"
        ));
        assert!(matches!(
            router.route("5 nimisham timer vai", TrustLevel::OwnerDirect, "a3"),
            RouteResult::Matched { proposal, .. } if proposal.args["seconds"] == 300
        ));
        assert!(matches!(
            router.route("niruthu", TrustLevel::OwnerDirect, "a4"),
            RouteResult::EmergencyStop { .. }
        ));
    }

    #[test]
    fn routes_alarm_and_dynamic_app_launch() {
        let router = DeterministicRouter::new();
        assert!(matches!(
            router.route("set alarm for 7:30 pm", TrustLevel::OwnerDirect, "a5"),
            RouteResult::Matched { proposal, .. } if proposal.args["hour"] == 19 && proposal.args["minute"] == 30
        ));
        assert!(matches!(
            router.route("open calender", TrustLevel::OwnerDirect, "a6"),
            RouteResult::Matched { proposal, matched_rule, .. }
                if proposal.tool_id == "app.launch"
                    && proposal.target_package.is_none()
                    && proposal.args["app_name"] == "calender"
                    && matched_rule == "app_launch_dynamic"
        ));
        assert!(matches!(
            router.route("open files", TrustLevel::OwnerDirect, "a6b"),
            RouteResult::Matched { proposal, .. }
                if proposal.tool_id == "app.launch"
                    && proposal.target_package.is_none()
                    && proposal.args["app_name"] == "files"
        ));
        assert!(matches!(
            router.route("open obsidian", TrustLevel::OwnerDirect, "a6c"),
            RouteResult::Matched { proposal, .. }
                if proposal.tool_id == "app.launch"
                    && proposal.target_package.is_none()
                    && proposal.args["app_name"] == "obsidian"
        ));
        // Compound or prose phrases must NOT be swallowed as app.launch.
        assert!(matches!(
            router.route("open settings and check battery", TrustLevel::OwnerDirect, "a6d"),
            RouteResult::Escalate { .. }
        ));
        assert!(matches!(
            router.route("open a new tab in my browser", TrustLevel::OwnerDirect, "a6e"),
            RouteResult::Escalate { .. }
        ));
    }

    #[test]
    fn escalates_complex_unknown_prompt_without_fake_match() {
        let router = DeterministicRouter::new();
        assert!(matches!(
            router.route("compare the battery impact of three different bluetooth codecs today", TrustLevel::OwnerDirect, "a7"),
            RouteResult::Escalate { suggested_next_level: IntelligenceLevel::Level2LocalLlm, .. }
        ));
    }

    #[test]
    fn routes_extended_tools_and_l1_similarity() {
        let router = DeterministicRouter::new();
        assert!(matches!(router.route("list apps", TrustLevel::OwnerDirect, "b1"), RouteResult::Matched { proposal, .. } if proposal.tool_id == "app.discover"));
        assert!(matches!(router.route("wifi settings", TrustLevel::OwnerDirect, "b2"), RouteResult::Matched { proposal, .. } if proposal.tool_id == "device.settings_open"));
        assert!(matches!(router.route("brightness 80", TrustLevel::OwnerDirect, "b3"), RouteResult::Matched { proposal, .. } if proposal.args["level"] == "80"));
        assert!(matches!(router.route("open https://example.com", TrustLevel::OwnerDirect, "b4"), RouteResult::Matched { proposal, .. } if proposal.tool_id == "browser.open_url"));
        assert!(matches!(router.route("scroll down", TrustLevel::OwnerDirect, "b5"), RouteResult::Matched { proposal, .. } if proposal.tool_id == "ui.scroll"));
        assert!(matches!(router.route("how much power left", TrustLevel::OwnerDirect, "b6"), RouteResult::Matched { proposal, matched_rule, .. } if proposal.tool_id == "device.battery_status" && matched_rule == "l1_local_similarity"));
        assert!(matches!(router.route("sensors", TrustLevel::OwnerDirect, "b7"), RouteResult::Matched { proposal, .. } if proposal.tool_id == "sensors.snapshot"));
    }
}
