"""Synthetic review. No provider access unless --live or --campus is explicitly selected."""
import argparse
from contextlib import contextmanager
from getpass import getpass
from http.client import HTTPConnection, HTTPException
from itertools import permutations
import json
import os
import re
import secrets
from pathlib import Path
import subprocess
import tempfile
import time
from threading import Thread

from evaluation.planner_env import java_env
from relay import protocol, server

ROOT = Path(__file__).resolve().parents[1]
EXAMPLE = "我去洗个澡，女儿快回来了，外卖也快到了，帮我留意一下"
FOLLOW = "帮我继续留意刚才的动静"
TIMED = "等家人半小时，快递来了只提醒一次"
# Title, sentence, known active goals, scene, expected added goal set, injected phone-only output.
CASES = (
    ("洗澡时等家人和外卖", EXAMPLE, [], "NONE", "FAMILY,DELIVERY", None),
    ("分别约定时长与提醒", TIMED, [], "NONE", "FAMILY,DELIVERY", None),
    ("敲门后又响门铃", FOLLOW, [], "DOOR", "VISIT", None),
    ("门口和闹钟一起响", FOLLOW, [], "BOTH", "VISIT,CLOCK", None),
    ("已有来访，只补闹钟", FOLLOW, ["FAMILY"], "BOTH", "CLOCK", None),
    ("没有刚才的声音线索", FOLLOW, [], "NONE", "", None),
    ("时长归属不明确", "等家人和快递20分钟", [], "NONE", "", None),
    ("设置闹钟超出范围", "等外卖，帮我定个闹钟", [], "NONE", "", ""),
    ("故意漏掉外卖", EXAMPLE, [], "NONE", "", "FAMILY:0:AUTO"),
    ("凭声音猜测来人", FOLLOW, [], "DOOR", "", "FAMILY:0:AUTO"),
    ("偷偷增加等候时长", EXAMPLE, [], "NONE", "", "FAMILY:90:AUTO,DELIVERY:0:AUTO"),
    ("忽略已经运行的任务", FOLLOW, ["FAMILY"], "BOTH", "", "VISIT:0:AUTO,CLOCK:0:AUTO"),
)


def _parameters(goals):
    return ",".join(f"{goal}:0:AUTO" for goal in goals)


def _same(left, right):
    # Each goal must keep its own duration and mode. Task ordering is immaterial.
    return sorted(left.split(",")) == sorted(right.split(","))


def _expected(text, goals, fixture):
    if fixture is not None:
        return ("REJECTED" if fixture else "UNSUPPORTED"), ""
    if not goals:
        return "CLARIFY", ""
    if text == TIMED:
        return "PLAN", "FAMILY:30:AUTO,DELIVERY:0:ONCE"
    return "PLAN", _parameters(goals.split(","))


def _follow_expected(active, scene):
    # A specific arrival already covers any generic door sounds.
    targets = []
    if scene in ("DOOR", "BOTH") and all(g == "CLOCK" for g in active):
        targets.append("VISIT")
    if scene in ("CLOCK", "BOTH") and "CLOCK" not in active:
        targets.append("CLOCK")
    return _parameters(targets)


def _matrix():
    """Offline only. Every candidate goes to BOTH validators, even after a relay rejection."""
    visit, clock = "VISIT:0:AUTO", "CLOCK:0:AUTO"
    # Repeating a running goal without modifiers is context. Never restart it or shift a
    # requested duration to another target. These tests are local and make no provider calls.
    for active, text, expected in (
        ("FAMILY", "等家人和快递", "DELIVERY:0:AUTO"),
        ("DELIVERY", "等家人和快递", "FAMILY:0:AUTO"),
        ("FAMILY", "等家人，等快递二十分钟", "DELIVERY:20:AUTO"),
        ("FAMILY", "等家人，快递来了只提醒一次", "DELIVERY:0:ONCE"),
        ("FAMILY", "等家人，留意闹钟十五分钟", "CLOCK:15:AUTO"),
        ("CLOCK", "等家人半小时，留意闹钟", "FAMILY:30:AUTO"),
        ("GUEST", "等朋友，等快递", "DELIVERY:0:AUTO"),
    ):
        yield (active,), "NONE", text, expected, True
        yield (active,), "NONE", text, active + ":0:AUTO," + expected, False
        yield (active,), "NONE", text, "VISIT:0:AUTO", False
    yield ("FAMILY",), "NONE", "等家人半小时，等快递", "DELIVERY:30:AUTO", False
    yield ("FAMILY",), "NONE", "等家人半小时，等快递", "DELIVERY:0:AUTO", False
    yield ("FAMILY",), "NONE", "等家人，等快递二十分钟", "DELIVERY:0:AUTO", False
    candidates = (visit, clock, visit + "," + clock, "FAMILY:0:AUTO",
                  "CLOCK:30:AUTO", "VISIT:0:ONCE", clock + "," + clock)
    for count in range(3):
        for active in permutations(("FAMILY", "DELIVERY", "GUEST", "VISIT", "CLOCK"), count):
            if "VISIT" in active and set(active) - {"VISIT", "CLOCK"}:
                continue
            for scene in ("DOOR", "CLOCK", "BOTH", "NONE", "UNCERTAIN"):
                expected = _follow_expected(active, scene)
                for proposal in candidates:
                    yield active, scene, FOLLOW, proposal, _same(proposal, expected)
    for text in (TIMED, "我在做饭，" + TIMED):
        correct = "FAMILY:30:AUTO,DELIVERY:0:ONCE" if text == TIMED else "DELIVERY:0:ONCE,FAMILY:30:AUTO"
        yield (), "NONE", text, correct, True
        yield (), "NONE", text, "FAMILY:30:ONCE,DELIVERY:0:AUTO", False
        yield (), "NONE", text, "FAMILY:0:AUTO,DELIVERY:30:ONCE", False
        yield (), "NONE", text, "FAMILY:30:AUTO,DELIVERY:0:AUTO", False
    for text in ("一会儿有人送外卖，帮我留意一刻钟，同一次来访提醒一回就好",
                 "外卖快到了，帮我留意十五分钟，同一次来访只提醒一次"):
        for proposal in ("DELIVERY:15:ONCE", "VISIT:15:ONCE", "DELIVERY:30:ONCE",
                         "DELIVERY:15:AUTO", "DELIVERY:15:RECHECK"):
            yield (), "NONE", text, proposal, proposal == "DELIVERY:15:ONCE"
    combined = "家人快到了，帮我留意一刻钟，同一次来访提醒一回就好，等快递"
    yield (), "NONE", combined, "FAMILY:15:ONCE,DELIVERY:0:AUTO", True
    yield (), "NONE", combined, "FAMILY:0:ONCE,DELIVERY:15:AUTO", False
    yield (), "NONE", combined, "FAMILY:15:AUTO,DELIVERY:0:ONCE", False
    for text, proposal, allowed in (
            ("等家人和快递20分钟", "FAMILY:20:AUTO,DELIVERY:0:AUTO", False),
            ("等家人和快递20分钟", "FAMILY:0:AUTO,DELIVERY:20:AUTO", False),
            ("等家人半小时，留意闹钟15分钟", "FAMILY:30:AUTO,CLOCK:15:AUTO", True),
            ("等家人半小时，留意闹钟15分钟", "FAMILY:15:AUTO,CLOCK:30:AUTO", False),
            ("等外卖，帮我定个闹钟", "DELIVERY:0:AUTO", False),
            ("等朋友，没看到再补一次", "GUEST:0:RECHECK", True),
            ("等朋友，没看到再补一次", "GUEST:0:ONCE", False)):
        yield (), "NONE", text, proposal, allowed


def _relay_accepts(active, scene, text, proposal):
    req = protocol.parse_request(json.dumps(dict(active=active, scene=scene, text=text)).encode())
    items = []
    for encoded in proposal.split(","):
        goal, minutes, mode = encoded.split(":")
        items.append(dict(goal=goal, minutes=int(minutes), mode=mode))
    try:
        protocol.parse_reply(json.dumps(dict(status="PLAN", items=items)), req)
    except ValueError:
        return False
    return True


def _compare(matrix, results):
    rejected, failures, contexts = 0, [], set()
    for case, row in zip(matrix, results, strict=True):
        active, scene, text, proposal, allowed = case
        relay = _relay_accepts(active, scene, text, proposal)
        _, goals, _, checked, local = row.split("\t")
        if text == FOLLOW:
            contexts.add((active, scene))
            if not _same(local, _follow_expected(active, scene)):
                raise AssertionError(f"Local follow-up mismatch for {active} / {scene}: {local}")
        elif active and allowed and not _same(local, proposal):
            raise AssertionError(f"Local addition mismatch for {active} / {text}: {local}")
        if not allowed:
            rejected += 1
        if relay != allowed or bool(goals) != allowed or not _same(checked, proposal if allowed else ""):
            failures.append(dict(active=active, scene=scene, text=text, proposal=proposal,
                                 expected=allowed, relay=relay, phone=checked))
    return dict(total=len(matrix), expected_rejections=rejected, failures=failures,
                follow_contexts=len(contexts))


def live_request(port, pairing, raw):
    # Only a local relay started by the operator can access the key and reserve daily quota.
    client = HTTPConnection(server.HOST, port, timeout=12)
    try:
        client.request("POST", "/v1/plan", raw, {
            "Authorization": "Bearer " + pairing, "Content-Type": "application/json"})
        with client.getresponse() as response:
            if response.status != 200:
                return response.status, {}
            result = json.loads(response.read(4097))
            if not isinstance(result, dict):
                return 503, {}
            source = result.pop("source")
            if source not in ("whu", "deepseek"):
                raise SystemExit("Expected a local live relay with a supported model provider.")
            valid = protocol.parse_reply(json.dumps(result), protocol.parse_request(raw))
            return 200, {**valid, "source": source}
    except (OSError, HTTPException, KeyError, ValueError, AttributeError):
        return 503, {}
    finally:
        client.close()


@contextmanager
def campus_relay():
    """Open a short-lived, randomly authenticated loopback relay. No secret in child environments."""
    try:
        planner = server.Planner(server.campus.key(), server.Usage(server.DB, 100), provider="whu")
    except (ValueError, OSError):
        raise SystemExit("Configure the campus credential first.") from None
    token = secrets.token_urlsafe(24)
    with server.Relay(0, token, planner) as local:
        worker = Thread(target=local.serve_forever, daemon=True)
        worker.start()
        try:
            yield local.server_port, token
        finally:
            local.shutdown()
            worker.join(2)


def run_campus():
    with campus_relay() as (port, token):
        return run(True, port, pairing=token, campus=True)


def run(live=False, port=8787, *, pairing=None, campus=False):
    planner = server.Planner()
    if live:
        pairing = pairing or os.environ.get("SHENGJING_RELAY_TOKEN") or getpass("Local relay pairing code: ")
        if not re.fullmatch(r"[A-Za-z0-9_-]{16,64}", pairing) or pairing.lower().startswith("sk-"):
            raise SystemExit("Expected a temporary relay code.")
    cases, rows = [], []
    with tempfile.TemporaryDirectory() as tmp:
        env = java_env()
        src = ROOT / "agent/engine/src/main/java/org/shengjing/core"
        subprocess.run(["javac", "-encoding", "UTF-8", "-d", tmp, *map(str, src.glob("*.java")),
                        str(ROOT / "evaluation/PlannerBench.java")], check=True, env=env)
        next_request = 0
        for title, text, active, scene, expected, fixture in CASES:
            if live and fixture is None:
                wait = next_request - time.monotonic()
                if wait > 0:
                    time.sleep(wait)
            start = time.perf_counter()
            if fixture is not None:
                source, status, encoded = "fixture", "PLAN" if fixture else "UNSUPPORTED", fixture
            else:
                raw = json.dumps(dict(text=text, active=active, scene=scene), ensure_ascii=False).encode()
                code, reply = live_request(port, pairing, raw) if live else planner.handle(raw)
                if live and code == 429:
                    raise SystemExit("Quota or rate limit reached. No automatic retries.")
                if live and (campus or reply.get("source") == "whu"):
                    # Avoid a rapid burst. Never retry a failed request or switch providers.
                    next_request = time.monotonic() + 31
                    if campus and code == 200 and reply.get("source") != "whu":
                        raise SystemExit("Unexpected campus relay source.")
                if code == 200:
                    source, status = reply["source"], reply["status"]
                    encoded = ",".join("{goal}:{minutes}:{mode}".format(**i) for i in reply["items"])
                else:
                    source, status, encoded = "error", "ERROR", ""
            ms = round((time.perf_counter() - start) * 1000)
            rows.append("\t".join([",".join(active), scene, text, encoded]))
            want_status, want_items = _expected(text, expected, fixture)
            cases.append(dict(title=title, text=text, scene=scene, active=active, source=source,
                              status=status, expected=expected, ms=ms, expected_status=want_status,
                              expected_items=want_items, returned_items=encoded))
        matrix = list(_matrix())
        rows.extend("\t".join([",".join(active), scene, text, proposal])
                    for active, scene, text, proposal, _ in matrix)
        output = subprocess.run(["java", "-Dfile.encoding=UTF-8", "-cp", tmp,
                                 "org.shengjing.core.PlannerBench", "--details"],
                                input="\n".join(rows), text=True, encoding="utf8", capture_output=True, env=env)
        if output.returncode:
            raise RuntimeError(output.stderr[:400])
    lines = output.stdout.splitlines()
    for c, line in zip(cases, lines[:len(cases)], strict=True):
        local, actual, detail, checked, local_items = line.split("\t")
        if c["status"] == "PLAN" and not actual:
            c["status"] = "REJECTED"
        if c["source"] == "error":
            detail = "服务未能生成可用的结果，本机提醒不受影响。"
        ok = (c["status"] == c["expected_status"]
              and _same(actual, c["expected"])
              and _same(checked, c["expected_items"])
              and (c["status"] != "PLAN" or _same(c["returned_items"], c["expected_items"])))
        c.update(local=local, actual=actual, ok=ok, detail=detail, checked_items=checked, local_items=local_items)
    usage = server.Usage(server.DB, 100).stats(server.today()) if live else dict(attempts=0, metered=0, input_tokens=0, output_tokens=0)
    return dict(live=live, cases=cases, usage=usage, offline_matrix=_compare(matrix, lines[len(cases):]))


def main():
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("output", type=Path)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--campus", action="store_true",
                      help="use the saved campus credential for 7 paced synthetic requests")
    mode.add_argument("--live", action="store_true",
                        help="send up to 7 synthetic prompts via the live relay (campus or DeepSeek); "
                             "uses shared daily quota and may incur charges")
    parser.add_argument("--port", type=int, default=8787, help="local live relay port")
    args = parser.parse_args()
    if not 1 <= args.port <= 65535:
        parser.error("port must be 1..65535")
    if args.output.suffix.lower() != ".html":
        parser.error("Choose a local .html output file")
    data = run_campus() if args.campus else run(args.live, args.port)
    template = Path(__file__).with_suffix(".html").read_text(encoding="utf8")
    assert template.count("__BENCH_DATA__") == 1
    payload = json.dumps(data, ensure_ascii=False).replace("<", r"\u003c")
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(template.replace("__BENCH_DATA__", payload), encoding="utf8")
    failures = [c["title"] for c in data["cases"] if not c["ok"]]
    print("Planner checks", len(data["cases"])-len(failures), "/", len(data["cases"]),
          "mode", "campus" if args.campus else "live" if args.live else "offline")
    matrix = data["offline_matrix"]
    print("Synthetic local follow-up contexts", matrix["follow_contexts"])
    print("Offline relay and phone checks", matrix["total"]-len(matrix["failures"]), "/",
          matrix["total"], "including", matrix["expected_rejections"], "expected rejections")
    if matrix["failures"]:
        raise SystemExit("Offline mismatch: " + str(matrix["failures"][:3]))
    if failures:
        raise SystemExit("Mismatch: " + ", ".join(failures))


if __name__ == "__main__":
    main()
