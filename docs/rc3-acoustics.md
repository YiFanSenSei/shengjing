# 声境 RC3 · 背景声中的成对敲击

安静环境里容易听到的一组敲门，混入厨房或客厅背景后，声音分类器可能只给出很低的敲门分数。RC3 同时检查**敲击形态和本机模型证据**。在本轮 601 个目标声和背景等能量的混音中，敲门提醒从 473 次命中增加到 487 次，仍有 114 个漏报。实测前请在「诊断与测试工具」同时打开「居家声音增强模式（试验）」和「门铃与敲门多窗口识别（试验）」。

## 手机怎样处理

1. 沿用 975 毫秒音频窗和 250 毫秒步长。保留原有的直接得分、重复窗口与[撞击对判据](short-knock-and-rings.md)。暂停提醒、关闭任一试验开关或模型无法输出嵌入时，不使用新分支。
2. 在同一音频窗里，要求基础敲门分数大于零，已有敲门迁移分类头得分至少 0.875。新分支不会提高原始分数，也不再运行一次 YAMNet。
3. 仍需相隔 80–600 毫秒、各自比前后局部背景突出的两个峰。两峰能量相差最多四倍，形态分类器得分至少 0.60。两峰相隔两个采样点的归一化差分能量经平滑后，几何均值不超过 1/8，以减少尖锐短响带来的误报。这些分数用于工程判定，不能直接读成事件发生概率。
4. 符合条件的撞击对仍走原来的提醒策略，受类别开关、同次来访合并与提醒间隔限制。门铃、闹钟和个性化档案的决策逻辑不变。

## 同音轨复测

使用既有 PCM、YAMNet 分数和嵌入缓存，分别跑 RC2 原代码与 [Java 成对回放](../evaluation/RingReplay.java)。对照分支的每条提醒及时间戳都与 RC2 一致。两个分支都启用增强、多窗口和居家模式，不使用个人档案，不创建等候任务。每个条件只计是否至少请求过一次敲门提醒。实际手表送达另测。

| 目标与条件 | 片段条件数 | RC2 命中 | RC3 命中 |
|---|---:|---:|---:|
| 敲门原声 | 619 | 601 | 602 |
| 敲门 +10 dB | 601 | 561 | 561 |
| 敲门 0 dB | 601 | 473 | 487 |
| 合计 | 1,821 | 1,635 | 1,650 |

其余 3,058 个片段条件中，79 个曾误触发敲门，两版相同。其中普通干扰 74/2,231，门铃 4/522，标为闹钟或包含闹钟的组合 1/305。所有非敲门片段的提醒序列和时间戳都未变。5 条连续背景共约 25 分钟，未出现任何提醒。门铃误触发闹钟仍为 22/522，需单独优化。

15 个新命中中，9 个来自 York，其余分布在 BBC、FSD 等既有样本中。原困难组的双敲在 0 dB 下从 1/5 到 2/5，轻敲在原声下从 7/8 到 8/8，0 dB 轻敲仍为 5/8。多种混音重复使用相同原录音，且选择判据时看过这批回放。**这是历史数据上的开发复测，不能据此估计新家庭、陌生房门的成功率。**

## 更换背景复核

固定上述判据后，用[短敲组的 82 段原录音](short-knock-and-rings.md)另做两组混音。对每条录音轮换至下一种 DEMAND 环境，并将起点额外偏移 17 秒后取模。0 dB 表示整段目标与背景等能量，−3 dB 时背景更强。这里换了混音条件，仍然使用原来的声音来源。

| 条件 | 敲门命中 | 其中轻敲 | 其中双敲 | 非敲门误触发敲门 |
|---|---:|---:|---:|---:|
| 新背景 0 dB | 6 → 7 / 19 | 1 → 2 / 8 | 2 → 2 / 5 | 1 → 1 / 63 |
| 新背景 −3 dB | 7 → 7 / 19 | 1 → 1 / 8 | 3 → 3 / 5 | 2 → 2 / 63 |

更换背景后，轻敲仍容易被掩盖。下一次真机测试应固定手机位置和距离，分别测电视人声下的真实房门轻敲、双敲和敲桌、放杯等干扰，区分没有生成提醒和手表没有收到。

## 如何复现

使用 [Beta 7 的音频环境与缓存](room-training.md)和 JDK 17。将 AUDIO_DIR 和 MODEL_FILE 换成已有音源目录和校验过的 YAMNet 文件。先建好 tmp 目录。第一条处理历史数据，随后五条补齐铃声与干扰集。最后一条重新从原始音频生成换背景的混音并运行两版 Java 逻辑。

```sh
python evaluation/ring_replay.py AUDIO_DIR MODEL_FILE tmp/history.json --knock --development --esc --require-safe
python evaluation/ring_replay.py AUDIO_DIR MODEL_FILE tmp/set24.json --knock --fresh24 --require-safe
python evaluation/ring_replay.py AUDIO_DIR MODEL_FILE tmp/set25.json --knock --fresh25 --require-safe
python evaluation/ring_replay.py AUDIO_DIR MODEL_FILE tmp/set26.json --knock --fresh26 --require-safe
python evaluation/ring_replay.py AUDIO_DIR MODEL_FILE tmp/set27.json --knock --fresh27 --require-safe
python evaluation/ring_replay.py AUDIO_DIR MODEL_FILE tmp/set28.json --knock --fresh28 --require-safe
python evaluation/knock_stress.py AUDIO_DIR MODEL_FILE tmp/knock-stress.json
```

每个分组的 `knock` 统计至少一个敲门请求的片段数，`knock_requests` 统计请求次数。组合音轨沿用既有统计规则，从闹钟开始后计数。安全回归检查逐条比较是否丢失原本正确的首次提醒，是否增加非目标类别的错误请求或改判。
