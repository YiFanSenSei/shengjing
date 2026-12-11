"""Decode the bounded target-only window trace from an explicit phone field session."""
import base64
from bisect import bisect_left, bisect_right
from collections import Counter
import struct

ROW = struct.Struct('>ihBhBhB')
LABELS = ('knock', 'doorbell', 'alarm')
REASONS = ('无有效判定', '低于阈值', '同串合并', '间隔抑制', '类别已关', '提醒暂停', '产生提醒')
LIMIT = 16384


def window_evidence(device, truth):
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
