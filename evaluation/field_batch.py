"""Match selected phone/observer exports locally and report comparable rounds only."""
import argparse
from collections import Counter, defaultdict
from dataclasses import dataclass, field
from html import escape
import json
from pathlib import Path
import re

from evaluation.acceptance import aggregate
from evaluation.field_review import SOUNDS, STYLE, configuration, ratio, table

PHONE = 'shengjing.phone.v1'
NOTES = 'shengjing.observer.v1'
BAD_INPUT = (ValueError, TypeError, KeyError, OSError, IndexError, AttributeError,
             ArithmeticError, RecursionError)


@dataclass
class Batch:
    practice: bool
    selected: int = 0
    rejected_files: Counter = field(default_factory=Counter)
    rejected_rounds: Counter = field(default_factory=Counter)
    groups: dict = field(default_factory=dict)
    # Only shown in the operator's local dialog, never written to the report.
    issues: list = field(default_factory=list)

    @property
    def accepted(self):
        return sum(len(records) for records in self.groups.values())


def _unique_object(entries):
    result = {}
    for k, v in entries:
        if k in result:
            raise ValueError('重复字段')
        result[k] = v
    return result


def read_batch(paths, *, practice):
    result = Batch(practice)
    by_code = defaultdict(lambda: {PHONE: [], NOTES: []})
    for i, filename in enumerate(paths, 1):
        result.selected += 1
        try:
            data = json.loads(Path(filename).read_text(encoding='utf-8-sig'),
                              object_pairs_hook=_unique_object)
            code, kind = data['round'], data['schema']
            if kind not in (PHONE, NOTES) or not re.fullmatch('[0-9a-f]{8}', code):
                raise ValueError('文件版本或编号无效')
        except BAD_INPUT:
            result.rejected_files['非场次文件或无法读取'] += 1
            result.issues.append(f'文件 {i} · 无法读取，请核对所选文件')
            continue
        if kind == NOTES and data.get('complete') is False:
            result.rejected_files['未完成的观察草稿'] += 1
            result.issues.append(f'{code} · 已忽略未完成草稿')
            continue
        by_code[code][kind].append(data)

    for code, sides in sorted(by_code.items()):
        phones, observations = sides[PHONE], sides[NOTES]
        def exclude(reason):
            result.rejected_rounds[reason] += 1
            result.issues.append(f'{code} · {reason}')
        if len(phones) > 1 or len(observations) > 1:
            exclude('同编号有多份手机或观察文件')
            continue
        if not phones or not observations:
            exclude('缺手机文件' if not phones else '缺完整观察文件')
            continue
        device, notes = phones[0], observations[0]
        try:
            _, _, excluded = aggregate([(device, notes)], practice=practice)
            if excluded:
                exclude(next(iter(excluded)))
                continue
            version = device['app_version']
            if not isinstance(version, str) or not version.strip():
                raise ValueError('版本格式无效')
            key = (version, json.dumps(device['configuration_at_start'], sort_keys=True, allow_nan=False))
            result.groups.setdefault(key, []).append((device, notes))
        except BAD_INPUT:
            exclude('场次信息或时间配对无效')
    return result


def _group_html(index, pairs, practice):
    totals, sounds, dropped = aggregate(pairs, practice=practice)
    if dropped:
        raise ValueError('有不一致的场次，请重新选择')
    example = pairs[0][0]
    version = example['app_version']
    if not re.fullmatch(r'[0-9]{1,3}\.[0-9]{1,3}\.[0-9]{1,3}(?:-(?:rc|beta|alpha)[0-9]{1,3})?'
                        r'(?:-(?:assisted|connected|debug|review|release|offline))?', version):
        version = '自定义版本（已隐藏标识）'
    rows = []
    for kind, name in SOUNDS.items():
        data = sounds[kind]
        n = data['events']
        pct = f"{data['hits']/n:.1%}" if n else '—'
        rows.append([name, ratio(data['hits'], n), pct, ratio(data['wrist'], n),
                     max(0, 30 - n)])
    timed = totals['timed']
    delay = (f"P50 为 {totals['p50']:.2f} 秒，P95 为 {totals['p95']:.2f} 秒"
             if timed else '还没有可配对的腕上时刻')
    exposure = totals['covered_s']
    rate = (f"每小时 {3600 * totals['covered_alerts']/exposure:.2f} 次" if exposure else '无有效时长')
    return f"""<section><p class="tag">第 {index} 组 · {totals['rounds']} 场 · 累计 {totals['seconds']/60:.1f} 分钟</p>
<h2>应用 {escape(version)}</h2>
{configuration(example)}
<h3>声音与提醒</h3>
{table(['声音', '手机匹配 / 事件', '匹配率', '腕上确认 / 事件', '距 30 次还差'], rows)}
<p>各类目标为至少 30 次且匹配率达到 80%。没有事件时不填零分。待确认铃声共 {totals['uncertain_rings']} 次，不算门铃或闹钟命中。已排除模拟提醒 {totals['simulated_excluded']} 次。</p>
<p>手机已请求 {totals['requested']} 次，受阻 {totals['blocked']} 次，发送失败 {totals['failed']} 次。已请求中，腕上看到 {totals['wrist_seen']} 次，确定未看到 {totals['wrist_missed']} 次，未知 {totals['wrist_unknown']} 次。</p>
<p>佩戴者独立回应中，正确辨认 {ratio(totals['correct'], totals['observed'])}，未知 {totals['unknown']} 次。未启用该观察项的场次不计入。</p>
<h3>从声音开始到腕上出现</h3>
<p>{timed} 次有效计时，{delay}。目标为至少 20 次且 P95 不超过 3 秒，还差 {max(0,20-timed)} 次计时。</p>
<h3>纯背景干扰</h3>
<p>无目标声的整场观察共 {totals['background_s']/60:.2f} 分钟。三类提醒均开启、窗口连续且有推理记录的有效时长为 {exposure/60:.2f} 分钟，额外判定 {totals['covered_alerts']} 次，{rate}。另有 {totals['unverified_background_rounds']} 个背景场次缺少连续证据。</p>
<p>目标为有效时长达到 120 分钟，每小时不超过 1 次。距离时长目标还差 {max(0,7200-exposure)/60:.2f} 分钟。额外判定包含被系统拦下的事件，腕上是否出现另计。</p></section>"""


def render_batch(batch):
    label = '合成演练 · 不计入现场数据' if batch.practice else '现场观察 · 按使用者所选类型汇总'
    diagnostics = [
        ['文件', reason, n] for reason, n in sorted(batch.rejected_files.items())
    ] + [['场次', reason, n] for reason, n in sorted(batch.rejected_rounds.items())]
    issues = (table(['单位', '未纳入原因', '数量'], diagnostics) if diagnostics else
              '<p>未发现缺对、重复或被排除的场次。</p>')
    groups = ''.join(_group_html(i, pairs, batch.practice)
                     for i, (_, pairs) in enumerate(sorted(batch.groups.items()), 1))
    if not groups:
        groups = '<section><h2>暂无可比较场次</h2><p>请核对完整手机文件与观察文件，再从原始记录重新汇总。</p></section>'
    return f"""<!doctype html><html lang="zh-CN"><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'">
<title>声境 · 多场验收汇总</title><style>{STYLE}
h3{{margin-bottom:.25rem}}body{{overflow-wrap:anywhere}}.tag{{letter-spacing:.05em}}</style>
<header><p class="tag">{label}</p><h1>声境 · 多场验收汇总</h1>
<p>选择 {batch.selected} 份文件，纳入 {batch.accepted} 场，按版本和完整起始设置分为 {len(batch.groups)} 组。</p>
<p>报告不列文件名、场次号或单次事件。设备、真实住宅数量、参与者类别、是否同一声源和是否锁屏，仍要单独核实。</p></header>
<section><h2>先核对分母</h2>{issues}
<p class="note">草稿单独排除。只有同一编号恰好一份手机文件和一份完整观察才可配对。若文件有缺失或重复，选齐并去重后再报告结果。</p></section>
{groups}
<section><h2>怎样看这份报告</h2><p>每个真实事件只配对一次。手机需在同类声音开始至结束后 2 秒内产生对应判定。腕上还需观察者确认看到该条。收到、振动与认对是不同结果。</p>
<p>延迟从各次声音开始算到腕上出现，把同组有效计时合并后排序。没有可靠时刻的记录不推算延迟。每组分别计算，不跨版本或设置平均。</p>
<p>这里的数量和比例是团队拟定的内部目标。请区分试音、回放与真实家庭，在同类记录内比较。样本不足时只描述本次观察。</p></section></html>"""


def write_batch(batch, output):
    if Path(output).suffix.lower() != '.html':
        raise ValueError('汇总报告请保存为 HTML 文件')
    html = render_batch(batch)
    with Path(output).open('x', encoding='utf-8', newline='\n') as stream:
        stream.write(html)


def choose_files():
    import tkinter as tk
    from tkinter import filedialog, messagebox

    root = tk.Tk()
    root.withdraw()
    try:
        field_data = messagebox.askyesnocancel(
            '声境 · 汇总多场观察', '所选记录全部是真实现场观察吗？\n'
            '选“是”仅汇总现场实测。选“否”生成演练报告。\n'
            '请勿把播放录音、模拟和实测混在一起。', default=messagebox.NO, parent=root)
        if field_data is None:
            return
        files = filedialog.askopenfilenames(title='同时选择多场手机和观察文件，可按住 Ctrl 多选',
                                            filetypes=[('场次记录', '*.json')], parent=root)
        if not files:
            return
        batch = read_batch(files, practice=not field_data)
        detail = '\n'.join(batch.issues[:10])
        if len(batch.issues) > 10:
            detail += f'\n另有 {len(batch.issues)-10} 项，请按原因分组核对。'
        message = (f'纳入 {batch.accepted} 场，共 {len(batch.groups)} 个设置组。\n'
                   f'{detail}\n是否保存不含场次编号的汇总？')
        if not messagebox.askyesno('声境 · 核对场次', message, parent=root):
            return
        dest = filedialog.asksaveasfilename(title='请在项目仓库外另存新文件', defaultextension='.html',
                                            initialfile='声境-多场验收汇总.html',
                                            filetypes=[('离线报告', '*.html')], parent=root)
        if not dest:
            return
        try:
            write_batch(batch, dest)
        except FileExistsError:
            messagebox.showerror('声境', '已有同名文件，请另选文件名。没有覆盖旧报告。', parent=root)
        except BAD_INPUT:
            messagebox.showerror('声境', '未能写入报告，请核对所选文件和保存位置。', parent=root)
        else:
            messagebox.showinfo('声境', '已保存。请在本机打开报告核对样本量和排除项。', parent=root)
    finally:
        root.destroy()


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('files', type=Path, nargs='*')
    parser.add_argument('--output', type=Path)
    kind = parser.add_mutually_exclusive_group()
    kind.add_argument('--practice', action='store_true')
    kind.add_argument('--field', action='store_true')
    args = parser.parse_args()
    if not any((args.files, args.output, args.practice, args.field)):
        choose_files()
    elif args.files and args.output and (args.practice or args.field):
        try:
            batch = read_batch(args.files, practice=args.practice)
            write_batch(batch, args.output)
            print(f'纳入 {batch.accepted} 场，{len(batch.groups)} 组，需复核 {len(batch.issues)} 项。')
        except BAD_INPUT:
            parser.exit(2, '无法另存报告，请检查数据并使用新文件名。\n')
    else:
        parser.error('请选择现场或演练模式，传入手机和观察文件并指定 --output。')
