# 声境 2.0 Beta 6 · 听出门铃和家里的相似声音

对于听障人士和听力下降的老年人，一条错误的「闹钟」可能让人错过来访，一条错误的「门铃」又可能让人白跑一趟。本版把两类情况分开处理。

- 在增强识别中，声音很像门铃且其他证据支持时，补发原来可能遗漏的门铃判断。闹钟证据偏弱并与门铃证据冲突时，保留待确认的铃声提醒。待确认不计入识别正确。
- 选用个人门铃后，如果家中一个固定的干扰声反复被认错，可[分两次采集并确认保存](ignore-bell.md)。只在本机保留一个干扰声的平均特征。重新学习门铃时清除旧的干扰声，也可单独删除。通用识别仍有可能误报。

## 四组电脑回放

每段门铃分别在原声、高于背景 10 dB 和与背景等强三种条件下回放。表内箭头左侧为 Beta 5，右侧为 Beta 6。首报指首次触发提醒的类别，后续静默修正不追溯改变首报。最后两列分别统计首次报为闹钟和全程未提醒的次数。

| 门铃组 | 原声正确 | +10 dB 正确 | 0 dB 正确 | 首报正确合计 | 首报闹钟 | 未提醒 |
|---|---:|---:|---:|---:|---:|---:|
| [历史开发与回归](../evaluation/ring-spectrum.json) | 83 → 84 | 70 → 71 | 62 → 64 | 215 → 219 / 381 | 13 → 11 | 134 → 130 |
| [Beta 4 复测](../evaluation/ring-spectrum-24.json) | 3 → 3 | 2 → 2 | 1 → 1 | 6 → 6 / 30 | 0 → 0 | 24 → 24 |
| [Beta 5 复测](../evaluation/ring-spectrum-25.json) | 2 → 2 | 1 → 1 | 1 → 1 | 4 → 4 / 6 | 0 → 0 | 2 → 2 |
| [本轮新音源](../evaluation/ring-spectrum-26.json) | 7 → 7 | 8 → 8 | 6 → 6 | 21 → 21 / 39 | 2 → 2 | 15 → 15 |

**改善集中在历史开发组。** 补回 4 次来自两条录音。其中 393333 在 0 dB 补回 1 次，fs-474946 在三种条件各补回 1 次。383976 在两种混音下从闹钟改报待确认铃声。历史闹钟仍为 165/230，敲门仍为 1,635/1,821。全部 4,744 次回放按轨迹检查，没有发现原有正确首报丢失、门铃和闹钟互报增加或干扰声额外触发提醒。

**新音源没看到改善。** [29 条评测录音](../evaluation/holdout26.json)来自 BigSoundBank 和 SoundBible 的两位作者，多段录音可能使用同一设备。每条回放三次，共 87 次，不能当成 87 个独立家庭。13 段门铃中的 39 次回放，另有 1 次首报待确认。6 段闹钟首报正确 15/18。10 段干扰声触发 8/30 次，分别为敲钵 3 次、座机 2 次、电梯 2 次、水壶 1 次。两版结果相同。Beta 5 复测中干扰声仍误报 9/18 次。这些短片不能估计每小时误报次数。

## 识别如何工作

[手机端频谱计算](../agent/engine/src/main/java/org/shengjing/core/BellSpectrum.java)复用已有的快速傅里叶变换，每 50 毫秒取一帧，在最近 1.5 秒观察 24 个频带的能量分布、起落和五种时间间隔下的音高关系。模型用 125 项特征给出分数，仅依赖当前和过去的声音。无需第二个音频模型运行环境。增强模式下再与已有模型、门铃线索和干扰信号共同判断，强闹钟和匹配的个人闹钟仍有自己的判断路径。频谱分数不能单独发起来访提醒。

[训练程序](../evaluation/train_spectrum.py)沿用 Beta 5 的 394 条训练音源，加入[5 条门铃和 20 条干扰声](../evaluation/spectrum-training.json)，包括自行车铃、水壶、敲钵、地铁门和电梯。419 条共含 112 条门铃、84 条敲门、21 条闹钟和 202 条干扰声。混音、变调等扩充后加上 160 个合成样例，共 2,087 个输入，其中门铃 640 个。基础模型只在训练时帮助定位片段，经过四轮挑选难例和拟合得到[频谱权重](../agent/engine/src/main/java/org/shengjing/core/SpectrumWeights.java)。本轮从音频重新训练导出的权重与仓库版本一致。

新音源核对文件摘要、编号与作者，按许可保留来源和署名。新增评测的作者允许在该组内重复，与已知训练作者分离。未用该组结果调整本版。尚无足够的中国住宅实录验证本地适用性。公开仓库不包含原声、家庭声音特征或签名密钥。

## 复现和验收

沿用[音频环境与数据准备](ring-beta2.md)，使用 JDK 17，AUDIO_DIR 指向音源目录，MODEL_FILE 指向已核对的基础模型。先创建 tmp 输出目录。支持自动下载的音源可加 `--fetch`。

```text
python evaluation/train_spectrum.py AUDIO_DIR MODEL_FILE tmp/SpectrumWeights.java
python evaluation/ring_replay.py AUDIO_DIR MODEL_FILE tmp/history.json --spectral --development --esc --require-safe
python evaluation/ring_replay.py AUDIO_DIR MODEL_FILE tmp/set24.json --spectral --fresh24 --require-safe
python evaluation/ring_replay.py AUDIO_DIR MODEL_FILE tmp/set25.json --spectral --fresh25 --require-safe
python evaluation/ring_replay.py AUDIO_DIR MODEL_FILE tmp/set26.json --spectral --fresh26 --require-safe
```

上述对照没有加载个人档案。`--require-safe` 检查相对上一版的退步，已有漏报和错报仍会出现在报告中。[家庭档案回放](household-replay.md)沿用 Beta 5 的通用模型，另行检查个人匹配。未学习干扰声时，774 个既有档案与声音组合的匹配结果保持一致。两段学习样本不能再用来证明纠错有效，尚缺第三次独立发声的实测。

集中真机验收时，用真门铃、相似闹钟和敲门分别测试。对照门开关、不同房间、电视背景、手机锁屏与手表同步。记录首报、额外提醒、延迟和长时间无目标时的误报。学习干扰声后另响一次，确认真门铃能继续提醒，再删除干扰声复测。电脑结果不能代替以上验收。
