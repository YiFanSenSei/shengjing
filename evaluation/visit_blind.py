"""Reproduce the frozen, independently written Chinese visitor-plan evaluation."""
import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path
import re
import subprocess
import tempfile
import unicodedata

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent
SRC = ROOT/'agent/engine/src'
CORE = SRC/'main/java/org/shengjing/core'
DEV = SRC/'test/java/org/shengjing/core/VisitIntentTest.java'
EXTRA_DEV = HERE/'visit_intent_dev.txt'
TRAIN = HERE/'visit_intent_train.txt'
BLIND = HERE/'visit_phrases_blind.json'
FROZEN = 'bf766484c1f8eefbe5eacdef42aacd0fbd10d25eb25a128e17759a07e1c14dce'
HOLDOUT = HERE/'visit_holdout.json'
HELD_SHA = 'fe41ed294c15ad9f0e1735107a111341c6b416fb3ddb0237bfebdccc59f3cd4c'
FRESH = HERE/'visit_fresh.json'
FRESH_SHA = '7b60288cb96b68d85dc2d20030f00aedddfe0a0e05ab4cff76d72c1ae640b945'
FRESH_REJECT = {
    **dict.fromkeys(range(49, 55), 'negation_or_cancel'),
    **dict.fromkeys(range(55, 61), 'time_plan_or_conflict'),
    **dict.fromkeys(range(61, 67), 'other_action_or_identity'),
    **dict.fromkeys(range(67, 73), 'unrelated_or_query'),
}
GOALS = ('DELIVERY', 'FAMILY', 'GUEST', 'VISIT')
MODES = ('AUTO', 'ONCE', 'RECHECK')
SLOTS = ('goal', 'mode', 'minutes')
# Fixed one-based case numbers, before any overlap exclusions. No model output
# determines these categories. Each object in the frozen JSON occupies one line.
REJECT = {
    **dict.fromkeys(range(73, 81), 'negation_or_cancel'),
    **dict.fromkeys(range(81, 89), 'unrelated_or_query'),
    **dict.fromkeys(range(89, 94), 'multiple_durations'),
    **dict.fromkeys(range(94, 99), 'unsupported_duration'),
    **dict.fromkeys(range(99, 101), 'scheduling'),
    **dict.fromkeys(range(101, 103), 'conflicting_or_unsupported_repeat'),
    **dict.fromkeys(range(103, 108), 'identity_or_privacy'),
    **dict.fromkeys(range(108, 113), 'other_action'),
}
HELD_REJECT = {
    **dict.fromkeys(range(61, 67), 'negation_or_cancel'),
    **dict.fromkeys(range(67, 70), 'multiple_goals'),
    70: 'multiple_durations',
    **dict.fromkeys((71, 72, 85), 'conflicting_or_unsupported_repeat'),
    **dict.fromkeys(range(73, 78), 'unrelated_or_query'),
    **dict.fromkeys((78, 79, 81, 83, 84), 'identity_or_privacy'),
    **dict.fromkeys((80, 82), 'other_action'),
    **dict.fromkeys((86, 87), 'scheduling'),
    **dict.fromkeys(range(88, 91), 'unsupported_duration'),
}


def digest(path):
    # A checkout with CRLF must produce the same report as a checkout with LF.
    return hashlib.sha256(path.read_bytes().replace(b'\r\n', b'\n')).hexdigest()


def normalized(text):
    return ''.join(c for c in unicodedata.normalize('NFKC', text).casefold()
                   if not c.isspace() and not unicodedata.category(c).startswith('P'))


def training_inputs(contents):
    inputs = set()
    for line, value in enumerate(contents.splitlines(), 1):
        value = value.strip()
        if not value or value.startswith('#'):
            continue
        label, _, body = value.partition(' ')
        if label not in ('0', '1') or not body:
            raise ValueError(f'Unexpected training format at line {line}')
        inputs.update(normalized(part) for part in body.split('|') if part.strip())
    if not inputs:
        raise ValueError('No training examples found')
    return inputs


def development_inputs(contents):
    # Conservatively compare every Chinese string literal in the development tests.
    literals = re.findall(r'"(?:[^"\\\n]|\\.)*"', contents)
    inputs = set()
    for literal in literals:
        text = json.loads(literal)
        if any('\u3400' <= c <= '\u9fff' for c in text):
            inputs.add(normalized(text))
    if not inputs:
        raise ValueError('No development examples found')
    return inputs


def cases(holdout=False, fresh=False):
    file, expected, rejects, count = ((HOLDOUT, HELD_SHA, HELD_REJECT, 90)
                                      if holdout else (BLIND, FROZEN, REJECT, 112))
    if fresh:
        file, expected, rejects, count = FRESH, FRESH_SHA, FRESH_REJECT, 72
    if digest(file) != expected:
        raise ValueError('The frozen phrases or line numbers changed')
    rows = json.loads(file.read_text(encoding='utf-8'))
    if len(rows) != count:
        raise ValueError('Unexpected number of blind cases')
    for i, row in enumerate(rows, 1):
        if (not row['text'].strip() or len(row['text'].splitlines()) != 1 or
                (row['goal'] is None) != (i in rejects) or
                row['goal'] not in (*GOALS, None) or row['mode'] not in MODES or
                (row['goal'] is not None and not 1 <= row['minutes'] <= 120)):
            raise ValueError(f'Invalid case {i}')
    return rows


def auxiliary_inputs(contents):
    inputs = {normalized(text) for line in contents.splitlines()
              if line.strip() and not line.lstrip().startswith('#')
              for text in line.split('|') if text.strip()}
    if not inputs:
        raise ValueError('No auxiliary development examples found')
    return inputs


def overlaps(rows, train, dev, auxiliary, previous=frozenset()):
    seen, excluded = set(), {}
    for case, row in enumerate(rows, 1):
        key = normalized(row['text'])
        sources = [name for name, corpus in (('training', train), ('development', dev),
                                              ('auxiliary_development', auxiliary),
                                              ('previous_round', previous),
                                              ('same_set', seen)) if key in corpus]
        if sources:
            excluded[case] = sources
        seen.add(key)
    return excluded


def run(rows, sources):
    phrases = ''.join(row['text'] + '\n' for row in rows).encode('utf-8')
    with tempfile.TemporaryDirectory() as directory:
        subprocess.run(['javac', '-encoding', 'UTF-8', '-d', directory, *sources], check=True)
        output = subprocess.check_output(['java', '-cp', directory, 'VisitBlind'], input=phrases)
    predicted = []
    for result in output.decode('ascii').splitlines():
        if result == 'REJECT':
            predicted.append(None)
            continue
        goal, mode, minutes = result.split('\t')
        if goal not in GOALS or mode not in MODES:
            raise ValueError('Unrecognized parser output')
        predicted.append(dict(goal=goal, mode=mode, minutes=int(minutes)))
    return predicted


def score(rows, predicted, excluded, rejects=REJECT):
    positives = Counter()
    negatives = Counter()
    groups = {name: Counter() for name in GOALS}
    modes = {name: Counter() for name in MODES}
    reasons = {name: Counter() for name in sorted(set(rejects.values()))}
    failures = []
    for case, (row, result) in enumerate(zip(rows, predicted, strict=True), 1):
        if case in excluded:
            continue
        if row['goal'] is None:
            category = rejects[case]
            for bucket in (negatives, reasons[category]):
                bucket['cases'] += 1
                bucket['correct_rejections'] += result is None
                bucket['false_accepts'] += result is not None
            if result is not None:
                failures.append(dict(line=case+1, error='false_accept', category=category,
                                     predicted=result))
            continue
        # Every positive stays in each slot denominator, even when rejected.
        wrong = [slot for slot in SLOTS if result is None or result[slot] != row[slot]]
        for bucket in (positives, groups[row['goal']], modes[row['mode']]):
            bucket['cases'] += 1
            bucket['accepted'] += result is not None
            bucket['false_rejects'] += result is None
            bucket['complete_plan'] += not wrong
            for slot in SLOTS:
                bucket[slot+'_correct'] += slot not in wrong
        if wrong:
            failures.append(dict(line=case+1, error='false_reject' if result is None else 'wrong_plan',
                                 wrong_slots=wrong, expected={k: row[k] for k in SLOTS}, predicted=result))
    return dict(cases=positives['cases']+negatives['cases'],
                acceptance_correct=positives['accepted']+negatives['correct_rejections'],
                complete_correct=positives['complete_plan']+negatives['correct_rejections'],
                positives=positives, positives_by_goal=groups, positives_by_mode=modes, negatives=negatives,
                negatives_by_category=reasons, failures=failures)


def evaluate(holdout=False, fresh=False):
    rows = cases(holdout, fresh)
    rejects = HELD_REJECT if holdout else REJECT
    previous = {normalized(row['text']) for row in cases()} if holdout else set()
    if fresh:
        rejects = FRESH_REJECT
        previous = {normalized(row['text']) for row in cases()+cases(True)}
    train = training_inputs(TRAIN.read_text(encoding='utf-8'))
    dev = development_inputs(DEV.read_text(encoding='utf-8'))
    auxiliary = auxiliary_inputs(EXTRA_DEV.read_text(encoding='utf-8'))
    excluded = overlaps(rows, train, dev, auxiliary, previous)
    sources = [*sorted(CORE.glob('VisitIntent*.java')), HERE/'VisitBlind.java']
    files = [BLIND, TRAIN, DEV, EXTRA_DEV, *sources]
    if holdout or fresh:
        files.append(HOLDOUT)
    if fresh:
        files.append(FRESH)
    hashes = {f.relative_to(ROOT).as_posix(): digest(f) for f in files}
    predicted = run(rows, sources)
    return dict(split='fresh' if fresh else 'holdout' if holdout else 'regression',
                sha256_lf=hashes, line_numbers='One-based JSON file lines including the opening bracket',
                normalized_unique=dict(training=len(train), development=len(dev),
                                       auxiliary_development=len(auxiliary), previous_round=len(previous),
                                       union=len(train | dev | auxiliary | previous)),
                exclusions=[dict(line=i+1, matches=names) for i, names in excluded.items()],
                all=score(rows, predicted, {}, rejects),
                independent=score(rows, predicted, excluded, rejects))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output', type=Path, help='Destination JSON report')
    group = parser.add_mutually_exclusive_group()
    group.add_argument('--fresh', action='store_true', help='Use 72 cases excluding both earlier rounds')
    group.add_argument('--holdout', action='store_true',
                        help='Use 90 new cases and exclude overlap with the first round as well')
    args = parser.parse_args()
    reserved = [BLIND, HOLDOUT, FRESH, HERE/'visit-blind-results.json']
    if args.output.suffix != '.json' or args.output.resolve() in [p.resolve() for p in reserved]:
        parser.error('Choose a separate .json report')
    report = evaluate(args.holdout, args.fresh)
    args.output.write_text(json.dumps(report, indent=2, sort_keys=True)+'\n',
                           encoding='utf-8', newline='\n')
    for name in ('all', 'independent'):
        data = report[name]
        print(name, data['complete_correct'], '/', data['cases'],
              dict(data['positives']), dict(data['negatives']))


if __name__ == '__main__':
    main()
