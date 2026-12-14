"""Temporary phone test sessions. No listener or provider calls on import."""
import argparse
import base64
import getpass
from http.client import HTTPSConnection, HTTPException
from ipaddress import IPv4Address
import json
import os
from pathlib import Path
import re
import shutil
import socket
import ssl
import sys
from threading import Lock
import time
from urllib.parse import urlsplit
import warnings

from . import campus, phone_tls, server

EXAMPLE = "我去洗个澡，女儿快回来了，外卖也快到了，帮我留意一下"
WINDOW = 30


def configure_java():
    """Use a full JDK even when Windows' java shortcut precedes it on PATH."""
    if os.name == "nt":
        base = Path(os.environ.get("ProgramFiles", r"C:\Program Files")) / "Java"
        choices = [base / "jdk-17.0.20.1"]
        if os.environ.get("JAVA_HOME"):
            choices.append(Path(os.environ["JAVA_HOME"]))
        choices.extend(sorted(base.glob("jdk-*"), reverse=True))
        for jdk in choices:
            if all((jdk / "bin" / name).is_file() for name in ("keytool.exe", "java.exe", "javac.exe")):
                os.environ["PATH"] = str(jdk / "bin") + os.pathsep + os.environ.get("PATH", "")
                break
    if not shutil.which("keytool"):
        raise SystemExit("需要完整的 JDK 17 或以上版本。")


def local_addresses():
    """List only addresses assigned to the local computer, never probe the network."""
    choices = []
    try:
        addresses = socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET, socket.SOCK_STREAM)
    except OSError:
        addresses = []
    for item in addresses:
        ip = item[4][0]
        try:
            phone_tls._check_host(ip)
        except ValueError:
            continue
        if ip != server.HOST and ip not in choices:
            choices.append(ip)
    return choices


def choose_address(choices):
    if not choices:
        raise SystemExit("没有找到可用的家庭网络地址。请先用 USB 方式。")
    print("手机与电脑应在同一个可信家庭网络上。请勿在校园网、公共网络或不熟悉的虚拟网卡上使用。")
    for i, host in enumerate(choices, 1):
        print(f"  {i}   {host}")
    value = input("确认是自己的家庭网络后输入对应数字，直接回车退出  ").strip()
    if not value.isascii() or not value.isdigit() or len(value)>3 or not 1<=int(value)<=len(choices):
        raise SystemExit("已取消，未监听家庭网络。")
    host = choices[int(value)-1]
    phone_tls._check_host(host)
    if IPv4Address(host).is_loopback:
        raise SystemExit("请选择家庭网络的地址。")
    return host


def probe(session, *, mock):
    """Validate TLS identity, route and authentication. Never spend a live call."""
    pair = json.loads(session.pairing)
    if pair["mode"] != session.mode or (session.mode == "mock") != mock or session.expired():
        raise ValueError("mode")
    origin = urlsplit(pair["origin"])
    pem = ssl.DER_cert_to_PEM_cert(base64.b64decode(pair["cert"], validate=True))
    tls = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    tls.load_verify_locations(cadata=pem)
    data = json.dumps(dict(text=EXAMPLE, active=[], scene="NONE"), ensure_ascii=False).encode()

    def post(code, body):
        connection = HTTPSConnection(origin.hostname, origin.port, context=tls, timeout=4)
        try:
            connection.request("POST", "/v1/plan", body, {
                "Content-Type": "application/json", "Authorization": "Bearer " + code})
            with connection.getresponse() as reply:
                return reply.status, json.loads(reply.read(4096))
        finally:
            connection.close()

    if post("invalid", b"{}")[0] != 401:
        raise ValueError("auth")
    if not mock:
        # Missing required fields must be rejected before provider usage is reserved.
        if post(pair["token"], b"{}")[0] != 400:
            raise ValueError("preflight")
        return
    status, response = post(pair["token"], data)
    if (status != 200 or response.get("status") != "PLAN" or response.get("source") != "mock"
            or [i["goal"] for i in response["items"]] != ["FAMILY", "DELIVERY"]):
        raise ValueError("round trip")


class Sessions(server.Planner):
    """Show aggregate progress without user text, tokens or phone identifiers."""
    def __init__(self, *args, **kwargs):
        super().__init__(*args, **kwargs)
        self.lock = Lock()
        self.accepted = self.failed = 0
        self.counting = False

    def handle(self, raw, session=None, expired=None):
        status, reply = super().handle(raw, session, expired)
        with self.lock:
            if self.counting:
                if status == 200:
                    self.accepted += 1
                else:
                    self.failed += 1
        return status, reply

    def totals(self):
        with self.lock:
            return self.accepted, self.failed


def provider(name="whu"):
    print("本服务使用当天累计 100 次的额度上限。此前使用同一用量库的次数也会计入。")
    if name == "whu":
        print(f"使用校内模型 {campus.MODEL}。只发送你在手机上单独确认的内容。")
        try:
            key = campus.key()
        except (OSError, ValueError):
            raise SystemExit("未读取到校内凭据。请在本机运行 python -m relay.campus set 配置。") from None
    elif name == "deepseek":
        print("直连 DeepSeek 会发送手机上确认的原句和场景摘要，按实际用量计费。")
        if input("继续请输入 YES，其他输入退出  ").strip() != "YES":
            raise SystemExit("已取消。")
        with warnings.catch_warnings():
            warnings.simplefilter("error", getpass.GetPassWarning)
            key = os.environ.get("DEEPSEEK_API_KEY") or getpass.getpass(
                "仅在本机输入 DeepSeek API Key，输入时不显示  ").strip()
        if not re.fullmatch("[!-~]{16,512}", key) or key.lower().startswith("sj_"):
            raise SystemExit("密钥格式不正确，未启动。")
    else:
        raise SystemExit("未知模型服务。")
    usage = server.Usage(server.DB, 100)
    if usage.stats(server.today())["attempts"] >= 100:
        raise SystemExit("今日额度已用完。")
    return Sessions(key, usage, provider=name)


def stop_requested():
    if os.name == "nt":
        import msvcrt
        return msvcrt.kbhit() and msvcrt.getwch() in ("q", "Q", "\r")
    import select
    if select.select([sys.stdin], [], [], 0)[0]:
        return sys.stdin.readline().strip().lower() in ("", "q")
    return False


def monitor(service, planner):
    planner.counting = True
    print("\n配对已写入。打开手机「家庭助手」，如有需要点「检查电脑配对」。")
    if planner.key is None:
        print("选「用示例试连电脑」→「同意并发送这一次」。应看到家人和快递两项模拟计划。")
    else:
        print("填写家庭计划后，点「试试云端规划」，核对内容再决定是否发送。")
    print("仅在手机确认时发送。保持窗口开启，按 Q 或回车结束，请勿直接关闭窗口。", flush=True)
    last = None
    minutes = -1
    expires = json.loads(service.pairing)["expires"]
    while not service.expired():
        if stop_requested():
            break
        current = planner.totals()
        left = max(0, int((expires - time.time() + 59) // 60))
        if current != last or left != minutes and left in (10, 5, 1, 0):
            print(f"剩余约 {left} 分钟  |  已回复 {current[0]} 次  |  未完成 {current[1]} 次", flush=True)
        last, minutes = current, left
        time.sleep(.3)


def pair_phone(wifi, live, name="whu"):
    from .phone_usb import PhoneBridge, PhoneError
    host = choose_address(local_addresses()) if wifi else server.HOST
    print("正在检查 USB 授权和声境联网版。不会安装应用或开启麦克风。", flush=True)
    bridge = None
    try:
        with PhoneBridge() as bridge:
            planner = provider(name) if live else Sessions()
            print("正在创建临时 HTTPS 服务并检查连接…", flush=True)
            with phone_tls.PhoneService(planner, host=host, minutes=WINDOW) as service:
                probe(service, mock=not live)
                bridge.deliver(service.pairing, usb=not wifi)
                print({"mock": "演练模式 · 不会调用模型", "whu": "校内模型 · 使用校内额度",
                       "deepseek": "直连 DeepSeek · 按量计费"}[planner.source])
                print("如需拔线，请先发一次示例并确认手机回复。" if wifi else "USB 连接期间请保留数据线。")
                monitor(service, planner)
    except PhoneError as exc:
        raise SystemExit(str(exc)) from None
    finally:
        if bridge is not None and bridge.cleanup_warning:
            print(bridge.cleanup_warning)
    print("本次服务已结束。")


def self_test():
    print("正在检查临时证书、HTTPS、配对验证和两项计划。无需手机或密钥。", flush=True)
    planner = Sessions()
    with phone_tls.PhoneService(planner, minutes=1) as service:
        probe(service, mock=True)
    if not service.expired() or service.pairing:
        raise RuntimeError("service not closed")
    print("后端自检通过。错误配对被拒绝，模拟计划包含家人和快递。临时服务已关闭。")


def main():
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--self-test", action="store_true", help="loopback HTTPS only, no phone")
    mode.add_argument("--live-usb", action="store_true", help="start the live USB bridge directly")
    parser.add_argument("--provider", choices=("whu", "deepseek"), default="whu")
    args = parser.parse_args()
    configure_java()
    if args.self_test:
        self_test()
        return
    if not sys.stdin.isatty():
        raise SystemExit("请在本机终端操作，或使用 --self-test。")
    print("声境 · 手机配对服务    |    每次最多 30 分钟\n")
    print("请先安装 RC8 可选联网调试版，连接 USB 并在手机上授权调试。")
    if args.live_usb:
        pair_phone(False, True, args.provider)
        return
    label = "校内模型 · 自动读取凭据" if args.provider == "whu" else "直连 DeepSeek · 按量计费"
    print("1   USB 演练（默认，免费）")
    print("2   家庭 Wi-Fi 演练（先用 USB 配对，免费）")
    print("3   仅在电脑自检，无需手机")
    print("4   USB 真实模型（" + label + "）")
    print("5   家庭 Wi-Fi 真实模型（先用 USB 配对，" + label + "）")
    print("0   退出")
    choice = input("\n选择方式  ").strip() or "1"
    if choice == "3":
        self_test()
    elif choice in ("1", "2", "4", "5"):
        pair_phone(choice in ("2", "5"), choice in ("4", "5"), args.provider)


if __name__ == "__main__":
    try:
        main()
    except (KeyboardInterrupt, EOFError):
        print("\n已停止。拔线后请在手机忘记配对。")
    except (OSError, HTTPException, ValueError, RuntimeError, getpass.GetPassWarning):
        raise SystemExit("服务未能完成。请检查 JDK 17、网络及电脑时间，或先用电脑自检。") from None
