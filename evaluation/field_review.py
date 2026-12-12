"""Create a self-contained Chinese field report from the two local exports."""
import argparse
from html import escape
import json
from pathlib import Path
import tempfile
import webbrowser

from evaluation.field_handoff import score
from evaluation.window_review import doorbell_comparison, window_evidence


SOUNDS = {'knock': '敲门', 'doorbell': '门铃', 'alarm': '闹钟'}
SCENES = {'home': '居家', 'study': '学习'}
STYLE = """
*{box-sizing:border-box}html{background:#eff4f2;color:#183931;font:17px/1.6 "Source Sans 3","Microsoft YaHei",sans-serif}
body{max-width:960px;margin:auto;padding:2rem 1rem 4rem}header,section{margin-bottom:1rem;background:white;
padding:1.35rem 1.6rem;border:1px solid #cbdad3;border-radius:12px}header{border-top:6px solid #216652}
h1,h2,p{margin:0 0 .6rem}h1{font-size:2rem}h2{font-size:1.25rem}p:last-child{margin-bottom:0}
.tag{font-weight:bold;color:#22624f}.metrics{display:grid;grid-template-columns:repeat(auto-fit,minmax(160px,1fr));gap:1rem}
.metrics div{border-left:3px solid #3c806f;padding-left:.8rem}.metrics strong,.metrics small{display:block}
.metrics strong{font-size:1.6rem}.note,small{color:#435e56}table{border-collapse:collapse;width:100%;margin:.5rem 0}
th,td{text-align:left;padding:.45rem;border-bottom:1px solid #d2dfd9}thead{background:#ecf3ef}
.table-wrap{overflow-x:auto}article{display:inline}section{break-inside:avoid}
@media(max-width:520px){body{padding:.6rem}header,section{padding:1rem}table{font-size:.92rem}}
@media print{html{background:white}body{padding:0}header,section{border-radius:0}.metrics{display:flex;gap:1rem}}
"""


def table(headers, rows):
    head = ''.join(f'<th scope="col">{escape(str(value))}</th>' for value in headers)
    lines = []
    for row in rows:
        cells = ''.join(f'<td>{escape(str(value))}</td>' for value in row)
        lines.append(f'<tr>{cells}</tr>')
    return f'<div class="table-wrap"><table><thead><tr>{head}</tr></thead><tbody>{"".join(lines)}</tbody></table></div>'


def ratio(count, total):
    return f'{count} / {total}' if total else '无样本'


def configuration(device):
    settings = device.get('configuration_at_start')
    legacy_scene = device.get('scene_at_start')
    if settings is None and 'configuration_changed' not in device:
        scene = legacy_scene if legacy_scene in SCENES.values() else '未记录'
        mode = {True: '增强', False: '标准'}.get(device.get('enhanced_at_start'), '未记录')
        return f'<p>开场场景为{scene}，识别档位为{mode}。旧版文件未记录各类提醒间隔及中途设置变化。</p>'
    if not isinstance(settings, dict) or type(device.get('configuration_changed')) is not bool:
        raise ValueError('手机配置记录不完整')
    scene = SCENES[settings['scene']]
    if not all(type(settings[key]) is bool for key in ('enhanced', 'paused')):
        raise ValueError('开场设置格式无效')
    rows = []
    for key, name in SOUNDS.items():
        enabled, interval = settings['enabled'][key], settings['cooldown_s'][key]
        if type(enabled) is not bool or type(interval) is not int or interval <= 0:
            raise ValueError('声音开关或间隔无效')
        rows.append((name, '开启' if enabled else '关闭', f'{interval} 秒'))
    mode = '增强' if settings['enhanced'] else '标准'
    if 'temporal' in settings:
        if type(settings['temporal']) is not bool:
            raise ValueError('多窗口识别设置格式无效')
        mode += '，多窗口识别' + ('开启' if settings['temporal'] else '关闭')
    for key, label in [('waiting', '等候来访'), ('companion', '辅助连接会话'),
                       ('personal', '本机声音示例'), ('features', '特征提取')]:
        if key in settings:
            if type(settings[key]) is not bool:
                raise ValueError('扩展配置格式无效')
            mode += '，' + label + ('已启用' if settings[key] else '未启用')
    pause = '已暂停' if settings['paused'] else '正常开启'
    changed = ('中途改动过提醒设置，本轮包含多种配置。' if device['configuration_changed']
               else '本轮未记录到应用内提醒设置变更。')
    return f'<p>{scene}场景，识别模式为{mode}，开场真实提醒{pause}。{changed}</p>' + table(['开场声音', '关注状态', '最短提醒间隔'], rows)


def render(device, observer, *, practice=False):
    result = score(device, observer, source='synthetic' if practice else 'field')
    phone = result['phone']
    title = '现场验收报告'
    tag = '合成演练 · 示例结果' if practice else '现场观察 · 单场结果'
    sections = []

    def section(heading, body):
        sections.append(f'<section><h2>{heading}</h2>{body}</section>')

    metrics = [
        ('手机检出', ratio(phone['detected'], phone['events']), '分母为独立记录的真实声音'),
        ('腕上确认到达', ratio(result['verified_end_to_end_hits'], phone['events']), '按真实声音各计一次'),
        ('额外手机提醒', str(phone['false_alerts']), f"其中重复 {phone['duplicate_alerts']} 次"),
    ]
    cards = ''.join(f'<div>{label}<strong>{value}</strong><small>{detail}</small></div>' for label,value,detail in metrics)
    section('本轮结果', f'<div class="metrics">{cards}</div>')
    section('手机开场配置', configuration(device))
    if 'silent_updates' in device:
        updates, repeats = device['silent_updates'], device.get('follow_ups')
        if any(type(n) is not int or n < 0 for n in (updates, repeats)):
            raise ValueError('事件更新计数无效')
        section('事件跟进', f'静默修正 {updates} 次，另有补提醒 {repeats} 次。静默修正不追溯改写首次提醒，补提醒按实际请求单独计数。')
    if 'companion_received' in device or 'companion_reinforced' in device:
        received, reinforced = device.get('companion_received'), device.get('companion_reinforced')
        if type(received) is not int or type(reinforced) is not int or not 0 <= reinforced <= received:
            raise ValueError('辅助窗口计数无效')
        section('本机接收辅助', f'收到有效分数 {received} 个窗口，其中提高声音分数 {reinforced} 个窗口。'
                '发送端不计接收次数。提高分数并不保证触发提醒或判断正确。')
    if result.get('uncertain_rings'):
        section('铃声待确认',f"有 {result['uncertain_rings']} 条待确认提醒，单独统计，不计入门铃或闹钟识别命中。")
    if 'windows' in device:
        evidence = window_evidence(device, observer['truth'])
        rows = []
        for item in evidence:
            reasons = '、'.join(f'{label} {n}' for label,n in item['reasons'].items())
            peak = '未知' if item['peak'] is None else f"{item['peak']:.3f}"
            rows.append((f"{item['start']:.1f} 秒", SOUNDS[item['label']], item['windows'], peak, reasons or '无窗口'))
        body = '<p>按每次真实声音的起点至结束后两秒查看同类判定。相邻区间可能重叠，分数为判定前的综合证据，不能当作正确率。</p>'
        if device['windows']['truncated']:
            body += '<p>本轮达到诊断容量，只显示开头保留的窗口。</p>'
        if rows:
            body += table(['声音起点','真实声音','窗口数','峰值','窗口判定次数'],rows)
        section('逐声核对模型与策略', body)
        if 'doorbell_probe' in device['windows']:
            checks=doorbell_comparison(device,observer['truth'])
            body='<p>按同一段声音对照单窗口门铃分数与候选模型。候选模型只用于验收对照。多窗口提醒可在上方逐声核对，相邻窗口可能来自同一次响铃。</p>'
            if device['windows']['truncated']:
                body+='<p>仅统计达到容量前保留的窗口。</p>'
            body+=table(['观察区间','门铃单窗口过线','仅候选过线','均未过线','缺少对照'],
                        [(label,c[2],c[3],c[1],c[0]) for label,c in checks])
            section('门铃候选对照',body)
    rows = []
    for key,name in SOUNDS.items():
        counts = phone['by_class'].get(key, {})
        n, hit = counts.get('events', 0), counts.get('detected', 0)
        rows.append((name, n, hit, n-hit, result['verified_by_sound'][key]))
    section('声音与提醒', table(['声音', '真实次数', '手机检出', '手机漏掉', '腕上确认'], rows)
            + f"<p>全程额外手机提醒折合 {phone['false_alerts_per_hour']:.1f} 次/小时，按本轮观察时长换算。</p>")

    wrist = table(['已请求通知', '系统阻止', '发送失败', '腕上看到', '观察后未看到', '腕上未知'],
                  [[result[k] for k in ('requested','blocked','failed','wrist_seen','wrist_missed','wrist_unknown')]])
    timed = result['timed_end_to_end_hits']
    if timed:
        timing = (f"有 {timed} 次可计算从声音开始到腕上看到的时延。"
                  f"中位数 {result['end_to_end_latency_p50_s']:.2f} 秒，P95 为 {result['end_to_end_latency_p95_s']:.2f} 秒。")
    else:
        timing = '可计算端到端时延的样本为 0 次。'
    section('通知送达与时延', wrist + f'<p>{timing}</p>')

    if 'knock_visits' in result:
        visits = result['knock_visits']
        rows = []
        for label,key,missing in [('手机决定','phone_decisions','missed_visits'),('腕上确认','wrist_verified_decisions','unverified_visits')]:
            stats = visits[key]
            rows.append((label, stats['visits'], stats['first_bout_hits'], stats['recovered_on_repeat'],
                         stats[missing], stats['duplicate_alerts'], stats['distractor_alerts'], stats['background_alerts']))
        section('按来访者计数', table(['依据','来访','首次命中','再敲补回','未获命中证据','重复','干扰声提醒','背景提醒'], rows)
                + '<p>同一人再次敲门仍算一次来访。腕上观察缺失时，该次来访可能已送达。</p>')
    if 'wearer' in result:
        wearer = result['wearer']
        rows = []
        for key,name in SOUNDS.items():
            if key in wearer['by_sound']:
                item = wearer['by_sound'][key]
                rows.append([name, *(item[k] for k in ('correct','wrong','unidentified','no_response','unknown'))])
        body = (f"<p>共 {wearer['trials']} 项任务，完整观察 {wearer['observed']} 项，明确察觉 {wearer['noticed']} 项。"
                f"辨认正确数 / 已观察任务数为 {ratio(wearer['correct'], wearer['observed'])}。</p>")
        if rows:
            body += table(['真实声音','认对','认错','察觉但未辨认','完整观察无回应','未观察'], rows)
    else:
        body = '<p>本轮未采集独立的佩戴者回应。</p>'
    section('佩戴者察觉与辨认', body)
    return (f'<!doctype html><html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">'
            f'<title>声境 · {title}</title><style>{STYLE}</style><main><header><p class="tag">{tag}</p><h1>声境 · {title}</h1>'
            f'<p>场次 {escape(device["round"])}　·　手机计时 {result["duration_s"]:.1f} 秒　·　已排除 {result["simulated_excluded"]} 条模拟提醒</p>'
            f'</header>{"".join(sections)}</main></html>')


def write_report(device_path, observer_path, output, *, practice=False):
    if output.suffix.lower() != '.html' or output.resolve() in (device_path.resolve(), observer_path.resolve()):
        raise ValueError('请选择单独的 HTML 文件保存报告')
    device, observer = [json.loads(path.read_text(encoding='utf-8-sig')) for path in (device_path, observer_path)]
    page = render(device, observer, practice=practice)
    with tempfile.NamedTemporaryFile(dir=output.parent, delete=False) as stream:
        temp = Path(stream.name)
    try:
        temp.write_text(page, encoding='utf-8')
        temp.replace(output)
    finally:
        temp.unlink(missing_ok=True)


def choose_files():
    from tkinter import Tk, filedialog, messagebox
    root = Tk()
    root.withdraw()
    try:
        practice = messagebox.askyesnocancel('声境 · 验收报告', '这次使用的是合成演练数据吗？\n选择“否”将生成现场观察报告。')
        if practice is None:
            return
        inputs = []
        for title in ('选择手机导出的本轮事件文件', '选择独立观察页保存的完整观察文件'):
            filename = filedialog.askopenfilename(title=title, filetypes=[('JSON', '*.json')])
            if not filename:
                return
            inputs.append(Path(filename))
        dest = filedialog.asksaveasfilename(title='保存本轮报告', defaultextension='.html',
                                            initialfile='声境验收报告.html', filetypes=[('HTML', '*.html')])
        if dest:
            try:
                write_report(*inputs, Path(dest), practice=practice)
            except (ValueError, KeyError, OSError, TypeError) as error:
                messagebox.showerror('未生成报告', f'请核对文件及场次。\n{error}')
                return
            webbrowser.open(Path(dest).resolve().as_uri())
    finally:
        root.destroy()


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('device', type=Path, nargs='?')
    parser.add_argument('observer', type=Path, nargs='?')
    parser.add_argument('--output', type=Path)
    parser.add_argument('--practice', action='store_true')
    args = parser.parse_args()
    if not any((args.device, args.observer, args.output, args.practice)):
        choose_files()
    elif all((args.device, args.observer, args.output)):
        try:
            write_report(args.device, args.observer, args.output, practice=args.practice)
        except (ValueError, KeyError, OSError, TypeError) as error:
            parser.exit(2, f'未生成报告，请核对双文件和保存位置。{error}\n')
    else:
        parser.error('请提供手机文件、观察文件及 --output 报告.html，或不加参数打开选择窗口')
