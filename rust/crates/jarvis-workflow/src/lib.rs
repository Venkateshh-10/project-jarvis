use jarvis_core::{sha256_hex, ExecutionStrategy, JarvisError, RiskTier};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};

/// Node types inside a Teach-Once-Run-Forever parameterized workflow graph.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum StepKind {
    Action,
    Condition,
    Loop,
    Subflow,
    Notify,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct WorkflowStep {
    pub step_id: String,
    pub title: String,
    pub kind: StepKind,
    pub tool_id: String,
    pub target_package: Option<String>,
    pub args: BTreeMap<String, serde_json::Value>,
    pub depends_on: Vec<String>,
    pub preferred_strategy: Option<ExecutionStrategy>,
    pub risk_tier: RiskTier,
    pub preconditions: Vec<String>,
    pub postconditions: Vec<String>,
    /// Optional selector used for UI-drift detection and repair suggestions.
    pub ui_selector: Option<String>,
    /// Optional conflict group (e.g., "foreground_ui", "audio", "camera").
    pub resource_lock: Option<String>,
}

/// Versioned, owner-approved workflow definition.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct WorkflowDefinition {
    pub workflow_id: String,
    pub name: String,
    pub version: u32,
    pub description: String,
    pub triggers: Vec<String>,
    pub approved: bool,
    pub offline_capable: bool,
    pub variables: BTreeMap<String, String>,
    pub steps: Vec<WorkflowStep>,
}

impl WorkflowDefinition {
    pub fn integrity_hash(&self) -> String {
        let json = serde_json::to_string(self).unwrap_or_default();
        sha256_hex(json.as_bytes())
    }

    /// Validates DAG integrity (no missing dependencies, no cycles, unique IDs).
    pub fn validate(&self) -> Result<(), JarvisError> {
        let mut ids = BTreeSet::new();
        for s in &self.steps {
            if !ids.insert(s.step_id.as_str()) {
                return Err(JarvisError::WorkflowError(format!(
                    "duplicate step_id '{}'",
                    s.step_id
                )));
            }
        }
        for s in &self.steps {
            for dep in &s.depends_on {
                if !ids.contains(dep.as_str()) {
                    return Err(JarvisError::WorkflowError(format!(
                        "step '{}' depends on unknown step '{}'",
                        s.step_id, dep
                    )));
                }
            }
        }
        // Topological sort check for cycles.
        let _ = self.topological_batches()?;
        Ok(())
    }

    /// Groups steps into parallelizable execution waves respecting dependencies.
    pub fn topological_batches(&self) -> Result<Vec<Vec<String>>, JarvisError> {
        let mut remaining: BTreeMap<String, BTreeSet<String>> = self
            .steps
            .iter()
            .map(|s| {
                (
                    s.step_id.clone(),
                    s.depends_on.iter().cloned().collect::<BTreeSet<_>>(),
                )
            })
            .collect();

        let mut waves = Vec::new();
        while !remaining.is_empty() {
            let ready: Vec<String> = remaining
                .iter()
                .filter(|(_, deps)| deps.is_empty())
                .map(|(id, _)| id.clone())
                .collect();
            if ready.is_empty() {
                return Err(JarvisError::WorkflowError(
                    "workflow contains a dependency cycle".into(),
                ));
            }
            for id in &ready {
                remaining.remove(id);
            }
            for deps in remaining.values_mut() {
                for id in &ready {
                    deps.remove(id);
                }
            }
            waves.push(ready);
        }
        Ok(waves)
    }

    /// Substitutes `{{var}}` placeholders in step args without mutating the source graph.
    pub fn instantiate(&self, overrides: &BTreeMap<String, String>) -> WorkflowDefinition {
        let mut vars = self.variables.clone();
        for (k, v) in overrides {
            vars.insert(k.clone(), v.clone());
        }
        let mut copy = self.clone();
        for step in &mut copy.steps {
            for val in step.args.values_mut() {
                if let serde_json::Value::String(s) = val {
                    let mut rendered = s.clone();
                    for (k, v) in &vars {
                        rendered = rendered.replace(&format!("{{{{{k}}}}}"), v);
                    }
                    *val = serde_json::Value::String(rendered);
                }
            }
        }
        copy
    }
}

/// Verified checkpoint persisted after each completed step for safe resume after crashes.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct WorkflowCheckpoint {
    pub run_id: String,
    pub workflow_id: String,
    pub workflow_version: u32,
    pub completed_steps: Vec<String>,
    pub skipped_steps: Vec<String>,
    pub last_verified_step: Option<String>,
    pub checkpoint_hash: String,
    pub updated_at_ms: u64,
}

impl WorkflowCheckpoint {
    pub fn new(run_id: &str, wf: &WorkflowDefinition, now_ms: u64) -> Self {
        let mut cp = Self {
            run_id: run_id.to_string(),
            workflow_id: wf.workflow_id.clone(),
            workflow_version: wf.version,
            completed_steps: Vec::new(),
            skipped_steps: Vec::new(),
            last_verified_step: None,
            checkpoint_hash: String::new(),
            updated_at_ms: now_ms,
        };
        cp.recompute_hash();
        cp
    }

    pub fn mark_completed(&mut self, step_id: &str, now_ms: u64) {
        if !self.completed_steps.iter().any(|s| s == step_id) {
            self.completed_steps.push(step_id.to_string());
        }
        self.last_verified_step = Some(step_id.to_string());
        self.updated_at_ms = now_ms;
        self.recompute_hash();
    }

    pub fn is_valid(&self) -> bool {
        self.checkpoint_hash == self.compute_hash()
    }

    pub fn remaining_steps(&self, wf: &WorkflowDefinition) -> Vec<String> {
        wf.steps
            .iter()
            .filter(|s| !self.completed_steps.contains(&s.step_id))
            .map(|s| s.step_id.clone())
            .collect()
    }

    fn compute_hash(&self) -> String {
        let payload = format!(
            "{}|{}|{}|{:?}|{:?}",
            self.run_id, self.workflow_id, self.workflow_version, self.completed_steps, self.last_verified_step
        );
        sha256_hex(payload.as_bytes())
    }

    fn recompute_hash(&mut self) {
        self.checkpoint_hash = self.compute_hash();
    }
}

/// Output of dry-run simulation before executing a high-impact or complex workflow.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SimulationReport {
    pub workflow_id: String,
    pub valid: bool,
    pub execution_waves: Vec<Vec<String>>,
    pub max_risk_tier: RiskTier,
    pub requires_confirmation_steps: Vec<String>,
    pub total_steps: usize,
    pub offline_capable: bool,
    pub warnings: Vec<String>,
}

pub fn simulate_workflow(wf: &WorkflowDefinition) -> Result<SimulationReport, JarvisError> {
    wf.validate()?;
    let waves = wf.topological_batches()?;
    let mut max_risk = RiskTier::ReadOnly;
    let mut confirm_steps = Vec::new();
    let mut warnings = Vec::new();

    for step in &wf.steps {
        if step.risk_tier > max_risk {
            max_risk = step.risk_tier;
        }
        if step.risk_tier >= RiskTier::ExternalConsequential {
            confirm_steps.push(step.step_id.clone());
        }
        if step.preconditions.is_empty() && step.postconditions.is_empty() {
            warnings.push(format!("step '{}' has no preconditions or postconditions", step.step_id));
        }
    }
    if !wf.approved {
        warnings.push("workflow is not yet owner-approved; review before live execution".into());
    }

    Ok(SimulationReport {
        workflow_id: wf.workflow_id.clone(),
        valid: true,
        execution_waves: waves,
        max_risk_tier: max_risk,
        requires_confirmation_steps: confirm_steps,
        total_steps: wf.steps.len(),
        offline_capable: wf.offline_capable,
        warnings,
    })
}

/// Controlled repair suggestion generated when UI selectors drift after an app update.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct RepairSuggestion {
    pub step_id: String,
    pub old_selector: String,
    pub candidate_selector: String,
    pub reason: String,
    pub requires_owner_approval: bool,
}

pub fn suggest_selector_repair(
    step: &WorkflowStep,
    available_node_labels: &[String],
) -> Option<RepairSuggestion> {
    let old = step.ui_selector.as_ref()?;
    if available_node_labels.iter().any(|l| l.eq_ignore_ascii_case(old)) {
        return None; // No drift detected.
    }
    let old_lower = old.to_ascii_lowercase();
    let best = available_node_labels
        .iter()
        .map(|label| {
            let l_lower = label.to_ascii_lowercase();
            let overlap = old_lower
                .split_whitespace()
                .filter(|tok| l_lower.contains(tok))
                .count();
            (label, overlap)
        })
        .filter(|(_, score)| *score > 0)
        .max_by_key(|(_, score)| *score)?;

    Some(RepairSuggestion {
        step_id: step.step_id.clone(),
        old_selector: old.clone(),
        candidate_selector: best.0.clone(),
        reason: "original selector missing; matched closest semantic label".into(),
        requires_owner_approval: true,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample_wf() -> WorkflowDefinition {
        WorkflowDefinition {
            workflow_id: "wf-morning".into(),
            name: "Morning Briefing".into(),
            version: 1,
            description: "Check battery and calendar in parallel, then summarize".into(),
            triggers: vec!["morning briefing".into()],
            approved: true,
            offline_capable: true,
            variables: BTreeMap::from([("label".into(), "Morning".into())]),
            steps: vec![
                WorkflowStep {
                    step_id: "s1".into(),
                    title: "Read battery".into(),
                    kind: StepKind::Action,
                    tool_id: "device.battery_status".into(),
                    target_package: None,
                    args: BTreeMap::new(),
                    depends_on: vec![],
                    preferred_strategy: Some(ExecutionStrategy::NativeSdk),
                    risk_tier: RiskTier::ReadOnly,
                    preconditions: vec![],
                    postconditions: vec!["battery_percent_known".into()],
                    ui_selector: None,
                    resource_lock: None,
                },
                WorkflowStep {
                    step_id: "s2".into(),
                    title: "List calendar".into(),
                    kind: StepKind::Action,
                    tool_id: "calendar.list_events".into(),
                    target_package: Some("com.google.android.calendar".into()),
                    args: BTreeMap::new(),
                    depends_on: vec![],
                    preferred_strategy: Some(ExecutionStrategy::NativeSdk),
                    risk_tier: RiskTier::ReadOnly,
                    preconditions: vec![],
                    postconditions: vec!["events_retrieved".into()],
                    ui_selector: Some("Next Event".into()),
                    resource_lock: None,
                },
                WorkflowStep {
                    step_id: "s3".into(),
                    title: "Show summary".into(),
                    kind: StepKind::Notify,
                    tool_id: "ui.notify".into(),
                    target_package: None,
                    args: BTreeMap::from([("title".into(), serde_json::json!("{{label}} Briefing"))]),
                    depends_on: vec!["s1".into(), "s2".into()],
                    preferred_strategy: Some(ExecutionStrategy::NativeSdk),
                    risk_tier: RiskTier::LocalReversible,
                    preconditions: vec!["s1_done".into()],
                    postconditions: vec!["notified".into()],
                    ui_selector: None,
                    resource_lock: None,
                },
            ],
        }
    }

    #[test]
    fn simulates_parallel_waves_and_variables() {
        let wf = sample_wf().instantiate(&BTreeMap::new());
        let sim = simulate_workflow(&wf).unwrap();
        assert!(sim.valid);
        assert_eq!(sim.execution_waves.len(), 2);
        assert_eq!(sim.execution_waves[0].len(), 2);
        assert_eq!(wf.steps[2].args["title"], "Morning Briefing");
    }

    #[test]
    fn checkpoint_detects_tampering_and_computes_resume_set() {
        let wf = sample_wf();
        let mut cp = WorkflowCheckpoint::new("run-1", &wf, 100);
        cp.mark_completed("s1", 200);
        assert!(cp.is_valid());
        assert_eq!(cp.remaining_steps(&wf), vec!["s2", "s3"]);
        cp.completed_steps.push("s2".into());
        assert!(!cp.is_valid());
    }

    #[test]
    fn detects_ui_drift_and_proposes_repair() {
        let wf = sample_wf();
        let labels = vec!["Settings".into(), "Upcoming Event Card".into()];
        let repair = suggest_selector_repair(&wf.steps[1], &labels).unwrap();
        assert_eq!(repair.candidate_selector, "Upcoming Event Card");
        assert!(repair.requires_owner_approval);
    }

    #[test]
    fn rejects_cycle() {
        let mut wf = sample_wf();
        wf.steps[0].depends_on = vec!["s3".into()];
        assert!(wf.validate().is_err());
    }
}
