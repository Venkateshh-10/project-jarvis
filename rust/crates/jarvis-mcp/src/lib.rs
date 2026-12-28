use jarvis_core::{CapabilityProfile, ExecutionStrategy, JarvisError, RiskTier};
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

/// Typed tool definition exposed to both the local engine and authenticated MCP clients.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ToolDefinition {
    pub tool_id: String,
    pub category: String,
    pub description: String,
    pub risk_tier: RiskTier,
    pub required_profile: CapabilityProfile,
    pub default_strategy: ExecutionStrategy,
    pub required_args: Vec<String>,
    pub input_schema: serde_json::Value,
    pub offline_capable: bool,
}

impl ToolDefinition {
    pub fn validate_args(&self, args: &BTreeMap<String, serde_json::Value>) -> Result<(), JarvisError> {
        for req in &self.required_args {
            if !args.contains_key(req) {
                return Err(JarvisError::SchemaError(format!(
                    "tool '{}' missing required argument '{}'",
                    self.tool_id, req
                )));
            }
        }
        Ok(())
    }
}

/// Plugin permission manifest enforcing least-privilege extensions.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PluginManifest {
    pub plugin_id: String,
    pub name: String,
    pub version: String,
    pub sha256_integrity: String,
    pub max_risk_tier: RiskTier,
    pub requested_capabilities: Vec<String>,
    pub network_hosts: Vec<String>,
    pub max_execution_ms: u64,
    pub owner_approved: bool,
}

/// Registry containing all built-in Project Jarvis capability tools.
pub struct ToolRegistry {
    tools: BTreeMap<String, ToolDefinition>,
}

impl Default for ToolRegistry {
    fn default() -> Self {
        Self::with_builtin_tools()
    }
}

impl ToolRegistry {
    pub fn with_builtin_tools() -> Self {
        let mut reg = Self {
            tools: BTreeMap::new(),
        };
        let builtins = vec![
            tool("device.battery_status", "system", "Read battery percentage, charging state, and temperature.", RiskTier::ReadOnly, CapabilityProfile::StandardUnrooted, ExecutionStrategy::NativeSdk, vec![], true),
            tool("device.health_probe", "system", "Read SoC, RAM, storage, thermal headroom, ABI, and HyperOS metadata.", RiskTier::ReadOnly, CapabilityProfile::StandardUnrooted, ExecutionStrategy::NativeSdk, vec![], true),
            tool("device.volume", "system", "Get or adjust media/ringer volume or mute state.", RiskTier::LocalReversible, CapabilityProfile::StandardUnrooted, ExecutionStrategy::NativeSdk, vec!["direction"], true),
            tool("device.dnd", "system", "Toggle Do Not Disturb mode when authorized.", RiskTier::LocalReversible, CapabilityProfile::StandardUnrooted, ExecutionStrategy::NativeSdk, vec!["enabled"], true),
            tool("device.connectivity", "system", "Inspect Wi-Fi, Bluetooth, NFC, USB/OTG, and network state.", RiskTier::ReadOnly, CapabilityProfile::StandardUnrooted, ExecutionStrategy::NativeSdk, vec![], true),
            tool("app.discover", "system", "List launchable apps within Android package visibility limits.", RiskTier::ReadOnly, CapabilityProfile::StandardUnrooted, ExecutionStrategy::NativeSdk, vec![], true),
            tool("app.launch", "execution", "Launch an application by package name or alias.", RiskTier::LocalReversible, CapabilityProfile::StandardUnrooted, ExecutionStrategy::IntentOrDeepLink, vec!["package"], true),
            tool("calculator.compute", "productivity", "Compute arithmetic locally and optionally open Calculator.", RiskTier::LocalReversible, CapabilityProfile::StandardUnrooted, ExecutionStrategy::NativeSdk, vec!["expression"], true),
            tool("clock.set_timer", "productivity", "Start a countdown timer via Clock intent.", RiskTier::LocalReversible, CapabilityProfile::StandardUnrooted, ExecutionStrategy::IntentOrDeepLink, vec!["seconds"], true),
            tool("clock.set_alarm", "productivity", "Create an alarm via Clock intent.", RiskTier::LocalReversible, CapabilityProfile::StandardUnrooted, ExecutionStrategy::IntentOrDeepLink, vec!["hour", "minute"], true),
            tool("calendar.list_events", "productivity", "Read upcoming events from authorized calendar provider.", RiskTier::ReadOnly, CapabilityProfile::StandardUnrooted, ExecutionStrategy::NativeSdk, vec![], true),
            tool("notification.list", "communication", "List active notifications via authorized NotificationListener.", RiskTier::ReadOnly, CapabilityProfile::StandardUnrooted, ExecutionStrategy::NativeSdk, vec![], true),
            tool("notification.inline_reply", "communication", "Send an inline reply to a notification with owner confirmation.", RiskTier::ExternalConsequential, CapabilityProfile::StandardUnrooted, ExecutionStrategy::NativeSdk, vec!["notification_key", "reply_text"], true),
            tool("comm.send_message", "communication", "Prepare or send SMS/message after owner review.", RiskTier::ExternalConsequential, CapabilityProfile::StandardUnrooted, ExecutionStrategy::IntentOrDeepLink, vec![], true),
            tool("hardware.torch", "hardware", "Toggle device flashlight via CameraManager.", RiskTier::LocalReversible, CapabilityProfile::StandardUnrooted, ExecutionStrategy::NativeSdk, vec!["enabled"], true),
            tool("media.control", "media", "Play/pause/next/previous on active MediaSession.", RiskTier::LocalReversible, CapabilityProfile::StandardUnrooted, ExecutionStrategy::NativeSdk, vec!["action"], true),
            tool("system.global_action", "accessibility", "Perform Home, Back, Recents, or Quick Settings global action.", RiskTier::LocalReversible, CapabilityProfile::StandardUnrooted, ExecutionStrategy::AccessibilityTree, vec!["global_action"], true),
            tool("ui.inspect_tree", "accessibility", "Capture current semantic accessibility UI tree.", RiskTier::ReadOnly, CapabilityProfile::StandardUnrooted, ExecutionStrategy::AccessibilityTree, vec![], true),
            tool("ui.tap_node", "accessibility", "Tap a semantic node by text, content-desc, or resource ID.", RiskTier::LocalReversible, CapabilityProfile::StandardUnrooted, ExecutionStrategy::AccessibilityTree, vec!["selector"], true),
            tool("workflow.run", "workflow", "Execute an approved parameterized workflow DAG.", RiskTier::LocalReversible, CapabilityProfile::StandardUnrooted, ExecutionStrategy::AppFunctionOrMcp, vec!["workflow_id"], true),
            tool("shizuku.status", "elevated", "Check whether Shizuku binder service is running and authorized.", RiskTier::ReadOnly, CapabilityProfile::StandardUnrooted, ExecutionStrategy::ShizukuElevated, vec![], true),
            tool("virtual_display.run", "execution", "Execute compatible app workflow inside an isolated virtual display.", RiskTier::LocalReversible, CapabilityProfile::ShizukuAuthorized, ExecutionStrategy::ShizukuElevated, vec!["package"], true),
            tool("device.brightness", "system", "Read or adjust display brightness (requires WRITE_SETTINGS for writes).", RiskTier::LocalReversible, CapabilityProfile::StandardUnrooted, ExecutionStrategy::NativeSdk, vec!["level"], true),
            tool("device.ringer_mode", "system", "Switch ringer mode between normal, vibrate, and silent.", RiskTier::LocalReversible, CapabilityProfile::StandardUnrooted, ExecutionStrategy::NativeSdk, vec!["mode"], true),
            tool("device.settings_open", "system", "Open an official Android system settings screen (wifi/bluetooth/nfc/display/battery/accessibility/notifications/app).", RiskTier::LocalReversible, CapabilityProfile::StandardUnrooted, ExecutionStrategy::IntentOrDeepLink, vec!["section"], true),
            tool("calendar.create_event", "productivity", "Prepare a calendar event insert intent or authorized provider write.", RiskTier::LocalReversible, CapabilityProfile::StandardUnrooted, ExecutionStrategy::IntentOrDeepLink, vec!["title"], true),
            tool("contacts.search", "communication", "Search contacts by name for recipient disambiguation.", RiskTier::ReadOnly, CapabilityProfile::StandardUnrooted, ExecutionStrategy::NativeSdk, vec!["query"], true),
            tool("comm.dial", "communication", "Open the dialer prefilled with a number or contact (never places a call automatically).", RiskTier::LocalReversible, CapabilityProfile::StandardUnrooted, ExecutionStrategy::IntentOrDeepLink, vec!["target"], true),
            tool("comm.send_email", "communication", "Draft an email via mailto intent for owner review.", RiskTier::ExternalConsequential, CapabilityProfile::StandardUnrooted, ExecutionStrategy::IntentOrDeepLink, vec!["to"], true),
            tool("files.search", "productivity", "Search owner-accessible files and downloads via MediaStore.", RiskTier::ReadOnly, CapabilityProfile::StandardUnrooted, ExecutionStrategy::NativeSdk, vec!["query"], true),
            tool("clipboard.read", "productivity", "Read current clipboard text while app is in foreground.", RiskTier::ReadOnly, CapabilityProfile::StandardUnrooted, ExecutionStrategy::NativeSdk, vec![], true),
            tool("clipboard.write", "productivity", "Copy text to the Android clipboard.", RiskTier::LocalReversible, CapabilityProfile::StandardUnrooted, ExecutionStrategy::NativeSdk, vec!["text"], true),
            tool("browser.open_url", "browser", "Open a validated http/https URL in the default browser.", RiskTier::LocalReversible, CapabilityProfile::StandardUnrooted, ExecutionStrategy::IntentOrDeepLink, vec!["url"], false),
            tool("network.http_request", "browser", "Execute a bounded, redacted HTTP GET/POST to an owner-approved host.", RiskTier::ExternalConsequential, CapabilityProfile::StandardUnrooted, ExecutionStrategy::AppFunctionOrMcp, vec!["url"], false),
            tool("sensors.snapshot", "hardware", "Inspect available hardware sensors (light, proximity, accelerometer, gyro, IR blaster).", RiskTier::ReadOnly, CapabilityProfile::StandardUnrooted, ExecutionStrategy::NativeSdk, vec![], true),
            tool("ui.type_text", "accessibility", "Enter text into the focused editable non-password field via Accessibility.", RiskTier::LocalReversible, CapabilityProfile::StandardUnrooted, ExecutionStrategy::AccessibilityTree, vec!["text"], true),
            tool("ui.scroll", "accessibility", "Scroll forward or backward in the active scrollable container.", RiskTier::LocalReversible, CapabilityProfile::StandardUnrooted, ExecutionStrategy::AccessibilityTree, vec!["direction"], true),
            tool("ui.swipe", "accessibility", "Perform a directional swipe gesture via Accessibility GestureDescription.", RiskTier::LocalReversible, CapabilityProfile::StandardUnrooted, ExecutionStrategy::AccessibilityTree, vec!["direction"], true),
            tool("ui.screenshot_ocr", "perception", "Run offline on-device ML Kit OCR on a consent-gated capture or selected image.", RiskTier::ReadOnly, CapabilityProfile::StandardUnrooted, ExecutionStrategy::OcrOrVisionFallback, vec![], true),
        ];
        for t in builtins {
            reg.tools.insert(t.tool_id.clone(), t);
        }
        reg
    }

    pub fn get(&self, tool_id: &str) -> Option<&ToolDefinition> {
        self.tools.get(tool_id)
    }

    pub fn list(&self) -> Vec<&ToolDefinition> {
        self.tools.values().collect()
    }

    /// Minimal MCP JSON-RPC 2.0 handler (`initialize`, `tools/list`, `tools/validate`).
    pub fn handle_mcp_request(&self, raw_json: &str) -> serde_json::Value {
        let req: serde_json::Value = match serde_json::from_str(raw_json) {
            Ok(v) => v,
            Err(e) => {
                return serde_json::json!({
                    "jsonrpc": "2.0",
                    "id": serde_json::Value::Null,
                    "error": { "code": -32700, "message": format!("parse error: {e}") }
                });
            }
        };
        let id = req.get("id").cloned().unwrap_or(serde_json::Value::Null);
        let method = req.get("method").and_then(|v| v.as_str()).unwrap_or("");
        match method {
            "initialize" => serde_json::json!({
                "jsonrpc": "2.0",
                "id": id,
                "result": {
                    "protocolVersion": "2024-11-05",
                    "serverInfo": { "name": "project-jarvis-mcp", "version": "0.1.0" },
                    "capabilities": { "tools": { "listChanged": false } }
                }
            }),
            "tools/list" => {
                let tools: Vec<serde_json::Value> = self
                    .tools
                    .values()
                    .map(|t| {
                        serde_json::json!({
                            "name": t.tool_id,
                            "description": t.description,
                            "inputSchema": t.input_schema,
                            "annotations": {
                                "category": t.category,
                                "riskTier": t.risk_tier,
                                "requiredProfile": t.required_profile,
                                "offlineCapable": t.offline_capable
                            }
                        })
                    })
                    .collect();
                serde_json::json!({ "jsonrpc": "2.0", "id": id, "result": { "tools": tools } })
            }
            "tools/validate" => {
                let params = req.get("params").cloned().unwrap_or_default();
                let name = params.get("name").and_then(|v| v.as_str()).unwrap_or("");
                let args: BTreeMap<String, serde_json::Value> = params
                    .get("arguments")
                    .and_then(|v| serde_json::from_value(v.clone()).ok())
                    .unwrap_or_default();
                match self.get(name) {
                    None => serde_json::json!({
                        "jsonrpc": "2.0",
                        "id": id,
                        "error": { "code": -32602, "message": format!("unknown tool: {name}") }
                    }),
                    Some(def) => match def.validate_args(&args) {
                        Ok(()) => serde_json::json!({ "jsonrpc": "2.0", "id": id, "result": { "valid": true, "tool": name } }),
                        Err(e) => serde_json::json!({ "jsonrpc": "2.0", "id": id, "error": { "code": -32602, "message": e.to_string() } }),
                    },
                }
            }
            _ => serde_json::json!({
                "jsonrpc": "2.0",
                "id": id,
                "error": { "code": -32601, "message": format!("method not found: {method}") }
            }),
        }
    }
}

#[allow(clippy::too_many_arguments)]
fn tool(
    id: &str,
    category: &str,
    description: &str,
    risk_tier: RiskTier,
    required_profile: CapabilityProfile,
    default_strategy: ExecutionStrategy,
    required_args: Vec<&str>,
    offline_capable: bool,
) -> ToolDefinition {
    let mut properties = serde_json::Map::new();
    for &arg in &required_args {
        properties.insert(arg.to_string(), serde_json::json!({ "type": "string" }));
    }
    let schema = serde_json::json!({
        "type": "object",
        "properties": properties,
        "required": required_args,
    });
    ToolDefinition {
        tool_id: id.into(),
        category: category.into(),
        description: description.into(),
        risk_tier,
        required_profile,
        default_strategy,
        required_args: required_args.into_iter().map(String::from).collect(),
        input_schema: schema,
        offline_capable,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn mcp_lists_and_validates_tools() {
        let reg = ToolRegistry::with_builtin_tools();
        let list_res = reg.handle_mcp_request(r#"{"jsonrpc":"2.0","id":1,"method":"tools/list"}"#);
        let tools = list_res["result"]["tools"].as_array().unwrap();
        assert!(tools.len() >= 20);

        let bad_val = reg.handle_mcp_request(
            r#"{"jsonrpc":"2.0","id":2,"method":"tools/validate","params":{"name":"clock.set_alarm","arguments":{"hour":7}}}"#,
        );
        assert!(bad_val.get("error").is_some());

        let ok_val = reg.handle_mcp_request(
            r#"{"jsonrpc":"2.0","id":3,"method":"tools/validate","params":{"name":"clock.set_alarm","arguments":{"hour":7,"minute":30}}}"#,
        );
        assert_eq!(ok_val["result"]["valid"], true);
    }
}
