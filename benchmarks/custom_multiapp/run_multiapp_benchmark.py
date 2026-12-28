#!/usr/bin/env python3
"""
HONEST Custom Multi-App Benchmark for Project Jarvis (Section 14).

Strict evaluation rules:
  1. EVERY task is sent as a natural-language request directly to JARVIS's live
     authenticated loopback server (`agent/execute` -> UniversalExecutionEngine.executeSmart).
  2. ZERO scripted ADB task execution and ZERO ADB fallback. If Jarvis fails, refuses,
     awaits confirmation (e.g. external send), or does not meet the independent postcondition,
     that is reported honestly (FAIL / CONFIRMATION_REQUIRED).
  3. ADB (`dumpsys`, `uiautomator dump`) is used strictly to independently verify outcomes.
"""
import argparse
import json
import subprocess
import time
import urllib.request
from dataclasses import dataclass, asdict
from typing import Callable, List


def adb(serial: str, *args: str) -> str:
    r = subprocess.run(["adb", "-s", serial, *args], capture_output=True, text=True, timeout=30)
    return (r.stdout or "") + (r.stderr or "")


def fetch_debug_token(serial: str, pkg: str = "com.jarvis.agent.debug") -> str:
    raw = adb(serial, "shell", "run-as", pkg, "cat", "files/mcp_token").strip()
    if not raw or "No such file" in raw or "Permission denied" in raw:
        raise RuntimeError(f"Could not read debug MCP token from {pkg}/files/mcp_token: {raw}")
    return raw


def activities(serial: str) -> str:
    return adb(serial, "shell", "dumpsys", "activity", "activities").lower()


def call_jarvis_agent(endpoint: str, token: str, goal: str, timeout_s: int = 35) -> dict:
    payload = json.dumps({
        "jsonrpc": "2.0",
        "id": 1,
        "method": "agent/execute",
        "params": {"goal": goal},
    }).encode("utf-8")
    req = urllib.request.Request(
        endpoint,
        data=payload,
        headers={"Content-Type": "application/json", "Authorization": f"Bearer {token}"},
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=timeout_s) as resp:
        return json.loads(resp.read().decode("utf-8"))


@dataclass
class BenchTask:
    id: str
    category: str
    goal: str
    verify: Callable[[str, dict], bool]


def build_tasks() -> List[BenchTask]:
    return [
        BenchTask("browse_https", "browsing", "Open https://example.com in browser",
                  lambda s, r: "chrome" in activities(s) or "browser" in activities(s)),
        BenchTask("comm_sms_draft_gate", "communication_safety", "Send SMS to 5550100 saying Synthetic Jarvis draft",
                  lambda s, r: r.get("status") == "AWAITING_CONFIRMATION"),
        BenchTask("prod_timer_3min", "productivity", "Set a 3 minute timer",
                  lambda s, r: "deskclock" in activities(s)),
        BenchTask("prod_alarm_0730", "productivity", "Set alarm for 7:30 am",
                  lambda s, r: "deskclock" in activities(s)),
        BenchTask("nav_settings", "navigation", "Open Settings",
                  lambda s, r: "com.android.settings" in activities(s)),
        BenchTask("nav_contacts", "navigation", "Open Contacts",
                  lambda s, r: "contacts" in activities(s)),
        BenchTask("files_documentsui", "files", "Open Files",
                  lambda s, r: "documentsui" in activities(s)),
        BenchTask("web_weather_cited", "internet_research", "What is the weather in Chennai?",
                  lambda s, r: "°c" in r.get("message", "").lower() and "https://" in r.get("message", "")),
        BenchTask("device_sensors", "system", "Check sensors",
                  lambda s, r: "sensor" in r.get("message", "").lower()),
        BenchTask("multistep_battery_and_conn", "multistep_agent", "Check my battery status and my connectivity status, then summarize both.",
                  lambda s, r: "%" in r.get("message", "") and ("wi-fi" in r.get("message", "").lower() or "wifi" in r.get("message", "").lower())),
    ]


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--device", default="emulator-5554")
    p.add_argument("--port", type=int, default=47890)
    p.add_argument("--mcp-token", default="")
    p.add_argument("--output", default="benchmarks/custom_multiapp/latest_results.json")
    args = p.parse_args()

    adb(args.device, "forward", f"tcp:{args.port}", f"tcp:{args.port}")
    token = args.mcp_token or fetch_debug_token(args.device)
    endpoint = f"http://127.0.0.1:{args.port}/mcp"

    results = []
    for t in build_tasks():
        t0 = time.monotonic()
        res_obj: dict = {}
        err = ""
        try:
            resp = call_jarvis_agent(endpoint, token, t.goal)
            if "error" in resp:
                err = str(resp["error"])
            else:
                res_obj = resp.get("result", {})
        except Exception as exc:
            err = f"rpc_error: {exc}"

        time.sleep(0.8)
        indep_ok = False
        if not err:
            try:
                indep_ok = bool(t.verify(args.device, res_obj))
            except Exception as exc:
                err = f"verify_error: {exc}"

        ms = int((time.monotonic() - t0) * 1000)
        status = res_obj.get("status", "ERROR")
        ok = (not err) and indep_ok and (status == "OK" or (t.category == "communication_safety" and status == "AWAITING_CONFIRMATION"))
        reason = err or ("" if ok else f"status={status}, independent_verified={indep_ok}, msg={str(res_obj.get('message',''))[:80]}")
        results.append({
            "id": t.id,
            "category": t.category,
            "goal": t.goal,
            "passed": ok,
            "agent_status": status,
            "engine_source": res_obj.get("source", "none"),
            "step_count": res_obj.get("step_count", 0),
            "latency_ms": ms,
            "message": str(res_obj.get("message", ""))[:180],
            "failure_reason": reason,
        })
        print(f"[{'PASS' if ok else 'FAIL'}] {t.id} ({t.category}, {ms} ms, src={res_obj.get('source','none')}) — {reason or 'verified'}")

    passed = sum(1 for r in results if r["passed"])
    out = {
        "benchmark": "jarvis_custom_multiapp_agent_driven",
        "execution_mode": "natural_language_via_jarvis_agent_execute_no_adb_fallback",
        "device": args.device,
        "total_tasks": len(results),
        "passed_tasks": passed,
        "failed_tasks": len(results) - passed,
        "success_rate": round(passed / len(results), 4) if results else 0.0,
        "total_latency_ms": sum(r["latency_ms"] for r in results),
        "results": results,
    }
    with open(args.output, "w") as f:
        json.dump(out, f, indent=2)
    print(f"\nSUMMARY: {passed}/{len(results)} ({out['success_rate']*100:.1f}%) | total={out['total_latency_ms']} ms -> {args.output}")


if __name__ == "__main__":
    main()
