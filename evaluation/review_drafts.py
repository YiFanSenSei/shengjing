"""Replay recorded, synthetic task proposals through production phone code, offline."""
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent


def load():
    raw = (HERE / 'planner32-cases.json').read_bytes().replace(b'\r\n', b'\n')
    cases = json.loads(raw)
    evidence = json.loads((HERE / 'planner32-result.json').read_text(encoding='utf8'))
    if (hashlib.sha256(raw).hexdigest() != evidence['cases_sha256']
            or evidence['mode'] not in ('campus', 'recorded-optional-model')):
        raise ValueError('Unexpected source for recorded results')
    for case, record in zip(cases, evidence['results'], strict=True):
        if any(case[k] != record[k] for k in ('id','expected')):
            raise ValueError('Misaligned reference answers')
    return cases, evidence


def main():
    cases, evidence = load()
    lines = []
    for case, result in zip(cases, evidence['results'], strict=True):
        lines.append('\t'.join((','.join(case['active']), case['scene'], case['text'], result['proposed'])))
    env = {k:v for k,v in os.environ.items() if not k.upper().endswith(('_API_KEY','_TOKEN'))
           and k.upper() != 'CREDENTIALS_DIRECTORY'}
    with tempfile.TemporaryDirectory() as directory:
        base = HERE.parent / 'agent/engine/src/main/java/org/shengjing/core'
        subprocess.run(['javac','-encoding','UTF-8','-d',directory,
                        *map(str, base.glob('*.java')),str(HERE/'PlannerBench.java')], check=True, env=env)
        command = ['java','-Dfile.encoding=UTF-8','-cp',directory,'org.shengjing.core.PlannerBench','--details']
        result = subprocess.run(command, input='\n'.join(lines), text=True, capture_output=True,
                                encoding='utf8', check=True, env=env)
    plans = local_exact = recorded_local = checked_exact = wrong = limited = 0
    for prior, line in zip(evidence['results'], result.stdout.splitlines(), strict=True):
        _, _, _, checked, local = line.split('\t')
        expected = prior['expected']
        # Keep the historical benchmark immutable. A previously empty offline
        # draft may become an exact match, never a different or ambiguous plan.
        exact = expected != 'CLARIFY' and sorted(local.split(',')) == sorted(expected.split(','))
        if prior['checked'] != checked or (prior['local'] != local and (prior['local'] or not exact)):
            raise ValueError('Unexpected phone rule change for '+prior['id'])
        if expected == 'CLARIFY':
            wrong += bool(checked)
        else:
            plans += 1
            recorded_local += sorted(prior['local'].split(',')) == sorted(expected.split(','))
            local_exact += exact
            matches = sorted(checked.split(',')) == sorted(expected.split(','))
            checked_exact += matches
            wrong += bool(checked) and not matches
        limited += prior['status'] == 'HTTP_429'
        print(prior['id'], prior['status'], local or '-', '=>', checked or '-')
    values = dict(plan_cases=plans, local_exact=recorded_local, checked_exact=checked_exact,
                  limited=limited, checked_wrong_draft=wrong)
    if not values.items() <= evidence['metrics'].items():
        raise ValueError('Inconsistent totals')
    print('Recorded proposals only. No network access and no tasks started.')
    print('Recorded:', values)
    print('Current offline exact:', local_exact, '/', plans)


if __name__ == '__main__':
    main()
