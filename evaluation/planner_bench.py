"""Reproduce the plan review on synthetic cases. No network unless --live is explicitly supplied."""
import argparse
from getpass import getpass
from http.client import HTTPConnection, HTTPException
import json
import os
import re
from pathlib import Path
import subprocess
import tempfile
import time

from relay import protocol, server

ROOT = Path(__file__).resolve().parents[1]
EXAMPLE = "我去洗个澡，女儿快回来了，外卖也快到了，帮我留意一下"
FOLLOW = "帮我继续留意刚才的动静"
# Title, sentence, known active goals, scene, expected added goal set, injected phone-only output.
CASES = (
    ("洗澡时等家人和外卖", EXAMPLE, [], "NONE", "FAMILY,DELIVERY", None),
    ("分别约定时长与提醒", "等家人半小时，快递来了只提醒一次", [], "NONE", "FAMILY,DELIVERY", None),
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
            if result.pop("source") != "deepseek":
                raise SystemExit("Expected a local live relay, received a simulation.")
            valid = protocol.parse_reply(json.dumps(result), protocol.parse_request(raw))
            return 200, {**valid, "source": "deepseek"}
    except (OSError, HTTPException, KeyError, ValueError, AttributeError):
        return 503, {}
    finally:
        client.close()


def run(live=False, port=8787):
    planner = server.Planner()
    if live:
        pairing = os.environ.get("SHENGJING_RELAY_TOKEN") or getpass("Local relay pairing code: ")
        if not re.fullmatch(r"[A-Za-z0-9_-]{16,64}", pairing) or pairing.lower().startswith("sk-"):
            raise SystemExit("Expected a temporary relay code.")
    cases, rows = [], []
    with tempfile.TemporaryDirectory() as tmp:
        src = ROOT / "agent/engine/src/main/java/org/shengjing/core"
        subprocess.run(["javac", "-encoding", "UTF-8", "-d", tmp, *map(str, src.glob("*.java")),
                        str(ROOT / "evaluation/PlannerBench.java")], check=True)
        for title, text, active, scene, expected, fixture in CASES:
            start = time.perf_counter()
            if fixture is not None:
                source, status, encoded = "fixture", "PLAN" if fixture else "UNSUPPORTED", fixture
            else:
                raw = json.dumps(dict(text=text, active=active, scene=scene), ensure_ascii=False).encode()
                code, reply = live_request(port, pairing, raw) if live else planner.handle(raw)
                if code == 200:
                    source, status = reply["source"], reply["status"]
                    encoded = ",".join("{goal}:{minutes}:{mode}".format(**i) for i in reply["items"])
                else:
                    source, status, encoded = "error", "ERROR", ""
            ms = round((time.perf_counter() - start) * 1000)
            rows.append("\t".join([",".join(active), scene, text, encoded]))
            cases.append(dict(title=title, text=text, scene=scene, active=active, source=source,
                              status=status, expected=expected, ms=ms))
        output = subprocess.run(["java", "-Dfile.encoding=UTF-8", "-cp", tmp, "org.shengjing.core.PlannerBench"],
                                input="\n".join(rows), text=True, encoding="utf8", capture_output=True)
        if output.returncode:
            raise RuntimeError(output.stderr[:400])
    for c, line in zip(cases, output.stdout.splitlines(), strict=True):
        local, actual, detail = line.split("\t")
        if c["status"] == "PLAN" and not actual:
            c["status"] = "REJECTED"
        if c["source"] == "error":
            detail = "服务未能生成可用的结果，本机提醒不受影响。"
        ok = c["source"] != "error" and sorted(actual.split(",")) == sorted(c["expected"].split(","))
        c.update(local=local, actual=actual, ok=ok, detail=detail)
    usage = server.Usage(server.DB, 100).stats(server.today()) if live else dict(attempts=0, metered=0, input_tokens=0, output_tokens=0)
    return dict(live=live, cases=cases, usage=usage)


def main():
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("output", type=Path)
    parser.add_argument("--live", action="store_true",
                        help="paid: send up to 7 synthetic prompts to DeepSeek using the shared daily ledger")
    parser.add_argument("--port", type=int, default=8787, help="local live relay port")
    args = parser.parse_args()
    if not 1 <= args.port <= 65535:
        parser.error("port must be 1..65535")
    if args.output.suffix.lower() != ".html":
        parser.error("Choose a local .html output file")
    data = run(args.live, args.port)
    template = Path(__file__).with_suffix(".html").read_text(encoding="utf8")
    assert template.count("__BENCH_DATA__") == 1
    payload = json.dumps(data, ensure_ascii=False).replace("<", r"\u003c")
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(template.replace("__BENCH_DATA__", payload), encoding="utf8")
    failures = [c["title"] for c in data["cases"] if not c["ok"]]
    print("Planner checks", len(data["cases"])-len(failures), "/", len(data["cases"]),
          "mode", "live" if args.live else "offline")
    if failures:
        raise SystemExit("Mismatch: " + ", ".join(failures))


if __name__ == "__main__":
    main()
