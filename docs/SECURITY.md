# Security, Authorization Kernel & Privacy

Project Jarvis enforces least-privilege control through a **deterministic Rust authorization kernel (`jarvis-policy`) that operates independently of any LLM**.

## Core Security Guarantees

1. **AI proposes; deterministic code authorizes and executes.**
   - Neither local LLMs nor cloud models hold shell access, Shizuku binders, Accessibility dispatch rights, or raw credentials.
   - Every proposed action is converted to a typed `ActionProposal` and checked against `PolicyEngine` before reaching `UniversalExecutionEngine`.

2. **Prompt-Injection Fencing & Untrusted Data Separation.**
   - Inputs carry an explicit `TrustLevel`: `OwnerDirect`, `OwnerApprovedWorkflow`, `UntrustedScreen`, `UntrustedNotification`, `UntrustedWeb`, `UntrustedDocument`, or `UntrustedMcpPeer`.
   - `jarvis-policy` rejects privilege escalation, send/delete/payment/settings actions, and permission changes originating from untrusted content unless explicitly initiated and confirmed by the owner.
   - Built-in pattern scanner flags prompt-injection indicators (e.g., instructions embedded in screen text/notifications attempting to override policy, exfiltrate secrets, or trigger tool calls).

3. **Capability Profiles (No Silent Escalation).**
   - `StandardUnrooted` -> `ShizukuAuthorized` -> `AdbDevelopment` -> `ManagedTestDevice`.
   - The execution engine falls back gracefully between permitted strategies, and **never** silently escalates privileges.

4. **Risk Tiers & Explicit Confirmations.**
   - `ReadOnly` (Low): battery, clock, listing reminders, reading UI tree.
   - `LocalReversible` (Medium): opening apps, setting timers/alarms, adjusting volume, creating local drafts.
   - `ExternalConsequential` (High): sending SMS/messages/emails, inline replies, making calls, uploading files, toggling sensitive connectivity. Requires owner approval unless explicitly whitelisted for a specific workflow.
   - `IrreversibleOrFinancial` (Critical): payments, deletions, account/security modifications, remote commands. **Always** requires fresh explicit owner confirmation; never auto-retried.

5. **Duplicate-Action Prevention & Idempotency.**
   - Every high/critical action carries a deterministic `idempotency_key` recorded in the transactional SQLite `idempotency_ledger`.
   - Retries cannot duplicate payments, messages, or deletions.

6. **Out-of-Band Emergency Stop.**
   - Backed by an atomic `stop_epoch` counter in `jarvis-policy` plus a volatile flag in Kotlin.
   - Pressing stop (HUD, notification, voice stop phrase, or hardware shortcut) immediately bumps the epoch so no new action can dispatch, independent of LLM inference.
   - Reports exact state: `CancellationRequested`, `CancellationConfirmed`, or `CancellationUnconfirmed`.

7. **Redacted Local Audit Trail & Secrets Protection.**
   - API keys, bearer tokens, OTPs, passwords, authorization headers, and credit-card-like digit sequences are scrubbed before logging, exporting, or sending to cloud providers.
   - Credentials are stored in `KeystoreVault` backed by Android Keystore `AES-256-GCM`.
   - IME service **never** records arbitrary keystrokes, passwords, or sensitive input fields (`TYPE_TEXT_VARIATION_PASSWORD`, etc.).
   - No public unauthenticated device-control endpoints. Local MCP/IPC requires a random scoped bearer token with expiry and revocation.
   - Cloud context transfer is opt-in, redacted, budgeted, and disabled by default.

8. **Android Platform Protections Preserved.**
   - Project Jarvis never attempts to bypass biometric prompts, lock-screen authentication, `FLAG_SECURE` screens, OTP dialogs, or Android permission controls.
   - Actions requiring unlocked device state fail clearly with a structured explanation when locked.
