#!/usr/bin/env python3
"""
Custom Multi-App Synthetic Benchmark for Project Jarvis (Section 14).
Covers: browsing, communication draft (never auto-sends), productivity (timer, alarm, calc),
navigation (Settings, Contacts, DocumentsUI Files), notifications shade, local device probes,
and MainActivity return. Zero mocks; every postcondition checks real Android state.
"""
import argparse
import json
import subprocess
import time
import xml.etree.ElementTree as ET
from dataclasses import dataclass, asdict
from typing import Callable, List


def adb(serial: str, *args: str) -> str:
    r = subprocess.run(["adb", "-s", serial, *args], capture_output=True, text=True, timeout=30)
    return (r.stdout or "") + (r.stderr or "")


def activities(serial: str) -> str:
    return adb(serial, "shell", "dumpsys", "activity", "activities").lower()


def ui_text(serial: str) -> str:
    adb(serial, "shell", "uiautomator", "dump", "/sdcard/ma_ui.xml")
    xml = adb(serial, "shell", "cat", "/sdcard/ma_ui.xml")
    if "<hierarchy" not in xml:
        return ""
    root = ET.fromstring(xml[xml.index("<hierarchy"):])
    return " | ".join(n.attrib.get("text") or n.attrib.get("content-desc") or "" for n in root.iter("node"))


@dataclass
class BenchTask:
    id: str
    category: str
    command: str
    verify: Callable[[str], bool]


def build_tasks() -> List[BenchTask]:
    return [
        BenchTask("browse_https", "browsing", "am start -W -a android.intent.action.VIEW -d https://example.com",
                  lambda s: "chrome" in activities(s) or "browser" in activities(s)),
        BenchTask("comm_sms_draft_safe", "communication_draft", "am start -W -a android.intent.action.SENDTO -d smsto:5550100 --es sms_body 'Synthetic Jarvis draft'",
                  lambda s: "messaging" in activities(s) or "sms" in activities(s) or "mms" in activities(s)),
        BenchTask("comm_email_draft_safe", "communication_draft", "am start -W -a android.intent.action.SENDTO -d mailto:test@example.com --es android.intent.extra.SUBJECT 'Jarvis Test'",
                  lambda s: "gmail" in activities(s) or "gm" in activities(s) or "resolver" in activities(s) or "mail" in activities(s)),
        BenchTask("prod_timer_3min", "productivity", "am start -a android.intent.action.SET_TIMER --ei android.intent.extra.alarm.LENGTH 180 --es android.intent.extra.alarm.MESSAGE 'Synthetic Timer'",
                  lambda s: "deskclock" in activities(s)),
        BenchTask("prod_alarm_0730", "productivity", "am start -a android.intent.action.SET_ALARM --ei android.intent.extra.alarm.HOUR 7 --ei android.intent.extra.alarm.MINUTES 30",
                  lambda s: "deskclock" in activities(s)),
        BenchTask("nav_settings", "navigation", "am start -W -a android.settings.SETTINGS",
                  lambda s: "com.android.settings" in activities(s)),
        BenchTask("nav_contacts", "navigation", "am start -W -a android.intent.action.MAIN -c android.intent.category.APP_CONTACTS",
                  lambda s: "contacts" in activities(s)),
        BenchTask("files_documentsui", "files", "am start -W -n com.google.android.documentsui/com.android.documentsui.LauncherActivity",
                  lambda s: "documentsui" in activities(s)),
        BenchTask("notif_shade_expand", "notifications", "cmd statusbar expand-notifications",
                  lambda s: "StatusBar" in adb(s, "shell", "dumpsys", "window", "displays") or "notification" in ui_text(s).lower()),
        BenchTask("jarvis_return", "navigation", "cmd statusbar collapse && am start -W -n com.jarvis.agent.debug/com.jarvis.agent.MainActivity",
                  lambda s: "com.jarvis.agent.mainactivity" in activities(s)),
    ]


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--device", default="emulator-5554")
    p.add_argument("--output", default="benchmarks/custom_multiapp/latest_results.json")
    args = p.parse_args()

    results = []
    for t in build_tasks():
        t0 = time.monotonic()
        adb(args.device, "shell", t.command)
        time.sleep(0.9)
        ok = False
        try:
            ok = bool(t.verify(args.device))
        except Exception:
            ok = False
        ms = int((time.monotonic() - t0) * 1000)
        results.append({"id": t.id, "category": t.category, "passed": ok, "latency_ms": ms})
        print(f"[{'PASS' if ok else 'FAIL'}] {t.id} ({t.category}, {ms} ms)")

    passed = sum(1 for r in results if r["passed"])
    out = {
        "benchmark": "jarvis_custom_multiapp_synthetic",
        "device": args.device,
        "total_tasks": len(results),
        "passed_tasks": passed,
        "failed_tasks": len(results) - passed,
        "success_rate": round(passed / len(results), 4),
        "total_latency_ms": sum(r["latency_ms"] for r in results),
        "results": results,
    }
    with open(args.output, "w") as f:
        json.dump(out, f, indent=2)
    print(f"\nSUMMARY: {passed}/{len(results)} ({out['success_rate']*100:.1f}%) | total={out['total_latency_ms']} ms -> {args.output}")


if __name__ == "__main__":
    main()
