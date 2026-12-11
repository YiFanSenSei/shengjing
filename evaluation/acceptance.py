"""Summarize paired local field rounds for the final acceptance session."""
import argparse
from collections import Counter
import json
import math
from pathlib import Path

from evaluation.field_handoff import score
from evaluation.field_review import SOUNDS, configuration


def aggregate(pairs, practice=False):
    seen = set()
    totals = Counter()
    by_sound = {kind:Counter() for kind in SOUNDS}
    excluded = Counter()
    config_key = None
    latencies = []
    for device, observer in pairs:
        round_times = []
        report = score(device, observer, source='synthetic' if practice else 'field', timed_hits=round_times)
        code = device['round']
        if code in seen:
            raise ValueError('场次重复，无法合并')
        seen.add(code)
        if 'configuration_at_start' not in device:
            excluded['旧版配置不详'] += 1
            continue
        configuration(device)
        if device['configuration_changed']:
            excluded['中途调整过配置'] += 1
            continue
        if not device.get('app_version'):
            excluded['缺少应用版本'] += 1
            continue
        key = (device['app_version'],json.dumps(device['configuration_at_start'],sort_keys=True))
        if config_key is not None and key != config_key:
            raise ValueError('版本或配置不同，请分别汇总')
        config_key = key
        latencies.extend(round_times)
        totals['rounds'] += 1
        totals['seconds'] += report['duration_s']
        for kind,counts in report['phone']['by_class'].items():
            by_sound[kind].update(events=counts['events'], hits=counts['detected'],
                                  wrist=report['verified_by_sound'][kind])
        if not observer['truth'] and not observer.get('visit_bouts'):
            totals['background_s'] += report['duration_s']
            totals['background_alerts'] += report['phone']['false_alerts']
        if 'wearer' in report:
            totals['observed'] += report['wearer']['observed']
            totals['correct'] += report['wearer']['correct']
            totals['unknown'] += report['wearer']['unknown']
    if latencies:
        latencies.sort()
        totals['timed'] = len(latencies)
        totals['p50'] = latencies[math.ceil(len(latencies)*.50)-1]
        totals['p95'] = latencies[math.ceil(len(latencies)*.95)-1]
    return totals, by_sound, excluded


def result_text(pairs, practice=False):
    totals, by_sound, excluded = aggregate(pairs, practice)
    lines = ['声境终验汇总（'+('合成演练' if practice else '现场观察')+'）',
             f"固定配置场次 {totals['rounds']}，累计 {totals['seconds']:.1f} 秒"]
    for kind,name in SOUNDS.items():
        data = by_sound[kind]
        lines.append(f"{name}：真实 {data['events']}，手机命中 {data['hits']}，腕上确认 {data['wrist']}，"
                     f"距每类30次的计划数量还差 {max(0,30-data['events'])} 次")
    seconds = totals['background_s']
    rate = f"{totals['background_alerts'] * 3600 / seconds:.2f} 次/小时" if seconds else '无样本'
    lines.append(f"完整无目标声音场次共 {seconds/60:.1f} 分钟，额外提醒 {totals['background_alerts']} 次，折合 {rate}。")
    lines.append(f"佩戴者任务：认对 {totals['correct']}，已观察 {totals['observed']}，未知 {totals['unknown']}。")
    lines.extend(f'排除 {count} 场：{why}' for why,count in excluded.items())
    lines.append(f"声音开始至腕上送达共 {totals['timed']} 个有效计时，P50 为 {totals['p50']:.2f} 秒，"
                 f"P95 为 {totals['p95']:.2f} 秒。" if totals['timed'] else '声音开始至腕上送达暂无有效计时。')
    lines.append('以上为观察次数。独立声源、人数和房间覆盖须另行核对。')
    return '\n'.join(lines)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--pair',type=Path,nargs=2,action='append',required=True,metavar=('PHONE','OBSERVER'))
    parser.add_argument('--practice',action='store_true')
    args=parser.parse_args()
    try:
        pairs=[[json.loads(p.read_text(encoding='utf-8-sig')) for p in pair] for pair in args.pair]
        print(result_text(pairs,args.practice))
    except (ValueError,KeyError,TypeError,OSError) as exc:
        parser.exit(2,f'无法汇总：{exc}\n')
