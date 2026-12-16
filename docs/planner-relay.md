# 声境 · 电脑配对与私有团队服务

本页适用于电脑配对与邀请码模式。使用 [RC10 正式配置版](connected.md)时，手机按次手动发送，配套的[免邀请码服务](../relay/README.md)仅支持 DeepSeek，需独立配置。

**电脑和私有团队选择真实规划时，默认走 WHU 校内模型服务。** 直接运行 `python -m relay.server` 仍是模拟服务。配置校内凭据只影响这台电脑上的真实规划，不会改动云服务器，也不会让手机自动联网。

手机先让本人核对准备发送的内容。服务只能返回新增任务的草稿、需要澄清或暂不支持。它没有权限启动监听、确认来访、修改已有任务或操作设备。普通声音提醒不依赖此服务。

| 你要做什么 | 从哪里开始 |
| --- | --- |
| 一台手机接电脑试用 | 装未预设团队地址的 `assisted` 调试包，按[电脑配对说明](phone-service.md)选择 USB 模式。手机不填服务地址或密钥 |
| 只在电脑看规划结果 | 使用本页的模拟服务或[合成场景评测](assisted-plans.md)，无需手机 |
| 让受邀手机通过 HTTPS 接入 | 使用[团队服务和个人邀请码](team-planning.md)。手动连接不接受电脑临时配对码 |

## 校内凭据只需在本机配置一次

在仓库根目录使用 Python 3.11 及以上版本。Windows 用户可先运行 `python -m relay.campus status`。如果显示已配置，直接选择真实规划即可。该命令只检查凭据来源和本地格式，不访问网络，不能确认模型权限或剩余额度。

| 命令 | 行为 |
| --- | --- |
| `python -m relay.campus set` | 在本人 Windows 交互终端隐藏输入。首次保存或更换密钥时运行，写入当前用户的 Windows 凭据管理器，保留在本机 |
| `python -m relay.campus models` | 用当前凭据请求校内模型列表，显示符合格式的模型标识。不会提交家庭计划，也不会自动换模型 |
| `python -m relay.campus forget` | 删除本机保存的 Windows 凭据。不会清除环境变量或撤销平台上的密钥 |

程序优先使用当前进程的 `WHU_API_KEY`。若设置了这个变量，即使它为空或格式有误，也不会改读已保存的凭据。未设置时，Windows 才读取当前用户的本机凭据。其他系统可由受控的运行环境注入该变量。不要把密钥放进命令行参数、仓库、手机、录屏或聊天。更换或删除凭据后，先关闭旧的真实服务，再启动新会话。怀疑泄露时还需在发放密钥的平台撤销旧密钥。

## 在电脑上验证，不需要密钥

服务只用 Python 标准库。完整测试另需 JDK 17。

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

## 在电脑上接通真实模型

先关闭占用同一端口的模拟服务。首次联调用虚构场景，在受控终端运行下列命令。它会把当天累计尝试上限设为 5 次。启动本身不发送规划请求。

```shell
python -m relay.server --live --daily-limit 5
```

按上方的本机请求示例发送一条计划，核对响应的 `source` 和草稿。来源必须与所选服务一致。

| 真实服务 | 选择方式 | 固定上游与模型 | 返回来源 |
| --- | --- | --- | --- |
| WHU 校内服务 | `--live`，可显式加 `--provider whu` | `https://maas.whu.edu.cn/v1/chat/completions` · `deepseek-v4-flash` | `whu` |
| DeepSeek 直连 | 必须指定 `--live --provider deepseek`，另行提供 `DEEPSEEK_API_KEY` | `https://api.deepseek.com/chat/completions` · `deepseek-flash` | `deepseek` |

校内模型使用校内账户额度。DeepSeek 直连可能按量计费。两条通路的凭据各自独立，服务遇到限流、超时或上游异常时不会自动改用另一家。旧的直连脚本升级后应显式补上 `--provider deepseek`。完成联调后关闭服务，固定配对码也应轮换。

服务请求非流式 JSON，关闭思考模式，输出上限为 384 个 token，不接收外部工具调用，不跟随重定向，不自动重试。经确认的文字、任务类别和场景枚举会随提示词传给所选上游。格式检查无法识别所有个人信息，含姓名、地址或健康情况时请改写或留在本机。

## 手机联调需要 HTTPS

单台开发手机可直接使用[临时配对服务](phone-service.md)。下文仅适用于独立的[团队服务](team-planning.md)，由运营者另行部署。

此服务面向开发和小范围验证。[Python 的内置 HTTP 服务器](https://docs.python.org/3.11/library/http.server.html)只在本机回环地址监听。安卓联网版只接受有受信任证书的 HTTPS 地址。电脑上运行成功并不表示手机已经可以访问。不要将 8787 端口直接开放到局域网或公网。

如团队已有测试域名、证书和受控访问环境，可在与服务同一台主机上使用 [Caddy 反向代理](https://caddyserver.com/docs/caddyfile/directives/reverse_proxy)。将以下示意中的保留域名换为团队控制的域名，并通过网关或防火墙只放行受邀设备。确认证书、域名解析及端口满足 [HTTPS 部署条件](https://caddyserver.com/docs/automatic-https)。在网关上关闭正文及认证头日志、关闭上游重试、设置请求大小和速率限制。

```text
planner.example.org {
    @planning path /v1/access /v1/plan
    reverse_proxy @planning 127.0.0.1:8787
}
```

先启动 `--team --mock` 并发放模拟邀请码。在手机输入 `https://planner.example.org` 这样的可信团队站点地址，按需加端口，不加尾斜线或接口路径，另填该站点的个人邀请码。校内上游地址不能填入此处。示例域名没有实际运行服务。切换真实服务需要另外配置相应凭据，并重新发放与该来源匹配的邀请码。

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
| 429 | 核对本机日额度、邀请码限额和上游限流。`--stats` 的 `failures.provider_limit` 记录上游返回 429 的次数 |
| 502、503、504 | 服务繁忙、存储故障、模型超时或返回内容不合格。服务不会把原始报错转发给手机 |
