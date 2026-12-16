# RC15 门铃与相似提示音的独立性

[冻结清单](../evaluation/rc15_sources.json)包括 55 份不同录音，逐条取整到毫秒后共 836.801 秒。**没有新增能确认实机录制条件且作者独立的主门铃**，`door` 组为空，无法据此估计陌生家庭的门铃召回率。另有 1 份新作者弱证据门铃、9 份旧作者门铃场景、2 份入门代理和 43 份干扰。采集与筛选时未运行声境识别。

## 各组怎样统计

| 分组 | 录音数 | 可说明的情况 |
| --- | ---: | --- |
| `door_weak` | 1 | 上传者说明为取自门铃的一次 C 音敲击。缺少录制设备、住宅、触发方式等信息 |
| `same_creator` | 9 | 历史库已出现相同录制者的其他声音。这批有响铃区间和与门或门厅相关的说明，有些需要从场景推断 |
| `entry` | 1 | 新作者的门口对讲蜂鸣音，作为入门代理 |
| `same_entry` | 1 | 已知作者回家开门时响铃，无法确认由访客按铃触发 |
| `home_phone` | 5 | 新录制者的来电或通知声，伴随门、微波炉、餐具等活动 |
| `phone`、`appliance` | 9、8 | 座机、电子提示、振动，以及微波炉、烤箱、洗碗机、烤面包机和冷柜等家电声 |
| `bell`、`transport`、`lock` | 9、8、4 | 桌铃、收银机、风铃、电子蜂鸣，电车、车站与电梯，门锁、门卡与保险箱 |

前四组程序标签是 `doorbell`，应分别列出原始命中数和分母。后三行程序标签为 `control`，只用于检查误报。本批没有闹钟正例。含通知声、电子音效等干扰，不能把所有条目视为真实家庭现场录音。重复按铃、同一段中的多个区间以及加噪版本不增加独立样本数。

## 录音来源、署名和许可

40 份 [Freesound](https://freesound.org/) 公开 Ogg 预览来自不同上传账号。门铃和入门代理依据原始页面，干扰项依据 [Openverse](https://openverse.org/) 的作品信息与标签。保留下面两条需署名的作品及一条作者另有署名意愿的作品。其余 37 条为 [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/)。未逐条人工听审。

| 上传者和作品 | 许可 |
| --- | --- |
| Robo9418 · [Doorbell Chime in the key of C](https://freesound.org/people/Robo9418/sounds/726858/) | [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) |
| KVV_Audio · [COMTelph-LANDLINE PHONE_Ringing Long 01_KVV AUDIO_VEF TA 68](https://freesound.org/people/KVV_Audio/sounds/735654/) | [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)，另见[许可索引](https://openverse.org/audio/9caa9146-d12c-47e4-b983-22459107f8fe) |
| Julio César Martín Rodríguez（afectos.de.sonido）· [TELEFONILLO BEEP DOOR PHONE.wav](https://freesound.org/people/afectos.de.sonido/sounds/582031/) | [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/) |

15 份住宅录音来自 Florian Schmid、Paul Primus、Alexander Fichtinger、Tara Jadidi、Tobias Morocutti 和 Gerhard Widmer 发布的 [RealDESED](https://zenodo.org/records/20056072)。只取单文件元数据标为 CC0 的原件，使用该库 [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) 事件标注，筛选后将秒四舍五入到毫秒。`split` 指上游存储分区，所有样本在声境中均为留出回放。

- `same_creator` 中 003149、005289、005670 的录制者明确提到门铃，前两条还含来电。004309 描述他人在门外按铃。003125、003407、003551、003656、004439 根据响铃、门厅、走向门口或开门等场景推断，其中 003551 的文字说明尤其简略。上游 `bell_ringing` 还涵盖其他铃声，不能核实每台设备或排除播放音效。
- `same_entry` 的 003076 为开门时铃响。上述两组共 12 个 `bell_ringing` 区间。`home_phone` 有 7 个 `phone_ringing` 区间，仅用于来电或提示音干扰。另有 004765 的录制说明提到门铃，原始和汇总标注都没有响铃区间，已排除。

[TAU 声音事件与语音隐私数据](https://zenodo.org/records/10378145)的门铃源自已用的 FSD50K，未重复取样。BigSoundBank 和 SoundBible 有既往来源重合。[BBC](https://sound-effects.bbcrewind.co.uk/licensing) 与 [SoundGator](https://www.soundgator.com/content/license/) 对计算机分析或 AI 产品有使用限制，未采集。未能取得可核验的 [Wikimedia Timbres](https://commons.wikimedia.org/wiki/File:Timbres.ogg) 和 [OtoLogic](https://otologic.jp/free/se/doorbell01.html) 录音，不列入清单。

## 排重范围

1. 沿用 [RC14](rc14-data.md) 的历史索引并补入该轮样本，对比 2,906 个候选编号、372 个上传者编号与 1,832 个归一化别名。历史录音目录和 ESC-50、FSL、York 归档中有 6,289 条可按本批规范转换，共 6,129 个不同的 PCM 摘要，另 35 条超出时长、格式或解码范围。核对本批原件、16 kHz PCM 和 WAV 的 SHA-256，未发现完全相同的历史内容。
2. 对 677 条历史 RealDESED 录音核验作者，24 条缺少唯一作者标记。15 条新录音均有唯一且互异的作者标记。其中 5 条来电或通知声与历史已知作者无重合，另外 10 条各与一份旧录音同作者。原有的 10 份录音均无 `bell_ringing` 目标或区间，文字说明中也未出现 bell 或 buzz，部分录音有电话铃。10 对新旧文件降采样至 4 kHz 后按较短录音全长滑动比对，绝对相关最大约 0.113。作者标识只在本机核验。
3. 近重复筛查按 [RC13](rc13-data.md) 的高能片段和局部波形相关方法复查，比较了 6,261 段历史素材，跳过 63 段过短、过长或无法处理的素材。弱证据候选 TalktomeGoose10 的 [doorbell，762968](https://freesound.org/s/762968/)（[CC BY-NC 4.0](https://creativecommons.org/licenses/by-nc/4.0/)）与旧录音 003223 的局部绝对相关约 0.998，整段约 0.848，保守排除。cumesoftware 的 [genchime.wav，54542](https://freesound.org/s/54542/)（[CC BY 3.0](https://creativecommons.org/licenses/by/3.0/)）是用途含糊的生成提示音，同样未纳入。两份候选均单放在本机 `rc15/rejected/`，下载器不会取用。干扰 [447307](https://freesound.org/s/447307/) 与旧来电 186255 共享约 780 Hz 的音高，局部相关约 0.938，但音序不同，16 kHz 下整段相关约 0.538，保留为电话干扰。

这类筛查不能排除跨平台别名、重编码、剪辑、同机型或同旋律，以及与上游模型预训练集的重合。若用本批结果调整识别策略，后续应当转为回归检查。

## 复现

从仓库根目录运行，转换环境同 [RC12](rc12-data.md)。第一条为离线单元测试，第二条仅在本机缺少原件时使用，第三条默认离线校验。仅作内部非商业回放，音频与混音均不进入仓库、安装包、训练或个人注册。

```powershell
python -B -m unittest evaluation.test_rc15_data
python -B -m evaluation.rc15_data "../数据集资料/audio-downloads" --fetch
python -B -m evaluation.rc15_data "../数据集资料/audio-downloads"
```

具备三个分区的原始标注表时，可在最后一项命令后加 `--audit-creators train/annotations_raw.csv validation/annotations_raw.csv test/annotations_raw.csv`。此复核还需历史库。下载沿用 RC12 的固定 URL、长度和摘要校验，RealDESED 要求源站精确返回指定 ZIP 分片。内容变化或现有文件校验失败时停止，不覆盖文件。

原件为 `rc15/raw/`，完整转换结果为 `rc15/16k/`。声道取均值、重采样为 16 kHz、量化为 16 位单声道 PCM。清单按 UTF-8、LF 计算的 SHA-256 为 `cd05d7da9a877b07f623e2199d78f74517f9ab00ea41d634b3bd08a35104bf6a`。

将 `evaluation` 加入模块搜索路径调用 `rc15_data.manifest()` 和 `rc15_data.challenge(downloads)`。按 [RC12 混音方法](../evaluation/residence_noise.py)使用两段 DEMAND 背景，原声、10 dB 和 0 dB 共 165 条回放。各版本均头尾补 1 秒，比较事件区间时须统一加 1,000 毫秒。`intervals_ms` 相对原件起点，仅 RealDESED 有效，须区分 `event` 字段。其他条目用 `activity_ms` 估计混音功率范围，取功率超过峰值 −24 dB 的首尾完整 20 毫秒帧，不据此推算时延。
