# RC15 训练用逐帧教师分数

[提取脚本](../evaluation/teacher15.py)在本地运行四个冻结的声音事件检测模型，为同一段原声提供门铃、电话、闹钟等类别的逐帧分数。教师能看到完整的 10 秒片段，训练时可从中学习。教师分数不能用来衡量实时提醒延迟，手机端也无需携带这些教师权重。

## 数据范围

仅沿用 [RC12 训练清单](../evaluation/train_residence.py)返回的 708 份原声，逐份核对 `split=train`、路径和 SHA-256。包括 468 份早期训练录音及 240 份 Home32 开发录音。后者含 RC12 已转入训练的 114 份历史留出录音。当前评测录音、家庭档案和私人录音均不进入提取流程。四个教师用同一批录音，不能将它们当作四倍样本。

原声沿用项目的单声道混合、多相重采样及限幅，合计 158,526,758 个 16 kHz 样本。每条录音从零开始切分为互不重叠的 10 秒片段，末段右侧补零，共 1,385 段。参考[官方推理流程](https://github.com/fschmid56/PretrainedSED/blob/1aa47e482f7e89904cba2338999345025d8b4e36/inference.py)运行各自的频谱变换和强标注分类头，对每个输出单独取 sigmoid，保留阈值和中值滤波前的分数。ATST-F 逐段计算分贝参考值，避免同批音频相互影响。

## 如何读取

每个教师各有 39,992 个时间步。第 `i` 行覆盖原声的 `[i × 250, (i + 1) × 250)` 毫秒。原始步长 40 毫秒，跨越边界的帧按与目标时间段重叠的样本数分配权重。末行只计入实际录音长度。对齐手机端训练输入时，需另行考虑输入窗口、前置静音以及变速。

缓存位于 `tmp/rc15-teacher/<模型名>/<录音 ID>.npz`，用 `np.load(path, allow_pickle=False)` 读取。

| 字段 | 内容 |
| --- | --- |
| `n_samples` | 16 kHz 原声样本数，时间步数 T 为该值除以 4,000 后向上取整 |
| `p` | float32，T × 447，每列是一类声音的分数，列间无需相加为 1 |
| `classes` | [官方类别顺序](https://github.com/fschmid56/PretrainedSED/blob/1aa47e482f7e89904cba2338999345025d8b4e36/data_util/audioset_classes.py)，按零起始下标，Doorbell 135、Ding-dong 127、Ding 126、Chime 81、Alarm clock 7、Telephone bell ringing 379、Knock 228 |
| `e` | float16，T × D，强标注分类头之前的表征按同样的时长加权。frame_mn06 的 D 为 576，frame_mn10 为 960，BEATs 和 ATST-F 均为 768 |
| `audio_sha256`、`weights_sha256` | 各自的输入原件和模型权重摘要 |

## 本地复现

从项目根目录执行。使用 Python 3.12、项目的音频评估依赖、PyTorch 和 torchaudio 2.8.0、torchvision 0.23.0、einops 0.8.1。运行环境可直接安装这些包，也可将 CPU 版放在 `tmp/rc15/ptcpu`、CUDA 版放在 `tmp/rc15/torch`、共享依赖放在 `tmp/rc15/ptdeps`。模型代码固定在[官方仓库的指定提交](https://github.com/fschmid56/PretrainedSED/tree/1aa47e482f7e89904cba2338999345025d8b4e36)。权重来自[官方 v0.0.1 发布页](https://github.com/fschmid56/PretrainedSED/releases/tag/v0.0.1)，文件名以 `_strong_1.pt` 结尾。

首次准备模型时执行以下 PowerShell 命令。若已准备完毕，可直接进入提取步骤。

```powershell
$dir = 'tmp/rc15-teacher'
git clone https://github.com/fschmid56/PretrainedSED.git "$dir/PretrainedSED"
git -C "$dir/PretrainedSED" checkout --detach 1aa47e482f7e89904cba2338999345025d8b4e36
foreach ($name in 'frame_mn06', 'frame_mn10', 'BEATs', 'ATST-F') {
    $file = $name + '_strong_1.pt'
    curl.exe -fLS --retry 3 -o "$dir/$file" "https://github.com/fschmid56/PretrainedSED/releases/download/v0.0.1/$file"
}
```

脚本在加载前验证模型代码版本和权重 SHA-256，使用官方的 `weights_only=True` 加载器。默认读取 `../数据集资料/audio-downloads`，可通过 `--downloads` 指定本地训练原件目录。提取阶段无需联网。

```powershell
$env:OPENBLAS_NUM_THREADS = '1'
.venv/Scripts/python.exe -B evaluation/teacher15.py --device cpu --threads 8 frame_mn06 frame_mn10 ATST-F
.venv/Scripts/python.exe -B evaluation/teacher15.py --device cuda --threads 2 BEATs
.venv/Scripts/python.exe -B evaluation/teacher15.py --check frame_mn06 frame_mn10 ATST-F BEATs
```

只有 CPU 时，可将第二条提取命令的 `--device cuda` 改为 `--device cpu`。不同硬件或批大小可造成浮点末位差异。最后一条命令重新核对输入摘要、原声长度、权重标识、类别顺序、输出维度及取值范围，无需重新运行模型。

## 本次复核

四个模型的 2,832 份缓存均通过上述检查。另取训练录音 `110165` 与 `realdesed-000261`，分别覆盖短段补零和跨多个 10 秒切分点的情况。使用相同的 16 kHz 波形，在 CPU 上按官方流程逐段推理，并用独立的累计求和方法将结果汇总到 250 毫秒。对这两份录音的全部类别和时间步，三套 CPU 批量结果与逐段结果的最大绝对差小于 0.000001，BEATs 的 CUDA 批量结果与 CPU 逐段结果的最大绝对差小于 0.000034。这项检查仅验证提取与时间对齐的一致性。

## 冻结表征能否更好地区分门铃

在 Home32 的 240 份原声中，按整段最高分排序，四个教师的平均分在前 100 条找到 71 条门铃。用它们的冻结表征训练逻辑回归后，前 100 条找到 **87 条**。单个 BEATs 的表征已能找到 85 条，四模型融合只多找到 2 条。结果支持继续研究教师表征在离线训练中的用途。端上能否在有限的历史窗口内获得同等收益，仍需单独回放验证。

| 教师 | 平均精度 AP，直接分数 → 表征分类 | 前 100 条中的门铃数 | 100 条门铃中峰值帧与标注相交数 |
| --- | ---: | ---: | ---: |
| frame_mn06 | 0.76509 → 0.83154 | 67 → 78 | 92 → 98 |
| frame_mn10 | 0.77110 → 0.89133 | 64 → 79 | 88 → 96 |
| BEATs | 0.79494 → 0.92111 | 65 → 85 | 92 → 91 |
| ATST-F | 0.79313 → 0.91590 | 67 → 84 | 90 → 96 |
| 四模型融合 | 0.80805 → 0.93184 | 71 → 87 | 95 → 99 |

[四折对照脚本](../evaluation/teacher15_features.py)沿用 708 份训练录音的创作者分组和折号。每次在其他三折训练逻辑回归，在留出的一折对 Home32 原声逐帧打分。四折分别有 48、50、73、69 条 Home32 录音，其中门铃 22、24、29、25 条。汇总四折预测后统一排序，AP 取每个真实门铃所在排名的累计精度的平均值。峰值帧相交数另行统计所有 100 条真实门铃，不设触发阈值。该对照只涉及开发集原声，不能估计新家庭中的正确提醒率、延迟或误报频率。

- **直接分数**取 Doorbell 与 Ding-dong 两列较大者。融合时先逐列取四个教师的平均分，再取较大者。
- **训练帧**来自训练折。对标注了时段的门铃，在标注内选教师分数最高的一帧及其前后各一帧，仅保留与标注区间相交的帧。对仅有整段标签的门铃，在整段内按相同方式选正例。其他声音和距门铃标注区间至少 750 毫秒的背景作负例，选干扰峰附近及均匀抽取的四帧，去掉重复帧。对待评分录音使用全部帧，不依据标注选择待评分片段。
- **表征分类**对各教师的逐帧向量做 L2 归一化。融合时拼接四组向量后除以 2。逻辑回归对正负两类各赋一半权重，同类内各录音等权，L2 正则系数固定为 0.0001。没有用留出折调节分类阈值。

```powershell
$env:OPENBLAS_NUM_THREADS = '2'
.venv/Scripts/python.exe -B evaluation/teacher15_features.py
```

## 只听过去 3 秒时，门铃排序有何变化

[滑窗实验](../evaluation/teacher15_causal.py)只使用 Home32 的 240 份训练原声，按原创作者分组做四折验证。两个 MobileNet 的平均得分在 10 秒离线条件下从前 100 条里找到 84 条门铃，限制为过去 3 秒后找到 **81 条**。这里的训练范围、步长和融合方法与上节不同，表内两列可直接对照。

| 冻结表征与逻辑回归 | 10 秒离线，AP / 前 100 命中 | 过去 3 秒，AP / 前 100 命中 |
| --- | ---: | ---: |
| frame_mn06 | 0.88252 / 80 | 0.83872 / 77 |
| frame_mn10 | 0.88337 / 79 | 0.85690 / 77 |
| 两路逐时刻平均 | 0.91107 / 84 | 0.87587 / 81 |

从每份录音的第 500 毫秒开始，每隔 500 毫秒判断一次，共 11,051 个时刻。滑窗先按原采样率截取最近 3 秒，再独立重采样，保证当前窗口看不到下一时刻的样本。开头不足 3 秒时左侧补零，末尾不足半秒时不额外打分。取末 1 秒的 25 帧均值。离线对照用前述 10 秒教师缓存，在相同时间点汇总末 1 秒的分数和表征，起始半秒只计已覆盖的部分。离线教师的输出可能包含后续声音。

两种条件均按上节方法选训练帧，以末 1 秒与标注区间是否相交来判断正例范围。两路模型分别拟合逻辑回归，逐时刻平均两路的原始分类分数，再取每份录音的最高分。3 秒滑窗下，两个模型各自前 100 条里有 70 条相同的门铃，各自另有 7 条独有门铃，共同遗漏 16 条。平均得分排入前 100 的 81 条门铃，其峰值对应的末 1 秒都与标注相交。

**限制**　滑窗中的每次判断只用已收到的声音，最终排名仍需看到整段录音。前 100 条还包含 19 条非门铃，不能把排名当作手机触发策略。窗口长度、输入边界和可用上下文同时改变，这项对照无法分离各自的影响，也没有测量手机功耗、吞吐量或提醒延迟。

在生成两个 MobileNet 的缓存后运行。以下命令使用 CUDA 并关闭 TF32，也可选择 `--device cpu`。

```powershell
$env:OPENBLAS_NUM_THREADS = '1'
.venv/Scripts/python.exe -B evaluation/teacher15_causal.py --device cuda
```
