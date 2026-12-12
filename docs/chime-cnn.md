# 独立频谱卷积网络能否减少家庭铃声漏报？

**保留 [Beta 7](room-training.md) 的手机提醒逻辑。** 新模型从音频频谱独立学习门铃和闹钟。联合现有算法后，历史回放补回同一段旋律门铃的两种条件，同时在四条干扰录音中新增六次误报。新采集组未见新增收益。所有结果都来自电脑回放，手机、手表、功耗及日常误报频率尚待集中实测。

## 如何查看示例

本地生成的「声音实验台」可断网打开。选择示例或本地音频即可看到频谱模型对门铃和闹钟的判断，全程无需播放。点击曲线定位声音，展开「对比三种方案的首次提醒」查看同一示例的原声和加噪回放。上传控件只读取所选文件，最多分析前 60 秒，无麦克风权限或上传请求。本地文件只做 CNN 推理，不套用示例的结果。

| 选哪一段 | 能看到什么 |
|---|---|
| 02 双音机械门铃 | 原声两套模型都能识别。背景与目标等强时均漏报。 |
| 06 家用对讲门铃 · 15 | Beta 7 在原声中未提醒，加噪后两次报成闹钟。CNN 三次均未提醒。 |
| 09 住宅门铃 · E | 三种方案在三种环境下均正确首报。 |
| 12 叮铃声闹钟 | 约 73 秒的长录音，Beta 7 能识别，CNN 全部漏报。 |
| 16 微波炉按键声 | 两套模型都容易误报闹钟。 |
| 18 电话铃声 | CNN 三次首报门铃。现有系统及联合方案三次均未提醒。 |

曲线是每个类别的模型原始分数减对应阈值，过零表示证据达标。触发提醒还要经过类别冲突处理和事件策略。表中是预先冻结的回放结果，曲线在本地实时计算。浏览器用 21 条原长示例对照 Python 推理，1,110 个窗、2,220 个分数，最大绝对差约 0.000012，阈值判断全部一致。此项仅验证实现的一致性。

## 从 486 条训练音源复核到 468 条

沿用 [Beta 7 训练资料与署名](room-training.md)，核对文件摘要、来源说明和存疑录音。没有逐条试听全部文件。[27 条处理说明](../evaluation/chime-audit.json)只作用于本实验。

- 9 条改为干扰声。例如[门禁开锁](https://freesound.org/people/golovlev.sound/sounds/390196/)和[关闭闹钟的动作](https://freesound.org/people/Nicolas4677/sounds/446573/)容易与来访或响铃标签混淆。
- 18 条排除，包括同一机械门铃的变调剪辑、来源有重叠风险的改编和混合多个事件的干扰录音。保留[该门铃原始录音](https://freesound.org/s/275070/)。
- 保留 97 条门铃、23 条闹钟、84 条敲击和 264 条干扰。敲击仅作为两类铃声的反例。共 338 个[匿名作者组](../evaluation/chime-groups.json)。按[原有四折](../evaluation/room-folds.json)分组，同一已知作者及其增强音频只在一折出现。作者、设备和住宅不能画等号。

使用背景混音、滤波、反射、变速和时间偏移。每条非敲击生成 16 种输入，敲击 5 种，共 6,564 个输入，包含 305,478 个可选的重叠窗口。训练每轮从每个输入选 4 个窗口，覆盖前中后段显著声响并补一个随机窗口。窗口和增强版本都不能当成独立录音计数。

## 同样数据下，三种方法如何比较

[独立 CNN](../evaluation/train_chime_cnn.py)随机初始化，只接收 [16 kHz 单声道的对数梅尔频谱](../evaluation/chime_mel.py)，不读取 YAMNet 分数或特征。50 毫秒一帧，回看最近 2 秒，64 个频带，每 250 毫秒更新。四层步幅卷积分别用 12、20、32、48 个通道，合并平均和最大池化。模型含 22,686 个参数，两个独立输出。以整段录音标签训练，用平滑最大值合并四个窗，避免把静音段全标成响铃。

[四折结果](../evaluation/chime-validation.json)按整条录音取峰值，计算平均精确率 AP，越大表示正例越靠前。原始 YAMNet 使用 Doorbell 与 Ding-dong 的最大值及 Alarm clock 类别。迁移模型按 Beta 7 的组合方式在复核后的训练折上重新拟合。按六项 AP 的等权均值在第 6、12、18、24 轮中选择第 24 轮。这份验证兼用于选轮次和阈值，不能当独立测试成绩。

| 方法 | 门铃原声 | 门铃 0 dB | 门铃滤波混响 | 闹钟原声 | 闹钟 0 dB | 闹钟滤波混响 | 均值 |
|---|---:|---:|---:|---:|---:|---:|---:|
| 原始 YAMNet | 0.592 | 0.537 | 0.586 | 0.604 | 0.460 | 0.553 | 0.555 |
| 独立 CNN | 0.578 | 0.597 | 0.600 | 0.558 | 0.544 | 0.549 | 0.571 |
| Beta 7 方式重新拟合 | 0.703 | 0.637 | 0.650 | 0.673 | 0.565 | 0.567 | 0.632 |

原声和 0 dB 各用 468 条，滤波混响用 384 条，后者不含敲击。原声与噪声条件配对，训练和验证会复用同一组背景录音。AP 衡量排序，无法解释为用户会收到提醒的概率。独立 CNN 在 0 dB 两项均胜过原始 YAMNet，六项均未超过迁移模型。

## 真实提醒策略的回放

[回放程序](../evaluation/ChimeReplay.java)给三种方案相同的音频和时间轴，开启增强和时序逻辑，不使用个人档案。基线使用手机当前发布的 Beta 7 权重。CNN 单独工作时只报两类铃声，按四折负样本峰值选阈值，使每个验证条件下过线的负片段比例不超过 2%。这项限制不保证新录音的误报率。联合方案只在此前判断不足时尝试补报，须连续两窗达标且有其他声学线索支持。参数在新组回放前固定。

下表按第一条新提醒统计，待确认、后续改判和同类重复提醒不计作首报正确。配对回放从闹钟开始时计。干扰栏为有提醒的片段次数，越少越好。CNN 不处理敲门，不能直接比较三者所有类别的误报总数。

| 组别与方案 | 门铃正确 | 门铃先报成闹钟 | 闹钟正确 | 干扰声触发 |
|---|---:|---:|---:|---:|
| 历史 4,816 次 · Beta 7 | 269/492 | 15/492 | 210/296 | 128/2,207 |
| 历史 · 独立 CNN | 165/492 | 2/492 | 131/296 | 108/2,207 |
| 历史 · 联合 | 271/492 | 15/492 | 210/296 | 134/2,207 |
| 新增 63 次 · Beta 7 | 19/30 | 2/30 | 5/9 | 6/24 |
| 新增 · 独立 CNN | 8/30 | 0/30 | 0/9 | 6/24 |
| 新增 · 联合 | 19/30 | 2/30 | 5/9 | 6/24 |

- 历史组含 1,821 次敲门，当前版和联合方案均认对 1,635 次。旧测试中有与训练作者重合或署名不完整的资料，只作开发回归。重新计算的 Beta 7 轨迹与此前 4,816 条记录逐条相同。
- 联合方案补回的是同一条旋律门铃的原声和 +10 dB，另外六次误报中五次报门铃、一次报闹钟。两种方案在新增组的闹钟片段均有六次首报后的额外提醒，缺少逐次发声标注，不能断定全部为重复提醒。
- [新增 21 条来源及许可](../evaluation/holdout28.json)包括 4 段家用对讲、2 段住宅门铃、3 段机械门铃、1 段商店悬铃、3 段闹钟、8 段干扰声。其中两段干扰声明确为拟音。每条分别测试原声、+10 dB 和 0 dB，未加入训练或选阈值。5 个署名主体，部分录音由同一人制作。样本集中在少数来源，无法推算中国家庭准确率。
- [逐条首报和汇总](../evaluation/chime-trial.json)显示，4 段对讲铃中，2 段在三种条件下均被当前版认对，另 2 段均未正确首报。CNN 在所有对讲和闹钟样本上均未触发正确首报。下一批应扩大不同型号的住宅对讲和闹钟，并单列微波炉、座机、车铃等易混淆反例。保留本轮数据作回归，另找未参与开发的录音复测。

## 复现与边界

在仓库根目录使用 [Beta 7 音频环境](room-training.md)、JDK 17、TensorFlow 2.20 和 Keras 3.15.1。AUDIO_DIR 指已核对的本地录音目录，MODEL_FILE 指项目使用的 YAMNet。下载可用来源时给音频准备命令和回放命令增加 `--fetch`。部分来源可能需按原始许可自行取得。演示页读取已下载并通过摘要检查的文件。录音、训练缓存、生成的演示页与模型文件仅保存在本地。

```text
python evaluation/chime_mel.py AUDIO_DIR tmp/mel
python evaluation/room_audio.py AUDIO_DIR MODEL_FILE tmp/room-cache
python evaluation/chime_baseline.py tmp/room-cache tmp/reference
python evaluation/train_chime_cnn.py tmp/mel tmp/fold0.keras --fold 0
python evaluation/train_chime_cnn.py tmp/mel tmp/fold1.keras --fold 1
python evaluation/train_chime_cnn.py tmp/mel tmp/fold2.keras --fold 2
python evaluation/train_chime_cnn.py tmp/mel tmp/fold3.keras --fold 3
python evaluation/chime_compare.py tmp tmp/reference tmp/validation.json
python evaluation/train_chime_cnn.py tmp/mel tmp/full.keras --epochs 24
python evaluation/chime_export.py tmp/full.keras tmp/mel tmp/chime.tflite
python evaluation/chime_trial.py AUDIO_DIR MODEL_FILE tmp/chime.tflite tmp/validation.json tmp/trial.json --history
python evaluation/chime_demo.py tmp/full.keras AUDIO_DIR tmp/demo.html --validation tmp/validation.json --trial tmp/trial.json
python -m unittest discover -s tests
python -m unittest discover -s evaluation -p "test_*.py"
```

`--history` 可省略，只保留新组 63 次回放。固定种子为 70428，不同计算库和线程可能影响结果，复跑应按本次验证选择轮次。本文记录的浮点 TFLite 模型 92,924 字节。按每条训练源各取一窗检查导出误差，最大绝对差约 0.000006。模型本身不含音频预处理、事件合并和通知逻辑，未接入手机。
