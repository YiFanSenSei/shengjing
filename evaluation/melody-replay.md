# 复现三次录入后的门铃旋律回放

在仓库根目录运行 [melody_replay.py](melody_replay.py)。脚本编译当前 [HouseholdReplay.java](HouseholdReplay.java) 和识别引擎，再以 `--melody` 模式从音频和模型特征重算匹配及提醒策略。输出记录软件请求，不代表手机、手表已经发出提醒。

## 两种运行方式

准备 Python 3.11 或更新版本和 JDK 17。已有缓存时，回放只需 Python 标准库。下列命令均只使用三个开发批次，并将结果写入本地临时目录。正式复测由评测负责人在冻结方案后去掉 `--development`，另选输出路径。

```sh
python evaluation/melody_replay.py tmp/dev.json --cache-root tmp --development
python -m unittest discover -s tests -p test_melody_replay.py
```

从原始音频重算时使用项目音频评测环境及原版 YAMNet。预先备好 [历史门铃与非门铃素材](lesson_replay.py)、DEMAND 背景和 RealDESED。下方第一行补齐 RealDESED 训练分区。正式复测还需用 `--split test` 获取测试分区。第二行会核对源文件和模型摘要，重新提取全部窗口的特征，完成后自动清理本次临时音频和特征。输出文件所在目录应已存在。

```sh
python evaluation/time30_fetch.py /path/to/audio-downloads --split train --fetch
python evaluation/melody_replay.py tmp/fresh.json --downloads /path/to/audio-downloads --model /path/to/yamnet.tflite --development
```

## 复现四批基线和第五批追加检验

默认读取原来四批，使用当前门铃旋律匹配。加 `--sustained-only` 会向 Java 传入 `-Dshengjing.sustainedOnly=true`，用于对照冻结时的持续音版本。两者都使用同一组音轨，无需重新提取窗口特征。下面两条命令分别对应 [冻结结果](melody30-frozen.json) 和 [四批结果](melody30-results.json)。

```sh
python evaluation/melody_replay.py tmp/frozen.json --cache-root tmp --sustained-only
python evaluation/melody_replay.py tmp/four.json --cache-root tmp
```

可选第五批使用 [9 份独立来源文件](time31-sources.json) 和 [3 份跨文件档案](time31-extra.json)。这些录音来自 RealDESED 的训练分区，在本次项目中另外留出，每组第 4 次响铃均来自未用于该组前三次录入的另一文件。不同文件不证明是不同家庭或设备。比较时单列 `positive.extra`，不要将前四批再次回放的部分计作新的留出事件。

备好新增 WAV 后，第一条命令只生成 `tmp/t30/extra.bin` 和 `tmp/t30/extra.json`，没有模型策略回放或评估报告。第二条命令将新批次追加到原有四批，所有成功的旋律档案均与原负例配对。若改为从所有音频重新生成，则在 `--downloads` 和 `--model` 的完整回放命令后加 `--extra` 即可。

```sh
python evaluation/melody_replay.py --prepare-extra tmp --downloads /path/to/audio-downloads --model /path/to/yamnet.tflite
python evaluation/melody_replay.py tmp/five.json --cache-root tmp --extra
```

## 音轨与时间

| 批次前缀 | 内容 |
|---|---|
| `h29/repeat` | RealDESED 验证分区两份三次录入及各一次后续门铃。其余对照由下一批统一提供 |
| `h29/all` | [五份历史录音](household_replay.py)、原声和两种噪声条件、历次对照和第 29 批整段录音 |
| `t30/train` | [训练分区](time30-train.json)的重复门铃及完整来电或通知对照 |
| `t30/test` | 正式复测专用。[测试分区](time30-test.json)中有分段的门铃、整段非门铃对照和[跨录音组](time30-cross.json) |
| `t30/extra` | 仅在显式启用 `--extra` 时参与回放，新增 9 次录入和 3 次跨文件复测 |

缓存前缀后接 `.json` 音轨索引和 `.bin` 音频特征。脚本核对清单、顺序、样本数量和文件边界，合并时先放所有批次的录入，再按相同顺序放后续查询。用于回放的合并字节流以 `replay_sha256` 标识。本地缓存本身无法证明所用音频与模型版本，需验证来源时请从原始音频重算。缓存含音频，不上传仓库。

每份档案使用前三次响声，后续响声逐段测试。短录入严格按标记区间截取，居中补静音至四秒。第 30 批查询对同样的四秒片段首尾各补一秒。历史两秒短间隔组的查询仅在原二秒首尾各补一秒。整段对照首尾也各补一秒。报告中的 `captures_ms`、`range_ms` 是原录音的半开区间。匹配时刻 `hit_ms` 以及动作时刻是相对补静音后音轨起点的毫秒数，不等同于从真实按铃起算的延迟。跨录音组按固定清单顺序录入和复测，无法从不同原文件的时间戳推断录制先后。

## 解读报告

- `generic` 为通用提醒策略，`base` 叠加已有个人档案，`melody` 再加入旋律。增减均相对同一档案的 `base` 计算。每个动作依次记录类别、是否静默更新、毫秒时刻。首报仅取第一条非更新请求。
- `enrollment` 记录基础和旋律档案分别是否成功。`profiles` 保留逐档案录入和后续各条轨迹。`positive` 与 `by_condition` 分组汇总，含录入失败的档案。同一事件的多个噪声版本计作多次回放。只有 `clean` 可用于按后续响声计数。
- `negative` 将每条非门铃音轨与每个成功录入的旋律档案配对。按批次和标签汇总。`tracks` 是音轨数，`trials` 是配对数。`extra_wrong_bell` 统计门铃新请求数增加的配对，`extra_wrong_bell_with_updates` 还把静默改成门铃的动作计入比较。`lost_correct_alarm` 表示原先首报正确的闹钟被改错或漏掉。没有新增误报不意味着通用模式原本没有误报。
- `unfamiliar` 单列非本档案的其他门铃，排除本档案曾用过的录音。姓名不同、文件不同均不能证明设备不同。陌生门铃仍值得提醒，匹配其他档案反映的是区分能力。两类 `*_changes` 列表保留命中或改变结果的配对。
- 录音来源、作者和逐条许可见 `licenses.manifests` 指向的清单。清单按实际使用的录音 ID 去重计数。[RealDESED](https://doi.org/10.5281/zenodo.20056072) 标注采用 CC BY 4.0。[DEMAND](https://zenodo.org/records/1227121) 背景由 Thiemann、Ito、Vincent 提供，采用 CC BY-SA 3.0。混音与重采样由本地评测流程生成。

## 起录错位

在四批缓存上运行 `python evaluation/melody_offsets.py evaluation/melody-offsets.json --cache-root tmp`。只改变后续正例录音的起点，首部追加 0 到 40 毫秒静音，末尾补齐到下一次窗口结束。逐条结果见[错位报告](melody-offsets.json)，仅评价旋律检测，不经过提醒策略。
