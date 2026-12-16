# RC14 门铃独立性与回放口径

本批在运行识别前按来源筛选，专供非商业内部评测。[冻结清单](../evaluation/rc14_sources.json)含 38 份不同录音，逐条取整到毫秒后合计 555.647 秒。**只有一条新作者门铃具有明确室内实录说明**，另有一条弱证据门铃。没有达到 30 至 50 个新独立门铃来源的目标。请按组报告原始命中数，不将代理声音、同作者的其他录音、不同按铃次数或加噪版本计为新的独立家庭。

| 分组 | 录音数 | 解释 |
| --- | ---: | --- |
| `door` | 1 | 芬兰室内门铃，作者描述录音设备与地点、后期编辑，含不同按铃方式。未独立核实是否在自家住宅录制 |
| `door_weak` | 1 | 上传说明为门铃，缺少设备、住宅及录制方式说明 |
| `same_creator` | 11 | RealDESED 住宅录音，有铃声区间和门口事件情境，作者的其他声音在历史库出现过。独立于前两组统计 |
| `entry` | 3 | 商店进门提示音两条、住宅门锁开启蜂鸣一条。程序按门铃代理回放 |
| `phone`、`appliance` | 3、2 | 电话铃、振动、模仿门铃的通知，冰箱和微波炉 |
| `transport`、`bell`、`lock` | 6、9、2 | 电梯、车辆和地铁，钟声、乐器或铃声，钥匙开锁和拒绝通行音效 |

最后两行共 22 份干扰录音。时钟报时等声音归入干扰，不能用于测量闹钟召回率。标注依据作者说明、公开标签和已有事件区间，未逐条人工听审。

## 来源与许可

[Freesound](https://freesound.org/) 部分共 27 条，按上传者去重。使用其公开 Ogg 预览。通过 [Openverse](https://openverse.org/) 和 [Meranti 说明索引](https://huggingface.co/datasets/Meranti/CLAP_freesound/blob/main/freesound_meta.csv)核对来源。两条门铃的许可与录音说明来自后者，使用同一作者在公开索引中的预览编号定位文件。下列 7 条保留作者署名、作品名、来源页和许可。其余 20 条为 [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/)。

| 公开作者与作品 | 许可 |
| --- | --- |
| markkuyp · [Doorbell - interior - different variations - ovikello - sisa - eri versioita](https://freesound.org/s/342456/) | [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) |
| harpoyume · [sound of the bell](https://freesound.org/s/85994/) | [CC BY-NC 3.0](https://creativecommons.org/licenses/by-nc/3.0/) |
| zebragrrl · [Convenience Store Door Chime](https://freesound.org/s/632227/) | [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) |
| crz1990 · [Vintage Microwave Timer Bell Ring](https://freesound.org/s/135873/) | [CC BY 3.0](https://creativecommons.org/licenses/by/3.0/) |
| marcel_farres · [bicycle bell](https://freesound.org/s/186096/) | [CC BY 3.0](https://creativecommons.org/licenses/by/3.0/) |
| j_soundeffects · [Open Door Buzzer on 1979 Mercury Zephyr Sedan](https://freesound.org/s/636005/) | [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) |
| bogenseeberg · [lastbell.Posledny Zvonok](https://freesound.org/s/592591/) | [CC BY 3.0](https://creativecommons.org/licenses/by/3.0/) |

[RealDESED](https://zenodo.org/records/20056072) 由 Florian Schmid、Paul Primus、Alexander Fichtinger、Tara Jadidi、Tobias Morocutti 和 Gerhard Widmer 发布。仅选取元数据声明 CC0 的原录音，事件标注依据该库 [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) 条款使用，筛选后将秒四舍五入到毫秒。所有 `split=train` 均指上游存储分区，声境只用于回放。该库的 `bell_ringing` 包含多类铃声，仅保留录制者说明提到门铃，或明确描述响铃后去开入户门等情境的条目。类别依据场景推断，无法核实设备型号或排除录制者使用播放音效。没有明确许可的 [Edge Impulse Doorbell Chimes](https://studio.edgeimpulse.com/public/237590/latest/acquisition/testing) 未下载录音。[OpenGameArt](https://opengameart.org/content/doorbell-ring) 转引的既有 Wikimedia 音频和 [BeepBox 合成门铃](https://opengameart.org/content/doorbell) 也未纳入。

## 历史重叠检查

- 对比 2,879 个历史候选编号、345 个上传者编号和 1,805 个归一化别名。对所有新录音比对 6,047 个历史 PCM 摘要，没有相同项。另对 Freesound 候选沿用 [RC13 局部相关筛查](rc13-data.md)，本次核对 6,185 段历史素材，跳过 63 段过短、过长或无法处理的素材。不能排除跨平台改名、不同录音重现同一旋律或预训练集重合。
- 核对本机 666 份历史 RealDESED 录音，24 条缺少唯一作者记录。新增 11 条各有唯一作者标记且互不相同。各自作者的旧录音均无铃声目标标记、无 `bell_ringing` 区间，说明中也未提到 bell 或 buzz。对这 11 位作者的 12 对新旧录音另做 4 kHz 整段滑动相关复查，绝对相关最大约 0.084。保留同作者分组，避免将同一环境的其他声音当作未知住宅。未导出参与者标识。
- 筛选时未运行模型。未取得原件、作者不清、许可不明、只有含糊的铃声描述或缺少官方区间的住宅录音不纳入 RealDESED 组。筛选出的 17 份候选住宅录音中有 6 份因下载超时、代理或服务器错误未取得完整的可验证分片，保留成功获取并通过校验的 11 份。若后续根据评测结果调整模型，需要将本批转作回归测试。

## 复现

按 [RC12](rc12-data.md) 的转换环境从仓库根目录运行。默认离线，首次获取缺失原件需显式指定 `--fetch`，包含一条仅供非商业用途的录音。原音和混音均不进入代码仓库、训练或安装包。

```powershell
python -B -m unittest evaluation.test_rc14_data
python -B -m evaluation.rc14_data "../数据集资料/audio-downloads" --fetch
python -B -m evaluation.rc14_data "../数据集资料/audio-downloads"
```

如有原始标注表，可在最后一项命令后追加 `--audit-creators train/annotations_raw.csv validation/annotations_raw.csv test/annotations_raw.csv` 核对 RealDESED 作者分组。完整复核还需历史音频目录。下载仅接受固定地址、固定摘要及 RealDESED 精确 ZIP 分片，源文件变化或不可用时停止，现有文件不覆盖。

目录 `rc14/raw/` 为原件，`rc14/16k/` 为完整转换结果。声道取均值，重采样为 16 kHz 单声道 16 位 PCM。公开清单锁为 `56622f4b903ef10df8e634b324a73f6f95976d1139103424d95c91ed9a6bac08`（UTF-8、LF）。`intervals_ms` 相对原录音起点，只有 RealDESED 组可用于事件计时。`activity_ms` 为首尾超过峰值功率 −24 dB 的 20 毫秒完整帧范围，仅用于没有官方标注时确定混音功率。未增加人工起点。

以 `evaluation` 为模块搜索路径调用 `rc14_data.challenge(downloads)`。复用 [RC12 混音](../evaluation/residence_noise.py)的两段 DEMAND 背景，各录音包含原声、10 dB 和 0 dB，合计 114 条回放。三个条件均在头尾各补 16,000 个采样点，保持长度和时间位置一致。回放比较区间应统一加 1,000 毫秒。
