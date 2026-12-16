# RC13 新来源门铃与相似提示音

本批在运行声境识别前冻结于 2026 年 12 月 16 日。[清单](../evaluation/rc13_sources.json)列出 29 个不同的 Freesound 上传账号和 29 份录音，逐条时长四舍五入到毫秒后合计 299.601 秒。仅供非商业内部评测，不进入训练、阈值选择、个人注册、安装包或公开音频。若看过回放结果后又据此改模型，请将这批转为回归检查。

## 分开读结果

| 分组 | 原录音 | 统计含义 |
| --- | ---: | --- |
| `door` | 5 | 有具体设备、场所或按铃方式描述的门铃。每条占 20 个百分点，优先写命中条数 |
| `door_weak` | 3 | 只有标题、标签、门铃音效说明等，录制条件不足，不合并到主门铃 |
| `pull` | 1 | 机械弹簧拉铃，是否用作入户门铃未核清 |
| `entry` | 2 | 开门提示音、输入门锁密码时的提示，均按入门代理单列 |
| `oven`、`call` | 3、3 | 微波炉操作或结束提示音、电话铃声 |
| `small_bell`、`transport` | 5、4 | 手铃、自行车铃、乐器等和车辆、电梯等提示声 |
| `metal`、`school` | 2、1 | 金属与餐具撞击、学校提示音 |

后三行的干扰项合计 18 条，检查是否误提醒。开门代理和拉铃的程序标签用 `doorbell` 方便回放，但不得归入主门铃。这里没有闹钟，也没有足够证据证明相同型号、相同乐曲或同一场地完全不重合。各段只统计整段的第一条提醒，不能据此推算时延或每小时误报。

## 证据与许可

来源为 [Freesound](https://freesound.org/) 的公开 Ogg 预览，结合 [Openverse](https://openverse.org/) 与 [Meranti 收录的 Freesound 说明表](https://huggingface.co/datasets/Meranti/CLAP_freesound/blob/main/freesound_meta.csv)交叉核查。说明表本地 SHA-256 为 `caed63facbd619769947d85b1da22bfcfbbba9b099a9c888282a1d1d0659a45b`。标签依赖原作者上传说明与公开索引，未逐条人工听审。所有转换均为声道取均值、重采样至 16 kHz 和 16 位 PCM 量化，保留完整时长。带噪版本只在内存生成。

以下列出须署名的 7 条。公开署名及源地址、原件与转换校验值也逐条保存在清单内。

| 作品与公开署名 | 许可 | 依据 |
| --- | --- | --- |
| [Door Bell](https://freesound.org/s/463334/) · CarolJ98 | [CC BY 3.0](https://creativecommons.org/licenses/by/3.0/) | 公寓门铃 |
| [Doorbell_0018.aiff](https://freesound.org/people/emmatronic/sounds/202592/) · emmatronic | [CC BY-NC 3.0](https://creativecommons.org/licenses/by-nc/3.0/) | 自家电子门铃播放旋律 |
| [Westminster Doorbell Melody 2.wav](https://freesound.org/people/GameBoy/sounds/417016/) · GameBoy | [CC BY-NC 4.0](https://creativecommons.org/licenses/by-nc/4.0/) | 作者注明来自访客门铃系统，是否在住宅录制未知 |
| [Bell.wav](https://freesound.org/s/445725/) · ayubwaguma | [CC BY-NC 4.0](https://creativecommons.org/licenses/by-nc/4.0/) | 屋外录制的门铃。旧索引标 3.0，[Openverse](https://openverse.org/audio/7a9e3803-0252-4b3a-9bbb-dc03a012d720) 标 4.0，按较新索引记录，仅限内部非商业评测 |
| [doorbell.wav](https://freesound.org/people/ErickBloem_200250/sounds/542806/) · ErickBloem_200250 | [CC BY-NC 3.0](https://creativecommons.org/licenses/by-nc/3.0/) | 不同按铃次数与节奏，按一条录音计 |
| [Timbre.wav](https://freesound.org/s/187941/) · barcelonetasonora | [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) | 含门铃与现场录音标签，归入弱证据 |
| [Veloklingel001.mp3](https://freesound.org/s/89946/) · mwirth | [CC BY 3.0](https://creativecommons.org/licenses/by/3.0/) | 自行车铃对照 |

其余 22 条均为 [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/)。例如[机械拉铃](https://freesound.org/s/873304/)单列。已排除旧上传者的[剧场机械扭铃](https://freesound.org/people/Dionysuspsi/sounds/464230/)，也未把其同一设备的另一次录制视作新的独立来源。

## 排重和复现

选取时在本机对历史清单、FSD50K 已用子集、ESC-50、旧下载目录和 RC12 两批记录核对。比对范围包括 2,850 个历史候选编号、316 个上传者编号、1,776 个归一化别名及现有文件摘要。再与 RC12 归一化审计的 5,983 个不同 PCM 摘要和 RC12 新增的 35 个 PCM 摘要比对，本批无完全相同项。未覆盖历史上无法解码、过长或缺少来源的内容。此检查无法证明跨账号、重编码、剪辑和上游模型预训练集都无重叠。

最初筛出 32 条。最终冻结前，用补齐历史别名和旧目录编号后的索引复查，并对 6,066 段旧素材进行近重复筛查。在每份候选降采样至 4 kHz 后选最多三个互不重叠的高能量 512 毫秒片段，以时频相似度筛选历史素材，再用波形归一化互相关比对。局部音高相似也会产生较大相关值，不能单独作为判定依据。这个过程不调用声境识别模型，未按模型输出选取录音。

最终排除 3 条。微波炉声 422816 在旧训练目录有同编号 WAV，整段重编码后相关约 0.999。老式门铃音效 569560 与历史录音 440870 的两个局部片段相关超过 0.97，还与历史门铃 569557 的公开作者相同。另一条微波炉声 515152 与旧录音 515154 的作者相同。纯音干扰 700980、345067 也有局部高相关，但与这些局部最相近素材的整段相关分别仅约 0.12、0.28，无已知编号和作者重合，保留作为干扰。

在仓库根目录运行。环境与 [RC12](rc12-data.md) 相同。下列第一条会下载包含非商业许可的缺失预览，第二条只读取本机。原件放在音频根目录下的 `rc13/raw`，回放输入放在 `rc13/16k`。下载器沿用 RC12 的预览大小、摘要及禁止跳转检查。文件缺失或内容不符时终止，不自动更换样本。

```powershell
python -B -m evaluation.rc13_data "../数据集资料/audio-downloads" --fetch
python -B -m evaluation.rc13_data "../数据集资料/audio-downloads"
```

清单锁为 `9ad26caa12dc09ec9358386ee3de838443a21cffa644b035e0dbff1eb32d4a6a`，按 UTF-8、LF 计算。使用 `evaluation` 作为模块搜索路径时，`rc13_data.challenge(downloads)` 复用 [RC12 混音](../evaluation/residence_noise.py)和两份 DEMAND 背景。各版本头尾各补 1 秒，原录音、10 dB 和 0 dB 三种条件共 87 条回放，原录音数仍为 29。噪声功率参考范围 `activity_ms` 用 20 毫秒帧功率超过全片峰值功率 −24 dB 的首尾完整帧估算，可能包含其他背景。没有可信事件区间，`intervals_ms` 与 `onsets_ms` 均留空。
