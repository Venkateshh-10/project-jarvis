use jarvis_core::{sha256_hex, JarvisError};
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

pub const CURRENT_SCHEMA_VERSION: u32 = 1;
pub const BACKUP_MAGIC: &str = "JVBK";

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum MemoryScope {
    Preference,
    ContactAlias,
    Routine,
    SavedSkill,
    ApprovedFact,
    TaskOutcome,
    AppMap,
    Correction,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct MemoryEntry {
    pub id: String,
    pub scope: MemoryScope,
    pub key: String,
    pub value: String,
    pub tags: Vec<String>,
    pub owner_approved: bool,
    pub updated_at_ms: u64,
}

/// Encrypted backup envelope metadata (`JVBK`). Actual AES-256-GCM wrapping runs in Android KeystoreVault.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct BackupEnvelope {
    pub magic: String,
    pub schema_version: u32,
    pub created_at_ms: u64,
    pub iv_base64: String,
    pub ciphertext_base64: String,
    pub payload_sha256: String,
    pub encrypted: bool,
}

impl BackupEnvelope {
    pub fn build(iv_base64: String, ciphertext_base64: String, created_at_ms: u64) -> Self {
        let payload_sha256 = sha256_hex(format!("{}|{}", iv_base64, ciphertext_base64).as_bytes());
        Self {
            magic: BACKUP_MAGIC.to_string(),
            schema_version: CURRENT_SCHEMA_VERSION,
            created_at_ms,
            iv_base64,
            ciphertext_base64,
            payload_sha256,
            encrypted: true,
        }
    }

    pub fn verify(&self) -> Result<(), JarvisError> {
        if self.magic != BACKUP_MAGIC {
            return Err(JarvisError::InvalidInput("invalid backup magic header".into()));
        }
        if self.schema_version > CURRENT_SCHEMA_VERSION {
            return Err(JarvisError::InvalidInput(format!(
                "backup schema v{} is newer than supported v{}",
                self.schema_version, CURRENT_SCHEMA_VERSION
            )));
        }
        let expected = sha256_hex(format!("{}|{}", self.iv_base64, self.ciphertext_base64).as_bytes());
        if expected != self.payload_sha256 {
            return Err(JarvisError::InvalidInput("backup integrity checksum mismatch".into()));
        }
        Ok(())
    }
}

/// Lightweight in-memory index mirroring SQLite FTS5 for host unit tests and fast alias lookups.
#[derive(Default)]
pub struct MemoryIndex {
    entries: BTreeMap<String, MemoryEntry>,
}

impl MemoryIndex {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn upsert(&mut self, entry: MemoryEntry) {
        self.entries.insert(entry.id.clone(), entry);
    }

    pub fn delete(&mut self, id: &str) -> Option<MemoryEntry> {
        self.entries.remove(id)
    }

    pub fn search(&self, query: &str, limit: usize) -> Vec<&MemoryEntry> {
        let terms: Vec<String> = query
            .to_ascii_lowercase()
            .split_whitespace()
            .map(String::from)
            .collect();
        if terms.is_empty() {
            return self.entries.values().take(limit).collect();
        }
        let mut scored: Vec<(&MemoryEntry, usize)> = self
            .entries
            .values()
            .filter_map(|e| {
                let haystack = format!("{} {} {}", e.key, e.value, e.tags.join(" ")).to_ascii_lowercase();
                let hits = terms.iter().filter(|t| haystack.contains(t.as_str())).count();
                if hits > 0 { Some((e, hits)) } else { None }
            })
            .collect();
        scored.sort_by(|a, b| b.1.cmp(&a.1).then_with(|| b.0.updated_at_ms.cmp(&a.0.updated_at_ms)));
        scored.into_iter().take(limit).map(|(e, _)| e).collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn searches_and_verifies_backup_envelope() {
        let mut idx = MemoryIndex::new();
        idx.upsert(MemoryEntry {
            id: "m1".into(),
            scope: MemoryScope::ContactAlias,
            key: "amma".into(),
            value: "Mom mobile contact".into(),
            tags: vec!["tamil".into(), "family".into()],
            owner_approved: true,
            updated_at_ms: 10,
        });
        assert_eq!(idx.search("amma tamil", 5).len(), 1);

        let env = BackupEnvelope::build("iv123".into(), "cipher456".into(), 100);
        assert!(env.verify().is_ok());
        let mut bad = env.clone();
        bad.ciphertext_base64 = "tampered".into();
        assert!(bad.verify().is_err());
    }
}
