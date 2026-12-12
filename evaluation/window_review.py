"""Decode the bounded target-only window trace from an explicit phone field session."""
import base64
from bisect import bisect_left, bisect_right
from collections import Counter
import struct

ROW = struct.Struct('>ihBhBhB')
LABELS = ('knock', 'doorbell', 'alarm')
REASONS = ('无有效判定', '低于阈值', '同串合并', '间隔抑制', '类别已关', '提醒暂停', '产生提醒', '多窗口产生提醒', '双敲产生提醒', '铃声待确认提醒', '闹钟确认', '门铃确认', '等候补提醒')
LIMIT = 16384


def read_frames(device):
    trace = device['windows']
    if not isinstance(trace, dict) or trace.get('format') != 'target-windows-v1' or type(trace.get('truncated')) is not bool:
        raise ValueError('不支持的窗口诊断格式')
    data = trace['data']
    if not isinstance(data, str) or len(data) > 4*((LIMIT*ROW.size+2)//3):
        raise ValueError('窗口诊断长度异常')
    raw = base64.b64decode(data, validate=True)
    if len(raw) % ROW.size or len(raw) > LIMIT*ROW.size:
        raise ValueError('窗口诊断行不完整')
    frames = list(ROW.iter_unpack(raw))
    times = [row[0]/1000 for row in frames]
    for i, row in enumerate(frames):
        if not 0 <= times[i] <= device['duration_s'] or (i and times[i] < times[i-1]):
            raise ValueError('窗口时刻异常')
        for peak, reason in zip(row[1::2],row[2::2]):
            if not -1 <= peak <= 1000 or reason >= len(REASONS) or (peak == -1 and reason != 0):
                raise ValueError('窗口分数或判断无效')
    return frames, times


def background_coverage(device):
    """Credit only the span of uninterrupted, valid three-class inference."""
    if 'windows' not in device:
        return 0
    frames,times=read_frames(device)
    config=device['configuration_at_start']
    if (device['windows']['truncated'] or config['paused'] or
            not all(config['enabled'][kind] for kind in LABELS) or len(times)<2):
        return 0
    if times[0]>1.75 or device['duration_s']-times[-1]>.75:
        return 0
    if any(b-a>.75 for a,b in zip(times,times[1:])):
        return 0
    if any(reason not in (1,2,3,6,7,8,9,10,11,12) for row in frames for reason in row[2::2]):
        return 0
    return times[-1]-times[0]


def window_evidence(device, truth):
    frames,times=read_frames(device)
    items = []
    for event in truth:
        start, end = event['onset_s'], min(device['duration_s'], event['offset_s']+2)
        first, last = bisect_left(times,start), bisect_right(times,end)
        col = 1+2*LABELS.index(event['label'])
        subset = frames[first:last]
        scores = [row[col] for row in subset if row[col]>=0]
        reasons = Counter(REASONS[row[col+1]] for row in subset)
        items.append(dict(label=event['label'], start=start, windows=len(subset),
                          peak=max(scores)/1000 if scores else None, reasons=reasons))
    return items


def doorbell_comparison(device,truth):
    probe=device['windows']['doorbell_probe']
    if not isinstance(probe,dict) or probe.get('model')!='fsd-linear-20261211':
        raise ValueError('未知的门铃候选模型')
    frames,times=read_frames(device)
    data=probe.get('data')
    if not isinstance(data,str) or len(data)!=4*((len(frames)+2)//3):
        raise ValueError('门铃对照窗口数不一致')
    codes=base64.b64decode(data,validate=True)
    if len(codes)!=len(frames) or any(v>3 for v in codes):
        raise ValueError('门铃对照数据无效')
    rows=[('本轮全部窗口',Counter(codes))]
    for event in truth:
        start,end=event['onset_s'],event['offset_s']+2
        first,last=bisect_left(times,start),bisect_right(times,end)
        rows.append((f"{start:.1f} 秒 · {dict(zip(LABELS,('敲门','门铃','闹钟')))[event['label']]}",Counter(codes[first:last])))
    return rows
