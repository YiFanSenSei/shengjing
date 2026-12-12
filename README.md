# 声境 Shengjing

**[2.0 Beta 3 · 首屏提醒与家庭声音核对](DESIGN.md)** 待确认的最新真实提醒优先显示。进入「学习家里的声音」，保存三个示例后可再响一次，在 4 秒内核对个人声音。设置中可分别减少透明和动效。新增[金属门铃实验与逐条检查](docs/ring-resonance.md)，保留复测出现新增错报，手机仍采用 Beta 2 的门铃判断。真机和手表待集中验收。

**[2.0 Beta 2 · 陌生门铃与闹钟对照](docs/ring-beta2.md)** 新增双音、持续音和机械门铃判断。查看两轮新录音的结果、尚未解决的混淆、复现命令和真机验收条件。

面向听障人士及老年听力下降人群的环境声音辅助提醒项目。探索手机感知、事件决策与手表提醒的协作闭环。

**[声境 2.0 Beta 1 · 居家来访、评测与验收](docs/home-2.md)** 从一次居家来访出发，整合敲门与门铃、限时等候、提醒确认、家庭声音学习和可选的蓝牙平板辅助。手表通过手机系统通知同步。电脑回放结果已单列，真机和腕上表现待集中验收。另见[模型训练](evaluation/transfer.md)与[首个原型说明](docs/first-prototype.md)。

## 当前协作模式

0.15.0 增加短间隔双敲检测和相似铃声的待确认提醒。[轻敲、双敲与铃声评测](docs/short-knock-and-rings.md)

0.14.0 增加可选的门铃与敲门多窗口识别，并补充闹钟独立录音测试。[识别效果与测试方法](docs/noisy-recognition.md)

0.13.0 支持在现场验收中对照端侧门铃候选模型，调节来访间隔预览三种场景，并核算背景中有连续推理证据的时长。[识别结果与使用说明](docs/doorbell-field-candidate.md)

0.12.0 增加学习时等人来访的间隔选择、现场三类声音逐窗口诊断及多场终验汇总。[集中验收与回放结果](docs/integrated-candidate.md)

0.11.0 的手机文件记录开场配置与场内设置变更。A 和 D 可在 Windows 打开[中文验收报告工具](evaluation/open-field-review.cmd)，载入手机文件和独立观察文件，生成可离线查看的单场报告。兼容 0.10.0 的手机文件。[操作方法](evaluation/handoff-guide.md)

0.10.0 支持将手机逐事件明细与 D 的独立观察配对。[A、D 同场验收说明](evaluation/handoff-guide.md)

0.9.0 增加现场演示、按轮核对提醒和锁屏操作。[现场流程与集中验收](docs/field-demo.md)

0.8.0 支持从手机通知进入对应记录，以及分声音类别核对手表提醒。[通知操作与验收](docs/notification-journey.md)

0.7.0 增加最近一次监听摘要和中断恢复提示。[监听恢复与锁屏验收](docs/listening-recovery.md)

0.6.0 将日常监听、设备引导和诊断拆成独立页面。[手机操作与阶段验收](docs/daily-interface.md)

0.5.0 的频率反馈、个人间隔建议和交互预览见[偏好功能与集中验收](docs/preference-stage.md)。

仓库已公开。采用普通 PR 流程：功能分支 → PR → @YiFanSenSei 审核 → 仓库负责人合并。

**当前未开启强制分支保护。** GitHub 对本账户私有仓库返回套餐限制；经负责人选择，先用普通 PR。CODEOWNERS、检查和团队约定不会撤销协作者的直接推送或合并权限。未经负责人同意不得直接推送 main、强推、删除分支或自行合并。

## 分工与目录

查看[项目框架、四人分工与赛程路线图](docs/team-roadmap.md)，了解各模块如何交接、每位成员的交付物和验收方式，以及各阶段的比赛计划。

| 负责人 | 模块 | 目录 |
|---|---|---|
| A | 手机、手表、通信与应用集成 | apps/ |
| B | 音频预处理、声音识别与模型接口 | audio/ |
| C | 事件决策、偏好和提醒策略 | agent/ |
| D | 数据处理、自动评测与系统测试 | evaluation/ |

原始数据、录音、问卷、联系方式和个人设备日志在仓库外保存；这里只保存代码、脱敏说明、合成测试数据的生成脚本。不要上传父目录中的报名资料或整个项目文件夹。

## 开始协作

1. 阅读 [协作流程](CONTRIBUTING.md) 和 [隐私规则](SECURITY.md)。
2. 安装 Git 和 Python 3.11+，克隆本仓库。
3. 执行 `git config core.hooksPath .githooks` 开启本地检查；确保 `python --version` 正常。
4. 执行 `python scripts/privacy_guard.py --history` 和 `python -m unittest discover -s tests`。
5. 从最新 main 创建 `feat/模块-功能`、`fix/问题` 或 `docs/主题` 分支，提交 PR。

Git 提交作者建议使用 GitHub 公开用户名和 GitHub Settings → Emails 中的 noreply 邮箱。不要提交真实姓名、学校邮箱等不希望共享的身份信息。

自动检查是基础防线，无法识别所有个人信息。PR 检查发生在上传后；敏感内容一旦推送，就应按 SECURITY.md 处理，不能认为不合并就没有泄露。
