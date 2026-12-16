# 声境 2.1 RC13 的端侧识别

## 为什么要保留两条路径

旧版擅长匹配已经听过的音色。陌生门铃可能先被归入电话、音乐、蜂鸣器，后续再叠加同一模型的输出，很难发现共同遗漏。RC13 让一条支路直接读频谱，另一条支路利用已部署的 YAMNet。两路都对门铃、闹钟、敲门输出三个分值，分值没有校准成概率。

参考了 [DCASE 2024 Task 4 的异构标注与多模型方法](https://dcase.community/challenge2024/task-sound-event-detection-with-heterogeneous-training-dataset-and-potentially-missing-labels-results) 和[分频带增益控制研究](https://arxiv.org/abs/1607.05666)。复用的是方法思路。新网络的训练、特征和端侧计算由本项目实现。

- [独立分支](../agent/engine/src/main/java/org/shengjing/core/PulseBands.java)复用原有 50 毫秒频谱计算。32 个频带各自跟踪背景强弱，结合音高升降、频谱相似度、峰值集中程度和能量变化。比较跨度为 50、200、500、800、1,250 毫秒，五块合成一个 154 维输入。推理时不读通用模型分数。
- [迁移分支](../agent/engine/src/main/java/org/shengjing/core/DuplexBell.java)使用已有的 1,024 维音色和 32 个类别分数。两路分别学习因果时延网络。每 250 毫秒更新一次，先从当前帧、前一帧、前两帧学习局部变化，再从当前、之前第三和第六帧的局部特征学习更长的变化。没有等待未来帧。网络输入与内部状态留在本机内存。原有监听中断、暂停和重置路径会清空连续证据。
- [融合与等候](../agent/engine/src/main/java/org/shengjing/core/RingAdvisor.java)保留已有明确判断。正常识别没有结论且通过原冷却检查时，比较门铃和两类竞争声音的分值差距。门铃提示音、蜂鸣器、旋律采用不同的竞争声检查。等候补充判断只能在有效的等候任务里申请提醒，个人闹钟及明确闹钟保持优先。用户没有开启增强和多窗口识别或端侧嵌入不可用时，沿用原退路。
- [可疑双击](../agent/engine/src/main/java/org/shengjing/core/DeferredKnock.java)只有在检测到实际双击、背景复杂、敲门分数很低且两路同时不支持时才暂缓。最多看两帧且不超过 500 毫秒，仍不支持则丢弃。换任务、间隔异常、明确铃声或其他强证据都会清除暂存。这个操作可能延迟或漏掉轻敲。

两路没有额外录音权限或云端调用。训练期共享标签和联合损失，错误可能相关。两路都否定也不能证明声音没有发生。

## 训练边界

[训练清单](../evaluation/train_residence.py)含 708 条源录音。先前 Home32 的两个分组现在都用于开发，不能再作外部盲测。原有的作者分组、文件摘要和四折分配保持一致。每条录音的所有视图跟随同一折。Home33、历史回归集、RC12 新增录音、RC13 挑战组和用户档案均不参加网络训练。

共 6,948 个训练条件、421,264 个时刻。每段住宅录音取 8 种条件，旧敲击取 5 种，其余取 12 种。包含干声、不同信噪比、变速、时间偏移、模拟远距低通与混响。这些变化不增加独立声源数量。时标标注限制正例搜索区间，只有片段级标注时，在片段里找有证据的时刻。用干声时刻、类别线索及网络自身分值选择正例，随训练逐步降低提示的影响。在非目标片段与同一住宅的门铃区间外，惩罚最易误判的候选。

[训练器](../evaluation/train_duplex.py)分别计算单路和融合损失，AdamW 优化 26 轮。最终一份全量模型用于手机。另训四份，逐折替换新旧对应权重，评测训练来源之外的预测。开发折用于选择轮次、融合系数和保护条件，历史与 Home33 也用于诊断，均不能证明陌生家庭中的准确率。对照报告单独列出最后打开的挑战组。

## 本地复算

在仓库根目录使用音频评测环境和 TensorFlow 2.20。按 [RC12](rc12-bell.md) 准备公开音频、固定版 YAMNet、room_audio 和 temporal_audio 缓存。另见 [RC13 新音源](rc13-data.md)。以下命令只写临时目录。不同 CPU 或 TensorFlow 内核可能有舍入差异，固定部署权重随源码保存。

```powershell
$env:OPENBLAS_NUM_THREADS = '1'
$env:OMP_NUM_THREADS = '2'
$env:TF_NUM_INTRAOP_THREADS = '6'
$env:TF_NUM_INTEROP_THREADS = '1'
$dest = 'tmp/duplex'
python evaluation/duplex_audio.py $downloads $model $room_cache "$dest/cache"
python evaluation/rc13_check.py $downloads $model $dest legacy $room_cache $home_cache
foreach ($fold in @(0,1,2,3,-1)) {
    python evaluation/train_duplex.py "$dest/cache" "$dest/models" --fold $fold
    $dir = if ($fold -lt 0) { $dest } else { "$dest/fold$fold" }
    python evaluation/export_duplex.py "$dest/models/fit${fold}_26.npz" "$dir/DuplexWeights.java"
}
python -m unittest discover -s evaluation -p 'test_rc13*.py'
python evaluation/rc13_check.py $downloads $model $dest check "$dest/results.json" --novel
```

回放的全量权重使用仓库内的 DuplexWeights.java。先与临时目录中全量导出做文本比较，再解读结果。数值测试用合成信号检查 Python 与 Java 的特征、量化和分值差异，测试相同信号在序列重置后恢复一致，并检验截断未来输入不改变此前的输出。
