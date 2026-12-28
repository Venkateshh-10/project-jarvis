# Sample Offline Command & Workflow Library

All workflows in `workflows/` run **100% offline with zero LLM inference** via the Level 0 Rust engine and native Android adapters.

## Built-in Offline Commands (English, Tamil & Tanglish)

| Command Example | Language | Tool Invoked | Risk Tier |
| --- | --- | --- | --- |
| `Open Calculator and compute 250 × 48` | EN | `calculator.compute` (`12000`) | LocalReversible |
| `calculator open pannu` | Tanglish | `app.launch` (`com.google.android.calculator`) | LocalReversible |
| `open calender` (typo) | EN (fuzzy) | `app.launch` (`com.google.android.calendar`) | LocalReversible |
| `set a 5 minute timer` / `5 nimisham timer vai` | EN / Tanglish | `clock.set_timer` (`300s`) | LocalReversible |
| `set alarm for 7:30 pm` | EN | `clock.set_alarm` (`19:30`) | LocalReversible |
| `check battery status` | EN | `device.battery_status` | ReadOnly |
| `turn torch on` / `flashlight off` | EN | `hardware.torch` | LocalReversible |
| `volume mute` / `volume up` | EN | `device.volume` | LocalReversible |
| `dnd on` / `do not disturb off` | EN | `device.dnd` | LocalReversible |
| `check my calendar` | EN | `calendar.list_events` | ReadOnly |
| `read notifications` | EN | `notification.list` | ReadOnly |
| `reply to notification with "On my way"` | EN | `notification.inline_reply` | **ExternalConsequential** (requires confirmation) |
| `go home` / `go back` / `open recents` | EN | `system.global_action` | LocalReversible |
| `inspect screen` | EN | `ui.inspect_tree` | ReadOnly |
| `jarvis stop` / `niruthu` / `நிறுத்து` | EN / Tanglish / Tamil | **Emergency Stop** | Out-of-band |

## Workflow Definitions

- [workflows/calculator_compute.json](../workflows/calculator_compute.json)
- [workflows/morning_briefing.json](../workflows/morning_briefing.json) — demonstrates parallel wave execution (`s1`, `s2`, `s3` run concurrently, then `s4`).
- [workflows/timer_and_alarm.json](../workflows/timer_and_alarm.json) — demonstrates `foreground_ui` lock serialization and templated variables.
- [workflows/focus_mode.json](../workflows/focus_mode.json) — demonstrates parallel independent device actions with resource locks.
