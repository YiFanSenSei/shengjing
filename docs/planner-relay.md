# 家庭计划服务 · 本地试用与联调

以下单码流程适用于电脑本机测试与旧版本。RC2 的手动连接入口需要[团队模式](team-planning.md)，必须同时代理 `/v1/access` 和 `/v1/plan`。调试包的临时电脑配对仍然可用。

手机先让本人核对准备发送的内容。服务只能返回新增任务的草稿、需要澄清或暂不支持。它没有权限启动监听、确认来访、修改已有任务或操作设备。普通声音提醒不依赖此服务。

## 在电脑上验证，不需要密钥

使用 Python 3.11 或更高版本，在仓库根目录运行。服务只用标准库。

```shell
python -m unittest discover -s relay -t .
python -m relay.server --mock
```

第一行会向临时的本机端口发请求，以模拟响应验证供应商调用、超时和每日额度。第二行默认只在本机 `127.0.0.1:8787` 提供固定示例。即使电脑上已经设置了供应商密钥，省略 `--live` 也不会向模型发请求。用 Ctrl+C 关闭服务。

交互终端启动时会显示一次自动生成的临时配对码。重新启动会换码。服务没有交互终端时，需由运行环境提供 `SHENGJING_RELAY_TOKEN`。选择随机的 16 至 64 位英文字母、数字、下划线或短横线组合，不可用供应商密钥。避免在命令行、截图或演示录屏中暴露配对码。

若要手动试一遍，在另一终端运行 `python`，依次执行以下示例。看到提示后输入临时配对码。此处的 HTTP 只用于电脑本机，保持服务在模拟模式。

```python
from getpass import getpass
from http.client import HTTPConnection
import json

code = getpass("临时配对码 ")
request = {"text": "等家人半小时，快递来了只提醒一次", "active": [], "scene": "NONE"}
client = HTTPConnection("127.0.0.1", 8787, timeout=12)
client.request("POST", "/v1/plan", json.dumps(request).encode(), {
    "Authorization": "Bearer " + code,
    "Content-Type": "application/json",
})
print(json.load(client.getresponse()))
client.close()
```

应返回 `source=mock`、`status=PLAN`，包括等家人 30 分钟和快递只提醒一次。快递的 `minutes=0` 表示原话没有指定时长，由手机在预览时补上默认值或本机习惯。模拟服务仅支持[固定示例](../relay/protocol.py)，不能代表真实大模型的理解效果。

## 接通真实模型

1. 服务负责人在 [DeepSeek 开放平台](https://platform.deepseek.com/) 创建独立密钥。只在运行服务的环境提供 `DEEPSEEK_API_KEY`。不向手机、仓库、聊天窗口或日志复制密钥。
2. 例如在 PowerShell 7 中，可用下面的交互式命令临时设置。第一次只允许当天请求 5 次。请先用自拟的虚构场景核对计费和返回结果。

```powershell
$env:DEEPSEEK_API_KEY = Read-Host '输入服务端密钥' -MaskInput
try {
    python -m relay.server --live --daily-limit 5
} finally {
    Remove-Item -LiteralPath Env:DEEPSEEK_API_KEY -ErrorAction SilentlyContinue
}
```

3. 不在手机里输入供应商密钥。完成联调后关闭服务，若使用固定配对码，请同步轮换。正式开放前需要用户同意、可撤销的独立用户凭证及服务端访问控制。

服务只调用 `https://api.deepseek.com/chat/completions`，使用 `deepseek-flash` 非思考模式，要求 [JSON 输出](https://api-docs.deepseek.com/zh-cn/guides/json_mode/)，限制每次输出 384 个 token，无外部工具调用和自动重试。[模型接口](https://api-docs.deepseek.com/zh-cn/api/create-chat-completion/)与[价格](https://api-docs.deepseek.com/zh-cn/quick_start/pricing/)以供应商公布的信息为准。已确认的文字、任务类别和场景枚举会随提示词传给供应商。有姓名、地址、健康情况等私密信息时请改写或保留在本机。格式检查无法识别所有个人信息。

## 手机联调需要 HTTPS

从 Beta 13 起，单台开发手机可直接使用[临时配对服务](phone-service.md)。它为本轮建立独立的 HTTPS 通路。下文说明如何为原始回环服务配置长期团队站点。

此服务面向开发和小范围验证。[Python 的内置 HTTP 服务器](https://docs.python.org/3.11/library/http.server.html)只在本机回环地址监听。安卓联网版只接受有受信任证书的 HTTPS 地址。电脑上运行成功并不表示手机已经可以访问。不要将 8787 端口直接开放到局域网或公网。

如团队已有测试域名、证书和受控访问环境，可在与服务同一台主机上使用 [Caddy 反向代理](https://caddyserver.com/docs/caddyfile/directives/reverse_proxy)。将以下示意中的保留域名换为团队控制的域名，并通过网关或防火墙只放行受邀设备。确认证书、域名解析及端口满足 [HTTPS 部署条件](https://caddyserver.com/docs/automatic-https)。在网关上关闭正文及认证头日志、关闭上游重试、设置请求大小和速率限制。

```text
planner.example.org {
    reverse_proxy /v1/plan 127.0.0.1:8787
}
```

在手机输入 `https://planner.example.org` 这样的站点地址，按需加端口，不加尾斜线或接口路径。只连接自己信任的服务，另外输入该服务的临时配对码。先以 `--mock` 测试 HTTPS，确认页面标注模拟来源后再按需要切换到 `--live`。示例域名没有实际运行服务。没有受信任的测试站点时，先用电脑回环测试和手机离线功能。

## 成本与故障核对

```shell
python -m relay.server --stats
```

按北京时间自然日统计真实模式。每天的默认上限是 100 次，`--daily-limit` 可设置 1 到 10000。计数保存在本机已被 Git 忽略的 `private/relay/usage.sqlite3`。同一数据库重启仍计入当天已用次数。保持单实例和持久目录，删除数据库、更改上限或使用多台独立主机都可能改变实际预算。这里限制请求次数，实际金额以供应商账单为准。

| 统计项 | 含义 |
| --- | --- |
| attempts | 通过输入检查后、调用前预留的次数。失败、超时及服务中断也扣次数 |
| valid | 通过校验的供应商回复，包含澄清和不支持，不代表用户采纳 |
| metered | 供应商回传了有效输入与输出计数的次数 |
| input_tokens / output_tokens | 仅汇总已收到的用量，不记录原话、计划内容或密钥 |

最多并行处理 8 个本机连接和 2 个模型请求。客户端请求体上限 4096 字节，读写空闲超时 4 秒。服务最多等待模型 8 秒，超时后上游仍可能完成并计费。无成功结果时继续使用手机本地方案，勿循环重试。

| 响应 | 怎么处理 |
| --- | --- |
| 400、413、415 | 检查 JSON、长度、请求头和隐私提示 |
| 401 | 检查配对码是否过期或输入错误 |
| 429 | 本地日额度已用完 |
| 502、503、504 | 服务繁忙、存储故障、模型超时或返回内容不合格。服务不会把原始报错转发给手机 |
