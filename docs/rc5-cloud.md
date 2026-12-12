# 声境 RC5 · 云端接入演练

手机默认在本机工作。只有用户选择联网，核对发送内容并单次同意，才会用到团队服务。本轮在电脑上验证服务代码和交付包，没有向外部模型发请求，没有改动现有服务器或开放任何端口给外部设备。

## 在电脑上运行

在项目根目录或独立交付包根目录使用 Python 3.11 及以上版本。第一条只演练。第二条重新演练，通过后才生成压缩包。

```text
python -m relay.preflight
python -m relay.preflight --bundle tmp/rc5/shengjing-relay.zip
```

脚本只在本机回环地址开临时端口，在独立临时目录生成测试邀请码和数据库，通过固定替身模拟供应商。不会读取现有邀请码库、模型密钥或用户数据。终端仅打印检查名称、状态及可选压缩包的 SHA-256。成功时退出码为 0，`ok` 为真，`provider_calls` 为 0。遇到回环限制、系统临时目录不可写或跨过北京时间零点，先排除这些条件后再试。打包失败时检查输出目录，已存在且内容不同的文件不会被覆盖。

| 检查 | 预期结果 |
| --- | --- |
| mock_quota、revocation | 检查邀请码不扣次，模拟计划扣一次，超过额度或撤销后不可再用 |
| mode_and_input | 两类邀请码互不通用，夹带录音字段的请求在扣次前拦下 |
| follow_up、conflict_blocked | 已在等家人时，门口和计时器都有声音，只允许新增计时器，拒绝重复来访 |
| timeout_no_retry、restart_global_cap | 超时不会自动重试，重建服务对象后仍遵守同一数据库的当日总限额 |
| diagnostics、ledger_privacy | 一次有效、一次冲突、一次超时。仅两次有模拟用量。检查库文件中是否出现测试文本、邀请码明文和测试密钥 |

以上检查针对 HTTP 回环、服务逻辑和模拟用量。真实模型、Linux 守护进程、代理配置、外部 TLS 证书、备案和手机送达情况仍需独立核对。

## 交付与回退

部署包只包含五个服务模块、三个模板、本页和 `SHA256SUMS`，不含 SQLite 数据库、邀请码、密钥、签名文件和用户资料。模板均以 `.ini` 保存，不会自动安装。以下是后续经授权的运维步骤。

1. 在上传前保留本机打印的整包摘要。在目标机用 `sha256sum` 比对 ZIP 的摘要，一致后再解压到新的独立版本目录。进入该目录执行 `sha256sum -c SHA256SUMS` 和 `python3 -B -E -s -m relay.preflight`。保留原版本、服务配置及受保护的数据库备份。不要把新文件直接混入旧目录。
2. 核实原服务账户、端口及账本路径。模板以 `shengjing` 受限账户运行，只读代码目录为 `/opt/shengjing/current`，持久库为 `/var/lib/shengjing/usage.sqlite3`。这些是示例路径。更新时须适配已有路径，保证服务、管理工具和付费配置指向同一份库。原单码服务需要停用旧共享口令环境变量并新建团队邀请码。
3. 首次只使用 `relay/deploy/shengjing.service.ini` 作为 `shengjing.service`。检查 `systemd-analyze verify`，确认只绑定本机回环、处于 `MOCK [team]` 状态。先停旧进程，再切换到新版本，确保同一端口和账本只有一个运行实例。真实服务切换还要通过下方单独的计费确认。
4. 需要回退时先停止接入，撤销试用码，撤下付费配置，恢复上次已验证的模拟配置并重新启动。检查回环和模拟邀请码。只回退代码和配置，保留最新用量及撤销状态，不用旧数据库覆盖新记录。

## HTTPS 与计费分别验收

**本机代理**　`relay/deploy/nginx.conf.ini` 是供已配置证书的 Nginx 在 `http` 层使用的示例，默认只监听本机 9443。域名和证书均需另行提供。两个 POST 路径只接受定长 JSON，关闭代理缓存、上游重试和本站点请求日志。先执行 `nginx -t`，分别确认认证失败、模拟成功、未授权路径、超限和超大请求。验收时还应核对外层网关日志与限流，仅向受邀设备提供可信 HTTPS 入口。不要直接公开 8787。配置依据见 [Nginx 代理模块](https://nginx.org/en/docs/http/ngx_http_proxy_module.html)。

**团队试用**　由服务账户在受控交互终端操作，勿将邀请码显示在录屏、工单或命令助手日志中。以下命令默认只发放模拟码，列出每码当天的用量并查看真实模式的汇总。撤销时在同一数据库执行 `revoke` 加短 ID。

```text
python3 -B -E -s -m relay.access --db /var/lib/shengjing/usage.sqlite3 issue --hours 1 --daily-limit 2
python3 -B -E -s -m relay.access --db /var/lib/shengjing/usage.sqlite3 list
python3 -B -E -s -m relay.server --db /var/lib/shengjing/usage.sqlite3 --stats
```

**真实模式**　仅限负责人另行同意计费后。模板 `relay/deploy/10-live.conf.ini` 可作为服务的可选覆盖文件 `shengjing.service.d/10-live.conf`。通过 [systemd 服务凭据](https://www.freedesktop.org/software/systemd/man/latest/systemd.exec.html#LoadCredential=ID:PATH) 从服务器受保护的单行文件加载模型密钥。凭据名为 `deepseek`。不在命令行、配置、APK 或压缩包中写入密钥。启用该方式时须移除 `DEEPSEEK_API_KEY`，凭据缺失、权限过宽或同时存在两种来源时服务拒绝启动。

该模板全局上限为每天 5 次尝试。另需在 `issue` 命令后指定 `--live --hours 1 --daily-limit 1` 发放独立试用码。先核对模式、余额、用户同意和虚构场景，才发送一次。失败或超时也计次，实际金额以供应商账单为准。完成后撤销试用码并核对汇总。没有开通计费时始终保留模拟模式。
