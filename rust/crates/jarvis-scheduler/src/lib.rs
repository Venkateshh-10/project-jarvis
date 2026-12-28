use jarvis_core::{JarvisError, PowerMode, RiskTier};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeSet, BinaryHeap, HashSet};
use std::cmp::Ordering;

#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum TaskPriority {
    Background = 1,
    Normal = 2,
    High = 3,
    Interactive = 4,
    Emergency = 5,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ScheduledTask {
    pub task_id: String,
    pub tool_id: String,
    pub priority: TaskPriority,
    pub risk_tier: RiskTier,
    pub idempotency_key: String,
    /// Shared resource lock (e.g., "foreground_ui", "mic", "camera"); prevents conflicting races.
    pub resource_lock: Option<String>,
    pub timeout_ms: u64,
    pub max_retries: u32,
    pub enqueued_at_ms: u64,
}

#[derive(Debug, Clone)]
struct PrioritizedItem {
    task: ScheduledTask,
    seq: u64,
}

impl PartialEq for PrioritizedItem {
    fn eq(&self, other: &Self) -> bool {
        self.task.priority == other.task.priority && self.seq == other.seq
    }
}
impl Eq for PrioritizedItem {}
impl PartialOrd for PrioritizedItem {
    fn partial_cmp(&self, other: &Self) -> Option<Ordering> {
        Some(self.cmp(other))
    }
}
impl Ord for PrioritizedItem {
    fn cmp(&self, other: &Self) -> Ordering {
        self.task
            .priority
            .cmp(&other.task.priority)
            .then_with(|| other.seq.cmp(&self.seq)) // FIFO within same priority
    }
}

/// Priority-based, conflict-free, idempotent task scheduler with adaptive power concurrency.
pub struct TaskScheduler {
    queue: BinaryHeap<PrioritizedItem>,
    seq: u64,
    active_locks: BTreeSet<String>,
    committed_idempotency_keys: HashSet<String>,
}

impl Default for TaskScheduler {
    fn default() -> Self {
        Self::new()
    }
}

impl TaskScheduler {
    pub fn new() -> Self {
        Self {
            queue: BinaryHeap::new(),
            seq: 0,
            active_locks: BTreeSet::new(),
            committed_idempotency_keys: HashSet::new(),
        }
    }

    pub fn enqueue(&mut self, task: ScheduledTask) -> Result<(), JarvisError> {
        if self.committed_idempotency_keys.contains(&task.idempotency_key) {
            return Err(JarvisError::DuplicateAction(task.idempotency_key));
        }
        self.seq += 1;
        self.queue.push(PrioritizedItem { task, seq: self.seq });
        Ok(())
    }

    /// Selects the next non-conflicting batch of tasks allowed under the active PowerMode.
    pub fn pop_next_batch(&mut self, power_mode: PowerMode) -> Vec<ScheduledTask> {
        let limit = power_mode.max_parallel_tasks();
        let mut selected = Vec::new();
        let mut deferred = Vec::new();

        while let Some(item) = self.queue.pop() {
            if selected.len() >= limit {
                deferred.push(item);
                continue;
            }
            if let Some(ref lock) = item.task.resource_lock {
                if self.active_locks.contains(lock) {
                    deferred.push(item);
                    continue;
                }
                self.active_locks.insert(lock.clone());
            }
            selected.push(item.task);
        }

        for item in deferred {
            self.queue.push(item);
        }
        selected
    }

    pub fn mark_finished(&mut self, task: &ScheduledTask, committed: bool) {
        if let Some(ref lock) = task.resource_lock {
            self.active_locks.remove(lock);
        }
        if committed {
            self.committed_idempotency_keys.insert(task.idempotency_key.clone());
        }
    }

    pub fn record_idempotency_key(&mut self, key: String) {
        self.committed_idempotency_keys.insert(key);
    }

    pub fn pending_count(&self) -> usize {
        self.queue.len()
    }

    /// Safe retry policy: never retry external/irreversible/financial actions automatically.
    pub fn can_auto_retry(risk_tier: RiskTier, attempt: u32, max_retries: u32) -> bool {
        if risk_tier >= RiskTier::ExternalConsequential {
            return false;
        }
        attempt < max_retries
    }
}

/// Exponential backoff helper capped at 30 seconds.
pub fn backoff_delay_ms(attempt: u32, base_ms: u64) -> u64 {
    let shift = attempt.min(10);
    base_ms.saturating_mul(1u64 << shift).min(30_000)
}

/// Circuit breaker preventing infinite retry loops on flaking apps or APIs.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CircuitBreaker {
    pub failure_threshold: u32,
    pub open_duration_ms: u64,
    pub consecutive_failures: u32,
    pub opened_at_ms: Option<u64>,
}

impl CircuitBreaker {
    pub fn new(failure_threshold: u32, open_duration_ms: u64) -> Self {
        Self {
            failure_threshold,
            open_duration_ms,
            consecutive_failures: 0,
            opened_at_ms: None,
        }
    }

    pub fn is_open(&self, now_ms: u64) -> bool {
        match self.opened_at_ms {
            Some(opened) => now_ms.saturating_sub(opened) < self.open_duration_ms,
            None => false,
        }
    }

    pub fn record_success(&mut self) {
        self.consecutive_failures = 0;
        self.opened_at_ms = None;
    }

    pub fn record_failure(&mut self, now_ms: u64) {
        self.consecutive_failures += 1;
        if self.consecutive_failures >= self.failure_threshold {
            self.opened_at_ms = Some(now_ms);
        }
    }
}

#[cfg(kani)]
mod kani_proofs {
    use super::*;

    fn any_risk() -> RiskTier {
        match kani::any::<u8>() % 4 {
            0 => RiskTier::ReadOnly,
            1 => RiskTier::LocalReversible,
            2 => RiskTier::ExternalConsequential,
            _ => RiskTier::IrreversibleOrFinancial,
        }
    }

    /// Property S1: External and irreversible/financial actions never auto-retry.
    #[kani::proof]
    fn proof_external_never_auto_retries() {
        let risk = any_risk();
        kani::assume(risk >= RiskTier::ExternalConsequential);
        let attempt: u32 = kani::any();
        let max_r: u32 = kani::any();
        assert!(!TaskScheduler::can_auto_retry(risk, attempt, max_r));
    }

    /// Property S2: Backoff delay is overflow-free and always <= 30_000 ms.
    #[kani::proof]
    fn proof_backoff_delay_bounded() {
        let attempt: u32 = kani::any();
        let base: u64 = kani::any();
        let delay = backoff_delay_ms(attempt, base);
        assert!(delay <= 30_000);
    }

    /// Property S3: Adaptive PowerMode concurrency bounds are always in [1, 4].
    #[kani::proof]
    fn proof_power_mode_concurrency_bounded() {
        let mode = match kani::any::<u8>() % 3 {
            0 => PowerMode::Performance,
            1 => PowerMode::Balanced,
            _ => PowerMode::Battery,
        };
        let n = mode.max_parallel_tasks();
        assert!((1..=4).contains(&n));
    }

    /// Property S4: Circuit breaker opens when consecutive failures reach threshold.
    #[kani::proof]
    fn proof_circuit_breaker_opens_at_threshold() {
        let threshold: u32 = kani::any();
        kani::assume(threshold >= 1 && threshold <= 5);
        let dur: u64 = kani::any();
        kani::assume(dur >= 1);
        let now: u64 = kani::any();
        let mut cb = CircuitBreaker::new(threshold, dur);
        cb.consecutive_failures = threshold - 1;
        cb.record_failure(now);
        assert!(cb.is_open(now));
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn mk_task(id: &str, prio: TaskPriority, lock: Option<&str>, idem: &str) -> ScheduledTask {
        ScheduledTask {
            task_id: id.into(),
            tool_id: "test".into(),
            priority: prio,
            risk_tier: RiskTier::LocalReversible,
            idempotency_key: idem.into(),
            resource_lock: lock.map(String::from),
            timeout_ms: 5000,
            max_retries: 2,
            enqueued_at_ms: 0,
        }
    }

    #[test]
    fn prioritizes_and_avoids_resource_conflicts() {
        let mut sched = TaskScheduler::new();
        sched.enqueue(mk_task("t1", TaskPriority::Normal, Some("ui"), "k1")).unwrap();
        sched.enqueue(mk_task("t2", TaskPriority::High, Some("ui"), "k2")).unwrap();
        sched.enqueue(mk_task("t3", TaskPriority::Normal, None, "k3")).unwrap();

        let batch = sched.pop_next_batch(PowerMode::Balanced);
        assert_eq!(batch.len(), 2);
        assert_eq!(batch[0].task_id, "t2"); // higher prio wins UI lock
        assert_eq!(batch[1].task_id, "t3"); // non-conflicting runs in parallel
        assert_eq!(sched.pending_count(), 1); // t1 waits for UI lock
    }

    #[test]
    fn suppresses_duplicate_actions_and_blocks_unsafe_retries() {
        let mut sched = TaskScheduler::new();
        let t = mk_task("pay1", TaskPriority::High, None, "idem-pay-1");
        sched.enqueue(t.clone()).unwrap();
        let popped = sched.pop_next_batch(PowerMode::Performance);
        sched.mark_finished(&popped[0], true);
        assert!(matches!(
            sched.enqueue(t),
            Err(JarvisError::DuplicateAction(_))
        ));
        assert!(!TaskScheduler::can_auto_retry(RiskTier::IrreversibleOrFinancial, 0, 3));
        assert!(!TaskScheduler::can_auto_retry(RiskTier::ExternalConsequential, 0, 3));
        assert!(TaskScheduler::can_auto_retry(RiskTier::ReadOnly, 0, 3));
    }

    #[test]
    fn circuit_breaker_opens_and_recovers() {
        let mut cb = CircuitBreaker::new(2, 1000);
        cb.record_failure(100);
        assert!(!cb.is_open(150));
        cb.record_failure(200);
        assert!(cb.is_open(500));
        assert!(!cb.is_open(1300));
        cb.record_success();
        assert_eq!(cb.consecutive_failures, 0);
    }
}
