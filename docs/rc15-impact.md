# RC15 弱双击复核单项对照

**本页只比较 RC14 和单独接入 [Impact15](../agent/engine/src/main/java/org/shengjing/core/Impact15.java) 的 RC14。** 两侧的权重、门铃和闹钟识别分支、事件策略相同。表中的变化只反映这项复核，不代表其他 RC15 改动合并后的效果。

普通模式下，Home32 有 27 个门铃条件先报了敲门。其中 22 个首报时间落在标注起点至结束后 2 秒的范围之外。把这些敲击直接改报为门铃容易造成迟报。复核只撤销证据不足的双击，允许后续门铃按原流程触发。

## 单项回放

沿用 [RC14 基线](../evaluation/rc14-results.json) 的 6,274 个开发和历史条件及 5 段连续背景。两种模式独立回放，同一条件的采样、时间轴和模型输入相同。逐组核对基线动作摘要，按[原有口径](../evaluation/rc13_check.py)统计首个非更新请求和标注区间。普通和持续等候是同一份声音的两种运行方式。表中部分行使用同一批录音，分母不能相加。

| 条件与指标 | 条件数 | 普通模式 | 持续等候 |
| --- | ---: | ---: | ---: |
| Home32 门铃首报为敲门 | 300 | 27 → 19 | 25 → 18 |
| Home32 门铃准时首报 | 300 | 136 → 137 | 145 → 146 |
| Home32 门铃录音中迟于区间或落在区间之间的请求 | 300 | 29 → 22 | 27 → 21 |
| Home32 干扰声有提醒 | 327 | 72 → 63 | 73 → 64 |
| Home32 干扰声请求次数 | 327 | 80 → 68 | 81 → 69 |
| Home32 闹钟准时首报 | 93 | 12 → 12 | 12 → 12 |
| 历史敲门首报正确 | 1,821 | 1,650 → 1,650 | 1,650 → 1,650 |
| 历史干扰声有提醒 | 2,231 | 126 → 123 | 129 → 126 |
| 历史门铃首报正确 | 522 | 321 → 321 | 324 → 324 |
| 历史闹钟首报正确 | 305 | 215 → 215 | 215 → 215 |
| 既有住宅敲门准时首报 | 77 | 68 → 68 | 68 → 68 |
| Home33 原声干扰声有提醒 | 73 | 16 → 15 | 16 → 15 |

普通模式减少的 8 次门铃错报敲门中，1 次在原敲门候选后 500 毫秒由原门铃识别分支准时发出门铃请求，另外 7 个条件没有再发出请求。原声、10 dB、0 dB 各 100 个门铃条件，准时首报分别从 52、48、36 变为 52、49、36。另有一个条件仍先报敲门，时间从第 6 秒变为第 19.25 秒，两次都超出了标注区间和容差。

历史敲门、门铃、闹钟以及既有住宅 77 个敲门条件在两种模式下的动作序列均逐条一致。全组普通模式共 37 个条件的动作序列有变化，持续等候 36 个。两种模式都没有任何条件增加请求次数。5 段连续背景均无请求。Home32 同时核对了跳过整窗全零输入的处理，动作序列与常规回放一致。

Home32 按创作者四折替换对应模型，两侧都关闭用过部分 Home32 数据的旧敲门上下文过滤及依赖它的延迟复核。没有新增训练或拟合权重。开发折和历史回归参与了阈值选择，混音视图复用原始录音。以上结果不能估计陌生住宅中的真实误报率。不同力度或材质的轻敲仍可能被漏掉。

## 复核位置和计算

以 RC14 的 `08cdf531` 为起点，在 [EventReview](../agent/engine/src/main/java/org/shengjing/core/EventReview.java) 中为每个声音流分配一个 `Impact15` 实例。任务切换、监听重启和时间断点沿用原有重置路径，同时调用 `impact.reset()`。将当前 16 kHz、15,600 样本的输入窗经 `RingAdvisor` 传入 `EventReview.step`，在 `decide` 返回后、原 `KEEP` 分支返回前加入以下判断。这里只展示单项对照的接法。

```java
if (choice == RingAdvisor.Choice.KEEP && eligible && prior == RingAdvisor.Advice.NONE &&
        impact.reject(pcm, age, raw, knock, duplex.wave[2], duplex.general[2],
                      window.scores[2], now, pair)) {
    return RingAdvisor.Choice.REJECT_PAIR;
}
```

- 即使当前没有双击，符合条件的帧也传入复核。保留的双击、原始敲门分数达到 0.10 或迁移支持达到 0.97，都会保护其后 15 秒的弱双击。未加这项保护时，剔除中间敲击曾在两段长录音中分别额外触发一次请求。
- 只复核连续至少 9 帧、三路敲门分数均低于 −7、原始敲门低于 0.10、迁移支持低于 0.875 且门铃、闹钟和双音提示均低于 0.08 的双击。三路分数未校准为概率。
- 沿用 [KnockImpacts](../agent/engine/src/main/java/org/shengjing/core/KnockImpacts.java) 的 10 毫秒峰值网格。对于相隔 80 至 600 毫秒的候选，比较每个峰附近 40 毫秒的归一化差分能量，取 1、2、4、8、16、32、64 个采样点的延迟。任一对峰的能量比不超过 3 且七个对数差的绝对值均值不超过 0.35，就保留原判。当前窗找不到原双击也保留原判。
- 仅返回是否撤销双击通道，不更改直接得分或时序得分，不缓存音频，不增加傅里叶变换，不等待下一帧。

## 无录音测试

在仓库根目录用 JDK 17 运行[合成输入测试](../evaluation/Impact15Test.java)。覆盖同音色和不同音色、第三次敲击、间隔边界、单路反对、异常输入、冷却保护和重置。

```powershell
$core = 'agent/engine/src/main/java/org/shengjing/core'
$classes = 'tmp/rc15-context/test'
New-Item -ItemType Directory -Force -Path $classes | Out-Null
javac -encoding UTF-8 -d $classes "$core/Policy.java" "$core/ImpactGuard.java" "$core/ImpactGuardWeights.java" "$core/KnockImpacts.java" "$core/Impact15.java" evaluation/Impact15Test.java
if ($LASTEXITCODE -ne 0) { throw '编译失败' }
java -cp $classes Impact15Test
if ($LASTEXITCODE -ne 0) { throw '测试失败' }
```
