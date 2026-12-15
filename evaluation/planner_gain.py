"""Small, fixed synthetic paired comparison. No live traffic without --campus."""
import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path
import subprocess
import tempfile
import time

from evaluation import planner_bench as bench
from evaluation.planner_env import java_env
from relay import protocol

HERE = Path(__file__).resolve().parent
DIGEST = "011a2620ea39687b1d658605a96d58f4b4bf91490d8c142061caf6c7938ae6a9"


def cases():
    raw = (HERE / 'planner32-cases.json').read_bytes().replace(b'\r\n', b'\n')
    if hashlib.sha256(raw).hexdigest() != DIGEST:
        raise ValueError('Synthetic prompts differ from the frozen list. Do not send them.')
    return json.loads(raw)


def build_and_review(items, proposals):
    lines = ['\t'.join((','.join(r['active']), r['scene'], r['text'], p))
             for r, p in zip(items, proposals, strict=True)]
    src = HERE.parent / 'agent/engine/src/main/java/org/shengjing/core'
    with tempfile.TemporaryDirectory() as target:
        env = java_env()
        subprocess.run(['javac', '-encoding', 'UTF-8', '-d', target, *map(str, src.glob('*.java')),
                        str(HERE / 'PlannerBench.java')], check=True, env=env)
        result = subprocess.run(['java', '-Dfile.encoding=UTF-8', '-cp', target,
                                 'org.shengjing.core.PlannerBench', '--details'],
                                input='\n'.join(lines), text=True, encoding='utf8',
                                capture_output=True, check=True, env=env)
    return [line.split('\t')[-2:] for line in result.stdout.splitlines()]


def query(items, port, token, *, request=bench.live_request, pause=time.sleep):
    answers = []
    stopped = False
    for item in items:
        if stopped:
            answers.append(('NOT_SENT', '', None))
            continue
        if answers:
            pause(31)
        raw = json.dumps({k: item[k] for k in ('text', 'active', 'scene')},
                         ensure_ascii=False).encode('utf8')
        protocol.parse_request(raw)
        start = time.perf_counter()
        code, reply = request(port, token, raw)
        ms = round((time.perf_counter() - start) * 1000)
        # Store only checked enum values. No response text, account identifiers or routing details.
        if code == 200:
            if reply.get('source') != 'whu':
                raise ValueError('Unexpected provider')
            encoded = ','.join('{goal}:{minutes}:{mode}'.format(**i) for i in reply['items'])
            answers.append((reply['status'], encoded, ms))
        else:
            answers.append((f'HTTP_{code}', '', ms))
            stopped = code in (401, 403, 429)
    return answers


def compare(items, answers, reviews, *, live):
    totals = Counter()
    rows = []
    for item, (status, encoded, ms), (accepted, local) in zip(items, answers, reviews, strict=True):
        expected = item['expected']
        clarification = expected == 'CLARIFY'
        if clarification:
            totals['ambiguous'] += 1
            totals['ambiguous_local_draft'] += bool(local)
            totals['ambiguous_checked_draft'] += bool(accepted)
            if live:
                totals['clarification_returned'] += status == 'CLARIFY'
        else:
            totals['plan_cases'] += 1
            local_ok = bench._same(local, expected)
            ok = bench._same(accepted, expected)
            totals['local_exact'] += local_ok
            totals['local_wrong_draft'] += bool(local) and not local_ok
            totals['checked_exact'] += ok
            totals['checked_wrong_draft'] += bool(accepted) and not ok
            totals['checked_only'] += ok and not local_ok
            totals['local_only'] += local_ok and not ok
        if live:
            totals['attempted'] += status != 'NOT_SENT'
            totals['not_sent'] += status == 'NOT_SENT'
            totals['unavailable'] += status.startswith('HTTP_')
            totals['limited'] += status == 'HTTP_429'
            totals['phone_rejections'] += status == 'PLAN' and not accepted
        rows.append(dict(id=item['id'], expected=expected, local=local, status=status,
                         proposed=encoded, checked=accepted, request_ms=ms))
    return {'mode': 'campus' if live else 'reference-only', 'cases_sha256': DIGEST,
            'metrics': dict(totals), 'results': rows}


def run(live=False):
    items = cases()
    if live:
        with bench.campus_relay() as (port, token):
            answers = query(items, port, token)
    else:
        # Dry-run the phone guard with the reference itself. This is never a model result.
        answers = [('REFERENCE', r['expected'] if r['expected'] != 'CLARIFY' else '', None)
                   for r in items]
    reviews = build_and_review(items, [proposal for _, proposal, _ in answers])
    return compare(items, answers, reviews, live=live)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output', type=Path, help='New local JSON file, never overwritten')
    parser.add_argument('--campus', action='store_true',
                        help='Send up to 7 fixed synthetic prompts to the campus provider, once each')
    args = parser.parse_args()
    if args.output.exists() or not args.output.parent.is_dir():
        parser.error('Choose a new file in an existing directory')
    report = run(args.campus)
    with args.output.open('x', encoding='utf8') as f:
        json.dump(report, f, indent=2)
        f.write('\n')
    print(report['mode'], report['metrics'])
