"""Join a phone file and independent observations; print only aggregate results."""
import argparse
import json
import math
from pathlib import Path
import re

from evaluation.field_report import KINDS, summarize
from evaluation.visit_metrics import visit_counts


def seconds(value):
    return type(value) in (int, float) and math.isfinite(value) and value >= 0


def wearer_summary(truth, bouts, responses):
    repeats = {(b['onset_s'], b['offset_s']) for b in bouts if b['role']=='repeat'}
    targets = {n:t['label'] for n,t in enumerate(truth, 1)
               if t['label']!='knock' or (t['onset_s'], t['offset_s']) not in repeats}
    if not isinstance(responses, list):
        raise ValueError('佩戴者观察须逐次填写')
    counts = dict(correct=0, wrong=0, unidentified=0, no_response=0, unknown=0)
    by_sound = {kind:counts.copy() for kind in sorted(set(targets.values()))}
    seen = set()
    for item in responses:
        number, answer = item['truth_n'], item['response']
        if type(number) is not int or number not in targets or number in seen:
            raise ValueError('佩戴者观察引用了无效或重复的真实事件')
        seen.add(number)
        target = targets[number]
        if answer in KINDS:
            outcome = 'correct' if answer == target else 'wrong'
        elif answer in ('unknown', 'no_response', 'unidentified'):
            outcome = answer
        else:
            raise ValueError('佩戴者回应无效')
        counts[outcome] += 1
        by_sound[target][outcome] += 1
    if seen != targets.keys():
        raise ValueError('佩戴者观察缺项，请显式标记未观察的事件')
    observed = len(targets) - counts['unknown']
    return dict(trials=len(targets), observed=observed, **counts, by_sound=by_sound,
                noticed=counts['correct'] + counts['wrong'] + counts['unidentified'],
                correct_per_observed=counts['correct']/observed if observed else None)


def score(device, observer, *, source='field', timed_hits=None):
    if device['schema'] != 'shengjing.phone.v1' or observer['schema'] != 'shengjing.observer.v1':
        raise ValueError('文件版本不匹配')
    if not re.fullmatch('[a-f0-9]{8}', device['round']) or device['round'] != observer['round']:
        raise ValueError('两个文件的场次编号不一致')
    duration = device['duration_s']
    if not seconds(duration) or duration == 0 or observer['complete'] is not True or observer.get('unfinished'):
        raise ValueError('需要完整的观察场次')
    if not seconds(observer['observed_s']) or observer['observed_s'] < duration:
        raise ValueError('观察结束早于手机场次，请将本轮留作定性记录')
    if type(device['simulated_excluded']) is not int or device['simulated_excluded'] < 0:
        raise ValueError('模拟计数无效')
    if not isinstance(device['phone'], list) or len(device['phone']) > 100:
        raise ValueError('手机事件列表无效')
    rows = {}
    last = 0
    for number, record in enumerate(device['phone'], 1):
        at = record['at_s']
        if type(record['n']) is not int or record['n'] != number or not seconds(at) or not last <= at <= duration:
            raise ValueError('手机事件序号或时间无效')
        rows[number] = {'label':record['label'], 'at_s':at, 'delivery':record['delivery'],
                        'simulated':False, 'wrist':'unknown'}
        last = at
    used = set()
    if not isinstance(observer['wrist'],list) or not isinstance(observer['truth'],list):
        raise ValueError('观察记录格式无效')
    for item in observer['wrist']:
        number = item['n']
        if type(number) is not int or number not in rows or number in used:
            raise ValueError('腕上观察引用了不存在或重复的手机序号')
        used.add(number)
        rows[number]['wrist'] = item['wrist']
        at = item.get('wrist_s')
        if at is not None and not seconds(at):
            raise ValueError('腕上时间无效')
        rows[number]['wrist_s'] = at
    for item in observer['truth']:
        if item['label'] not in KINDS or not all(seconds(item[k]) for k in ('onset_s','offset_s')):
            raise ValueError('真实声音记录无效')
    result = summarize({'source':source,'duration_s':duration,'phone':list(rows.values()),
                        'truth':observer['truth']}, timed_hits=timed_hits)
    if 'visit_bouts' in observer:
        bouts = observer['visit_bouts']
        if not isinstance(bouts, list) or not all(
                seconds(bout[key]) for bout in bouts for key in ('onset_s', 'offset_s')):
            raise ValueError('来访观察格式无效')
        knocks = [(item['onset_s'], item['offset_s']) for item in observer['truth'] if item['label']=='knock']
        annotated = [(bout['onset_s'], bout['offset_s']) for bout in bouts if bout['role']!='distractor']
        if sorted(knocks) != sorted(annotated):
            raise ValueError('来访标记必须覆盖本轮独立观察的每段敲门声')
        phone_knocks = [event for event in rows.values() if event['label']=='knock']
        wrist = visit_counts(bouts, [event['at_s'] for event in phone_knocks if event['wrist']=='seen'], duration)
        wrist['unverified_visits'] = wrist.pop('missed_visits')
        result['knock_visits'] = {
            'phone_decisions': visit_counts(bouts, [event['at_s'] for event in phone_knocks], duration),
            'wrist_verified_decisions': wrist,
        }
    if 'wearer_responses' in observer:
        result['wearer'] = wearer_summary(observer['truth'], observer.get('visit_bouts', []),
                                          observer['wearer_responses'])
    result['simulated_excluded'] = device['simulated_excluded']
    return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('device',type=Path)
    parser.add_argument('observer',type=Path)
    parser.add_argument('--practice',action='store_true',help='label a rehearsal with generated events as synthetic')
    args = parser.parse_args()
    try:
        docs = [json.loads(path.read_text(encoding='utf-8-sig')) for path in (args.device,args.observer)]
        print(json.dumps(score(*docs,source='synthetic' if args.practice else 'field'), ensure_ascii=False, indent=2, allow_nan=False))
    except (ValueError,KeyError,TypeError,OSError):
        parser.exit(2, '无法计分，请核对双文件格式、场次编号、完整观察标记与事件时间。\n')
