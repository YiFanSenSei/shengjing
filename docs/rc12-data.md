# RC12 陌生门铃与家庭铃声留出集

第一批之后又冻结了[独立补充清单](../evaluation/rc12_extra.json)。第二批共 11 份 RealDESED 录音，264.156 秒。9 份是来电，2 份为录制者与他人标注有分歧或需依靠场景推断的铃声，单独观察。初审罕见的录制者描述时没有把描述当成无争议真值。两批合计 35 份，580.195 秒。两批中的 15 个 RealDESED 新作者与旧样本已知作者无重叠，旧样本有 24 个无法确认作者。执行下文的获取或复核命令时加 `--include-extra` 可同时处理两批。

清单在北京时间 2026 年 12 月 16 日 12:57 冻结，冻结前没有运行识别模型。共 24 条录音、316.039 秒（逐条四舍五入到毫秒后相加），全部用于本轮留出。原音和重采样音频放在仓库外，仓库只含[清单](../evaluation/rc12_sources.json)、[获取校验脚本](../evaluation/rc12_data.py)和离线测试。

## 读结果时看哪些数

| 子组 | 条数 | 用途与证据边界 |
| --- | ---: | --- |
| `door` | 4 | 主门铃，能在原始页面核对具体来源或触发说明。按整段录音统计命中、漏报、错报闹钟 |
| `door_weak` | 3 | 补充观察，门铃证据来自文件名和标签。保留独立分母，不能并入主门铃 |
| `oven` | 8 | 微波炉操作、蜂鸣等家庭提示音，检查误提醒 |
| `call` | 5 | 来电或电话铃声，检查误提醒 |
| `wake` | 3 | 手机闹钟，检查改动是否误伤闹钟识别。覆盖不到独立机械闹钟 |
| `small_bell` | 1 | 室内手摇小铃，检查是否误报为来访或闹钟 |

主门铃的 4 个公开来源各有不同的上传者。仅[756258](https://freesound.org/s/756258/)明确提到在自己住所录制老式门铃。[827464](https://freesound.org/s/827464/)注明用便携录音机自行录制，[808367](https://freesound.org/s/808367/)标出连续四次按铃的时刻，[788346](https://freesound.org/s/788346/)是从视频剪出的老式手转门铃。没有独立证据证明这是 4 户住宅、4 种设备或无后期处理。按铃次数、截断、混响及加噪变体都不能扩大独立样本数。每条主门铃在分母中占 25 个百分点，报告时请优先写“命中几条／共几条”。

补充来源 [155907](https://freesound.org/s/155907/)、[201030](https://freesound.org/s/201030/)、[392561](https://freesound.org/s/392561/) 录制条件未核清，最后一条仅 781 毫秒且幅度低。Freesound 补充和干扰组依据公开列表、标签及许可筛选，未逐条人工听审。已排除明确标为合成、软件制作、游戏提示、交通信号等候选。若发现来源或标签有误，标记局限、另建新清单，不要依据模型结果替换样本。

## 出处和复核

- 20 条来自 [Freesound](https://freesound.org/) 的公开高质量 Ogg 预览。检索包含英语、法语、西班牙语、德语、意大利语、葡萄牙语、荷兰语和俄语等关键词。逐项要求列表显示 Creative Commons 0，主门铃另核原始页面。清单保留公开声音编号、出处和预览地址，不导出账户档案。
- 4 条来自 [RealDESED 记录 20056072](https://zenodo.org/records/20056072)，按单个文件元数据确认 [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/)。官方 validation 的 004845、003271、000984 均有 `phone_ringing` 标注且场景描述明确为手机闹钟。官方 train 的 001510 描述了开窗后在房内摇小铃，有 `bell_ringing` 区间。这里的 `split` 指下载来源，声境使用方式统一为 `role=holdout`。
- [FSD50K](https://zenodo.org/records/4060432) 的 Doorbell 类在本地已收集 107 条开发和 37 条评估录音，本轮不重复使用。原库中称为 bell、alarm 或 ding 的事件不能直接当作门铃。已有 Wikimedia Commons 门铃素材同样不重复计入。
- [OtoLogic 的机械式 Tone04](https://otologic.jp/free/se/doorbell01.html) 有 National 实机、近距与远距说明，公开下载链接此次返回 403，未纳入。若后续可按[该站许可](https://otologic.jp/free/license.html)取得，应按 CC BY 4.0 标明 OtoLogic、作品来源、许可及所做转换，并作为同一台设备的距离对照。该页其他多组音色明确用拟音或合成器制作，不可一并当作实机录音。[另一份家庭录音](https://huggingface.co/datasets/maxF6YsK/ambient_sounds)虽有机械门铃标注，本次未查到明确许可，未下载。

历史筛查结合旧清单、ESC-50 与 FSD50K 元数据以及本机下载记录，按已知的 Freesound 声音编号、上传者编号、归一化公开别名、源文件摘要逐项排重。RealDESED 的 4 个作者均有唯一标记，和本机 651 条历史录音的已知作者无重合，其中 24 条历史录音没有唯一作者记录。只在本机核验，输出仅有计数。跨平台别名、转录、相同硬件、相同旋律及上游预训练数据仍可能重叠。

另用相同转换方法检查旧音频，含本机散文件和 ESC-50、FSL、York 压缩包中的 WAV。6,033 段可解码音频合计 5,983 个不同的 PCM 摘要，新清单没有完全相同项。87 段因时长、格式或解码条件未纳入此项比较。此结果只能排除已核范围内的完全相同音频，不能排除剪辑或重编码。

## 时间与文件约定

- 原件位于 `<root>/rc12/raw/`，文件名为清单编号加 `.ogg` 或 `.wav`。识别输入位于 `<root>/<file>`，即 `rc12/16k/<id>.wav`。文件保留全部时长，声道取均值，重采样至 16 kHz 单声道、16 位小端 PCM。无自动增益、裁切、降噪和补静音。
- `intervals_ms` 是官方事件区间，四舍五入至毫秒。空数组表示没有区间依据。`onsets_ms` 仅包含 808367 的四次作者标注起点。两者都以文件开头为零。
- `activity_ms` 是混音用的粗略范围，取首尾超过全片峰值功率 −24 dB 的 20 毫秒完整帧，结束时刻不包含在内。它可能包含背景声，不能据此报告精确延迟。没有可靠事件时间时仅做整段统计。
- `sha256` 校验下载原件，`pcm_sha256` 校验裸 PCM，`wav_sha256` 校验输出文件。清单按 UTF-8 与 LF 计算的 SHA-256 为 `d1b85ee8f170428a40c3c34e6854b974ee5618796e4e37003708b905f9f8feb4`。

## 复现

从仓库根目录启动。转换时使用 NumPy 2.2.6、SciPy 1.16.3、SoundFile 0.13.1 和 libsndfile 1.2.2。SoundFile 为额外依赖。单元测试仅使用标准库。将路径替换成仓库外的本机音频根目录。

```powershell
python -B -m unittest evaluation.test_rc12_data
python -B -m evaluation.rc12_data "../数据集资料/audio-downloads" --fetch
python -B -m evaluation.rc12_data "../数据集资料/audio-downloads"
```

只有显式指定 `--fetch` 才下载缺少的原件。下载器拒绝跳转和不匹配的内容。RealDESED 只读目标成员的字节区间，服务端不支持精确 Range 响应时立即停止。已有文件校验不通过会报错，不覆盖旧文件。默认离线复核，可从已验证的本地原件补建缺失的 WAV。若有三份官方原始标注表，可在上述命令后追加 `--audit-creators train/annotations_raw.csv validation/annotations_raw.csv test/annotations_raw.csv` 复核 RealDESED 创作者分组。

有完整本机历史库时可另加 `--audit-pcm`，按同一解码规范比对库内的 WAV、Ogg、OGV、MP3 和 `ESC-50-33c8ce9.zip`、`fsl-domestic.zip`、`york-knocking.zip` 内的 WAV。扫描排除 `rc12/` 本身，跳过超过 32 MB 的单个文件。结果随本机历史库内容变化，只输出计数。

本批不参与训练、阈值选择或家庭注册。若据此调整模型或策略，应将本批转作回归检查，下一轮独立结论另用新留出集。
