# 声境 2.0 Beta 7 · 居家声音训练与独立回放

**最可信的结论是历史样本中的部分漏报得到改善，陌生门铃仍然难认。** 在门铃和背景声等强的模拟条件下，分组实验中的门铃和闹钟排序均有改善。换一批音源运行整套提醒流程，两版结果持平。还需在住宅里验证隔门、手机拾音和手表通知。

## 这批数据来自哪里

- [训练清单](../evaluation/room-training.json)增加 67 条音源。门铃 8 条，包含机械门铃、悬铃和商场门铃展示。闹钟 3 条。干扰声 56 条，涵盖电话铃、厨房电器、计时器、电梯、风铃及其他报时声。48 条 CC0、11 条 CC BY 3.0、8 条 CC BY 4.0。按录音附来源、作者、授权与文件摘要，手机保留需署名的素材信息。
- 剔除了疑似二次混音、开锁和按铃难以区分、闹钟标签不够明确的候选素材。保留的门铃中有一条移调音效，一条商店铃声伴有狗叫。没有把不同声源、混音或多次响铃当作不同住户。
- 加上过往 419 条，训练使用 486 条，含门铃 120、闹钟 24、敲门 84 和干扰声 258。训练不会读取用户的个人门铃或干扰声档案。
- [独立评测清单](../evaluation/holdout27.json)含 12 条门铃、4 条闹钟和 8 条干扰声。素材来自 FreeSoundsLibrary、BigSoundBank、SoundBible 和 Wikimedia Commons。核对编号、文件摘要、作者及波形相似度。该组有 7 位署名者，其中两人各贡献 9 条，部分与旧复测组作者相同。含对讲机音效，不能代表 12 个独立住宅，更不能推出中国住宅的实际识别率。

## 模型如何学习

[训练音频处理](../evaluation/room_audio.py)对 402 条非敲门录音各生成 16 种输入。每条敲门生成 5 种输入，用于区分敲击和铃声。保留原声，同时模拟不同背景响度、时间偏移、变速变调、隔门滤波、早期反射和衰减混响。合计 6,852 个输入，313,633 个重叠窗口。模拟混响未经真实房间标定。

[训练程序](../evaluation/train_room.py)复用固定的 YAMNet 特征，在最近 3 和 5 个窗口分别计算门铃和闹钟分数。从整条音频的标签出发，先用已有声音线索找可能响铃的位置，随后每轮挑选难分辨的片段，保留上一轮容易混淆的反例。每个分类器迭代选取 5 轮。原声与增强模型可在导出时合并权重，手机只需一次基础模型推理。

[分组表](../evaluation/room-folds.json)以原始录音编号为键。按作者分四组，旧 CC0 清单缺作者时用 FSD50K 的 uploader 补齐。以规范化的作者名分组，无法识别同一人使用不同账号的情况。每折保留 30 条门铃与 6 条闹钟，同一录音的全部版本和同一已知作者只进一折。逐折用另外三组训练。原声和等强背景各评 486 条，滤波混响评 402 条。噪声模拟复用训练环境，不能代表全新房间。

### 分组实验

下表是[四折验证](../evaluation/room-validation.json)中用每条录音最强窗口分数计算的平均精度 AP，越高表示越能把目标录音排在前面。AP 与手机首次提醒正确率的计算不同。

| 类别与训练方式 | 原声 | 等强背景 | 滤波混响 | 三种条件均值 |
|---|---:|---:|---:|---:|
| 门铃 · 仅原声 | 0.740 | 0.603 | 0.711 | 0.685 |
| 门铃 · 增强 | 0.716 | 0.686 | 0.685 | 0.696 |
| **门铃 · 两者等权** | **0.745** | **0.663** | **0.712** | **0.707** |
| 闹钟 · 仅原声 | 0.608 | 0.478 | 0.475 | 0.520 |
| **闹钟 · 增强** | **0.646** | **0.549** | **0.533** | **0.576** |
| 闹钟 · 两者等权 | 0.634 | 0.535 | 0.537 | 0.569 |

分别按三种条件的平均表现选择。门铃用原声与增强等权，闹钟用增强。选择模型后用全部训练源重新训练。[手机端](../agent/engine/src/main/java/org/shengjing/core/RoomEvidence.java)在增强与时序识别开启时，结合前后声音对短促铃声、悬铃和疑似闹钟补充判断。个人闹钟与已关闭的提醒类别有独立保护。家庭干扰声学习见[操作说明](ignore-bell.md)。

## 完整提醒流程

两版使用同一段音频、特征和时间轴，保持默认的回放策略，无个人档案。每段新音源测试原声、+10 dB 和 0 dB。下表为 Beta 6 到 Beta 7 的首次提醒正确次数。待确认和后续改判不计入正确首报。

| 回放组 | 总次数 | 门铃首报正确 | 闹钟首报正确 |
|---|---:|---:|---:|
| [历史开发与回归](../evaluation/ring-room.json) | 4,567 | 219 → 223 / 381 | 165 → 169 / 230 |
| [Beta 4 复测](../evaluation/ring-room-24.json) | 51 | 6 → 6 / 30 | 7 → 7 / 21 |
| [Beta 5 复测](../evaluation/ring-room-25.json) | 39 | 4 → 4 / 6 | 10 → 10 / 15 |
| [Beta 6 复测](../evaluation/ring-room-26.json) | 87 | 21 → 21 / 39 | 15 → 15 / 18 |
| [本轮独立复测](../evaluation/ring-room-27.json) | 72 | 15 → 15 / 36 | 9 → 9 / 12 |

- 4 次门铃补回来自两条历史录音，均在 +10 dB 与 0 dB 下改善。4 次闹钟补回来自四条录音，其中一次来自历史保留组。历史敲门保持 1,635/1,821，历史门铃首报闹钟仍有 11/381。
- 对 4,816 次逐条检查，未发现原有正确首报丢失、门铃与闹钟额外互报或干扰声提醒增加。另有 3 段本来就认对的长录音多出 5 次同类提醒，门铃 4 次、闹钟 1 次。缺逐次发声标注，可能存在重复提醒。这 5 次没有计入改善。
- 本轮独立复测中 19/36 次门铃没有提醒，另 2 次先报闹钟再报门铃。4 段门铃在三种条件下均正确，2 段部分正确，6 段均未正确首报。干扰声误报 2/24 次。模型冻结后才运行该批，未据此调整。四轮新增复测合计门禁对讲 0/9，机械门铃 2/18，仍是主要短板。
- 下一轮需要不同住宅、不同门禁型号的独立按铃与闹钟事件，单列先后顺序、额外提醒、长时间无目标时的误报和手表实际送达。电脑回放没有经过真实手机麦克风。

## 复现

使用[既有音频环境](ring-beta2.md)和 JDK 17。AUDIO_DIR 指本机音源目录，MODEL_FILE 指校验过的 YAMNet 文件。先创建 tmp 目录。采集特征时可加 `--fetch` 下载支持的来源，或用 `--shards N --index i` 按录音分片，i 从 0 到 N−1，每片运行一次。临时特征、录音与本地签名文件不提交。训练和验证使用单线程 OpenBLAS，固定 Python 3.12、NumPy 2.2.6 和 SciPy 1.16.3。不同数值库可能影响小数和量化权重。

```text
python evaluation/room_audio.py AUDIO_DIR MODEL_FILE tmp/room-cache
python evaluation/room_validation.py tmp/room-cache tmp/validation.json
python evaluation/train_room.py tmp/room-cache tmp/RoomWeights.java
python evaluation/ring_replay.py AUDIO_DIR MODEL_FILE tmp/history.json --room --development --esc --require-safe
python evaluation/ring_replay.py AUDIO_DIR MODEL_FILE tmp/set24.json --room --fresh24 --require-safe
python evaluation/ring_replay.py AUDIO_DIR MODEL_FILE tmp/set25.json --room --fresh25 --require-safe
python evaluation/ring_replay.py AUDIO_DIR MODEL_FILE tmp/set26.json --room --fresh26 --require-safe
python evaluation/ring_replay.py AUDIO_DIR MODEL_FILE tmp/set27.json --room --fresh27 --require-safe
python -m unittest discover -s evaluation -p test_room_training.py
```

本机重复拟合得到相同的 [Java 权重](../agent/engine/src/main/java/org/shengjing/core/RoomWeights.java)。从原声单独复跑最新 72 次与保存的汇总一致。`--require-safe` 用于相对旧版的回归检查，同类别重复提醒需要另行核对。
