#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""领普 S2 触屏开关一键换背景 —— 本地服务（配合根目录 index.html）。

为什么需要本地服务：GitHub Pages 是纯静态站点，浏览器直连小米云会被 CORS 拦截，
且官方 OAuth 的 redirect_uri 固定为 http://homeassistant.local:8123。
本服务在你的电脑/NAS 上运行，负责：OAuth 换 token、列设备（仅领普触屏面板）、
下发主题地址；主题文件通过自签 HTTPS 局域网地址提供给开关下载（已实测设备接受自签证书）。

用法：python3 server.py   然后打开 http://127.0.0.1:18089/
依赖：仅标准库。自签证书生成需要 openssl 命令（Git for Windows 自带）；缺了也能生成不了证书时，
推送时可改填已部署的 Pages 地址。
"""
import hashlib
import json
import os
import shlex
import shutil
import socket
import ssl
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
import webbrowser
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HERE = os.path.dirname(os.path.abspath(__file__))
FROZEN = getattr(sys, "frozen", False)
if FROZEN:
    _local = os.environ.get("LOCALAPPDATA") or HERE
    DATA_DIR = os.path.join(_local, "LinptechTheme")
    os.makedirs(DATA_DIR, exist_ok=True)
    INDEX_FILE = os.path.join(getattr(sys, "_MEIPASS", HERE), "index.html")
else:
    DATA_DIR = HERE
    INDEX_FILE = os.path.join(HERE, "index.html")
UI_PORT = 18089          # 本地 UI（只绑 127.0.0.1）
THEME_PORT = 8443        # 主题文件 HTTPS（绑局域网，给开关拉取）
CAPTURE_PORT = 8123      # homeassistant.local 的重定向捕获（hosts 指向本机时自动登录）
CLIENT_ID = "2882303761520251711"
REDIRECT_URI = "http://homeassistant.local:8123"
AUTH_URL = "https://account.xiaomi.com/oauth2/authorize"
API_HOST = "ha.api.io.mi.com"
STATE_FILE = os.path.join(DATA_DIR, ".oneclick_state.json")
TOKEN_FILE = os.path.join(DATA_DIR, "tokens.json")
THEME_FILE = os.path.join(DATA_DIR, "theme_served.bin")
CERT_FILE = os.path.join(DATA_DIR, "cert.pem")
KEY_FILE = os.path.join(DATA_DIR, "key.pem")
UA_VERSION = "v0.5.0"


# ---------------- 小米云（同步，标准库） ----------------
def load_state():
    if os.path.exists(STATE_FILE):
        return json.load(open(STATE_FILE, encoding="utf-8"))
    device_id = f"ha.{uuid.uuid4()}"
    st = {"device_id": device_id,
          "state": hashlib.sha1(f"d={device_id}".encode()).hexdigest()}
    json.dump(st, open(STATE_FILE, "w", encoding="utf-8"), indent=2)
    return st


def _ua():
    return f"ha_xiaomi_home/{UA_VERSION}  client/{load_state()['device_id']}"


def _get_token(data):
    url = f"https://{API_HOST}/app/v2/ha/oauth/get_token?" + urllib.parse.urlencode(
        {"data": json.dumps(data)})
    req = urllib.request.Request(
        url, headers={"Content-Type": "application/x-www-form-urlencoded",
                      "User-Agent": _ua()})
    with urllib.request.urlopen(req, timeout=30) as r:
        obj = json.loads(r.read().decode())
    if obj.get("code") != 0 or "result" not in obj:
        raise RuntimeError(f"get_token 失败: {obj}")
    res = obj["result"]
    res["expires_ts"] = int(time.time() + res.get("expires_in", 0) * 0.7)
    json.dump(res, open(TOKEN_FILE, "w", encoding="utf-8"), indent=2)
    return res


def get_token_by_code(code):
    st = load_state()
    return _get_token({"client_id": int(CLIENT_ID), "redirect_uri": REDIRECT_URI,
                        "code": code, "device_id": st["device_id"]})


def load_token():
    t = json.load(open(TOKEN_FILE, encoding="utf-8"))
    if t.get("expires_ts", 0) < time.time():
        t = _get_token({"client_id": int(CLIENT_ID), "redirect_uri": REDIRECT_URI,
                         "refresh_token": t["refresh_token"]})
    return t


class Cloud:
    def __init__(self):
        self.token = load_token()["access_token"]

    def post(self, path, data, timeout=30):
        body = json.dumps(data).encode()
        req = urllib.request.Request(f"https://{API_HOST}{path}", data=body, method="POST",
                                       headers={"Host": API_HOST, "X-Client-BizId": "haapi",
                                                "Content-Type": "application/json",
                                                "Authorization": f"Bearer{self.token}",
                                                "X-Client-AppId": CLIENT_ID,
                                                "User-Agent": _ua()})
        try:
            with urllib.request.urlopen(req, timeout=timeout) as r:
                obj = json.loads(r.read().decode())
        except urllib.error.HTTPError as e:
            raise RuntimeError(f"{path} HTTP {e.code}: {e.read().decode()[:300]}")
        if obj.get("code") != 0:
            raise RuntimeError(f"{path} code={obj.get('code')} msg={obj.get('message')}")
        return obj.get("result")

    def _device_list_page(self, dids, start_did=None):
        data = {"limit": 200, "get_split_device": True, "get_third_device": True, "dids": dids}
        if start_did:
            data["start_did"] = start_did
        res = self.post("/app/v2/home/device_list_page", data)
        out = {}
        for d in res.get("list", []) or []:
            if isinstance(d, dict) and d.get("did"):
                out[d["did"]] = d
        if res.get("has_more") and res.get("next_start_did"):
            out.update(self._device_list_page(dids, res["next_start_did"]))
        return out

    def list_all_devices(self):
        hi = self.post("/app/v2/homeroom/gethome",
                       {"limit": 150, "fetch_share": True, "fetch_share_dev": True,
                        "plat_form": 0, "app_ver": 9})
        dids = set()
        for src in ("homelist", "share_home_list"):
            for home in hi.get(src, []) or []:
                dids.update(home.get("dids", []) or [])
                for room in home.get("roomlist", []) or []:
                    dids.update(room.get("dids", []) or [])
        dids = sorted(dids)
        devs = {}
        for i in range(0, len(dids), 150):
            devs.update(self._device_list_page(dids[i:i + 150]))
        try:
            devs.update(self._device_list_page([]))
        except Exception:
            pass
        return devs

    def get_props(self, params):
        return self.post("/app/v2/miotspec/prop/get", {"datasource": 1, "params": params})

    def set_props(self, params):
        return self.post("/app/v2/miotspec/prop/set", {"params": params}, timeout=15)


def is_linp_panel(d):
    """仅领普触屏面板（带屏幕的 S2 系列），普通开关/传感器/窗帘不列。"""
    model = (d.get("model") or "")
    name = d.get("name") or ""
    return model == "linp.switch.s2dw3" or "s2dw" in model or ("触屏开关" in name and model.startswith("linp"))


def lan_ip():
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect(("8.8.8.8", 80))
        ip = s.getsockname()[0]
        s.close()
        if ip and not ip.startswith("127."):
            return ip
    except Exception:
        pass
    return socket.gethostbyname(socket.gethostname())


# ---------------- 自签证书 + 主题 HTTPS 服务 ----------------

def _cert_via_cryptography(ip):
    """无 openssl 时用 cryptography 库生成自签证书（PyInstaller 打包内置）。"""
    try:
        import datetime, ipaddress
        from cryptography import x509
        from cryptography.x509.oid import NameOID
        from cryptography.hazmat.primitives import hashes, serialization
        from cryptography.hazmat.primitives.asymmetric import rsa
        key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
        name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, ip)])
        cert = (x509.CertificateBuilder().subject_name(name).issuer_name(name)
                .public_key(key.public_key()).serial_number(x509.random_serial_number())
                .not_valid_before(datetime.datetime.now(datetime.timezone.utc))
                .not_valid_after(datetime.datetime.now(datetime.timezone.utc) + datetime.timedelta(days=3650))
                .add_extension(x509.SubjectAlternativeName([x509.IPAddress(ipaddress.ip_address(ip))]), critical=False)
                .sign(key, hashes.SHA256()))
        open(CERT_FILE, "wb").write(cert.public_bytes(serialization.Encoding.PEM))
        open(KEY_FILE, "wb").write(key.private_bytes(
            serialization.Encoding.PEM, serialization.PrivateFormat.TraditionalOpenSSL,
            serialization.NoEncryption()))
        print("[theme] 已用 cryptography 生成自签证书")
        return True
    except Exception as e:
        print("[theme] cryptography 发证失败:", e)
        return False


def ensure_cert(ip):
    if os.path.exists(CERT_FILE) and os.path.exists(KEY_FILE):
        try:
            out = subprocess.run(["openssl", "x509", "-in", CERT_FILE, "-noout", "-text"],
                                 capture_output=True, text=True, timeout=10).stdout
            if ip in out:
                return True
        except Exception:
            pass
    exe = shutil.which("openssl")
    if not exe:
        # 常见 Windows 路径兜底（Git Bash 自带的 openssl）
        for cand in (r"C:\Program Files\Git\usr\bin\openssl.exe",
                     r"C:\ucrt64\bin\openssl.exe"):
            if os.path.exists(cand):
                exe = cand
                break
    if not exe:
        return _cert_via_cryptography(ip)
    try:
        env = dict(os.environ)
        env["MSYS_NO_PATHCONV"] = "1"  # Git Bash 下避免 /CN= 被转成路径
        subprocess.run([exe, "req", "-x509", "-newkey", "rsa:2048", "-nodes",
                        "-keyout", KEY_FILE, "-out", CERT_FILE, "-days", "3650",
                        "-subj", f"/CN={ip}", "-addext", f"subjectAltName=IP:{ip}"],
                       check=True, capture_output=True, timeout=60, env=env)
        return os.path.exists(CERT_FILE)
    except Exception as e:
        print("openssl 发证失败，改用 cryptography:", e)
        return _cert_via_cryptography(ip)


class ThemeHandler(BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path.split("?")[0] != "/theme.bin" or not os.path.exists(THEME_FILE):
            self.send_response(404); self.end_headers(); return
        data = open(THEME_FILE, "rb").read()
        self.send_response(200)
        self.send_header("Content-Type", "application/octet-stream")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)
        print(f"[theme] {self.client_address[0]} 拉取 theme.bin {len(data)}B", flush=True)

    def log_message(self, *a):
        pass


_theme_server = None


def start_theme_server(ip):
    global _theme_server
    if _theme_server is not None:
        return True
    if not ensure_cert(ip):
        return False
    try:
        srv = ThreadingHTTPServer(("0.0.0.0", THEME_PORT), ThemeHandler)
    except OSError as e:
        print(f"[theme] 端口 {THEME_PORT} 启动失败: {e}")
        return False
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.load_cert_chain(CERT_FILE, KEY_FILE)
    srv.socket = ctx.wrap_socket(srv.socket, server_side=True)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    _theme_server = srv
    print(f"[theme] HTTPS 主题服务 https://{ip}:{THEME_PORT}/theme.bin")
    return True


theme_lock = threading.Lock()
theme_ready = False


# 同地址重复推送时用于中转切换的官方主题（设备实测可持久化）
OFFICIAL_THEME_URL = "https://s2dw.ks3-cn-shanghai.ksyuncs.com/v1/hy/theme.bin"


def theme_url(ip):
    return f"https://{ip}:{THEME_PORT}/theme.bin"


# ---------------- UI 服务 ----------------
def extract_code(payload):
    """接受粘贴的整条跳转网址，或单独的 code 值。"""
    if not payload:
        return None
    text = str(payload).strip()
    if "code=" in text:
        q = urllib.parse.parse_qs(urllib.parse.urlparse(text).query)
        vals = q.get("code")
        if vals:
            return vals[0]
    return text.split()[0] if text else None


class UIHandler(BaseHTTPRequestHandler):
    def _json(self, obj, status=200):
        body = json.dumps(obj, ensure_ascii=False).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _body(self):
        n = int(self.headers.get("Content-Length") or 0)
        return self.rfile.read(n) if n else b""

    def do_GET(self):
        path = urllib.parse.urlparse(self.path).path
        if path in ("/", "/index.html"):
            p = INDEX_FILE
            if not os.path.exists(p):
                self.send_response(404); self.end_headers(); return
            data = open(p, "rb").read()
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers(); self.wfile.write(data)
            return
        if path == "/api/status":
            return self._json({
                "mode": "local",
                "logged_in": os.path.exists(TOKEN_FILE),
                "has_theme": os.path.exists(THEME_FILE),
                "theme_size": os.path.getsize(THEME_FILE) if os.path.exists(THEME_FILE) else 0,
                "lan_ip": lan_ip(),
                "theme_url": theme_url(lan_ip()),
            })
        if path == "/api/auth_url":
            st = load_state()
            params = {"redirect_uri": REDIRECT_URI, "client_id": int(CLIENT_ID),
                      "response_type": "code", "device_id": st["device_id"],
                      "state": st["state"], "skip_confirm": True}
            return self._json({"url": f"{AUTH_URL}?{urllib.parse.urlencode(params)}"})
        if path == "/api/devices":
            if not os.path.exists(TOKEN_FILE):
                return self._json({"error": "not_logged_in"}, 401)
            try:
                devs = Cloud().list_all_devices()
            except Exception as e:
                return self._json({"error": str(e)}, 500)
            panels = []
            for did, d in sorted(devs.items()):
                if not is_linp_panel(d):
                    continue
                extra = d.get("extra") or {}
                panels.append({
                    "did": did, "name": d.get("name"), "model": d.get("model"),
                    "localip": d.get("localip"), "mac": d.get("mac"),
                    "online": bool(d.get("isOnline")), "rssi": d.get("rssi"),
                    "fw_version": extra.get("fw_version"),
                    "current_theme": None,
                })
            # 附带当前主题地址（读失败不阻断列表）
            try:
                c = Cloud()
                for p in panels:
                    try:
                        r = c.get_props([{"did": p["did"], "siid": 11, "piid": 7}])
                        p["current_theme"] = r[0].get("value") if r else None
                    except Exception:
                        pass
            except Exception:
                pass
            return self._json({"devices": panels, "total_all": len(devs)})
        self.send_response(404); self.end_headers()

    def do_POST(self):
        path = urllib.parse.urlparse(self.path).path
        try:
            if path == "/api/login":
                payload = json.loads(self._body().decode() or "{}")
                code = extract_code(payload.get("code_url") or payload.get("code"))
                if not code:
                    return self._json({"error": "no_code"}, 400)
                get_token_by_code(code)
                return self._json({"ok": True})
            if path == "/api/theme":
                with theme_lock:
                    data = self._body()
                    # 兼容浏览器用 FormData 上传（取 file 字段原始字节的简单解析）
                    if data[:2] == b"--" or b"theme.bin" in data[:4096] and b"multipart" in (self.headers.get("Content-Type") or "").encode():
                        # 用 cgi 风格的最小解析：找文件体边界
                        boundary = ("--" + (self.headers.get("Content-Type", "").split("boundary=")[-1].strip())).encode()
                        parts = data.split(boundary)
                        for part in parts:
                            if b"theme.bin" in part[:512]:
                                body = part.split(b"\r\n\r\n", 1)[-1]
                                if body.endswith(b"\r\n"):
                                    body = body[:-2]
                                data = body
                                break
                    if len(data) < 100:
                        return self._json({"error": "theme_too_small"}, 400)
                    open(THEME_FILE, "wb").write(data)
                return self._json({"ok": True, "size": len(data)})
            if path == "/api/push":
                payload = json.loads(self._body().decode() or "{}")
                dids = payload.get("dids") or []
                custom_url = (payload.get("url") or "").strip() or None
                if not os.path.exists(TOKEN_FILE):
                    return self._json({"error": "not_logged_in"}, 401)
                if not dids:
                    return self._json({"error": "no_devices"}, 400)
                ip = lan_ip()
                url = custom_url
                if not url:
                    if not os.path.exists(THEME_FILE):
                        return self._json({"error": "no_theme_upload_first"}, 400)
                    if not start_theme_server(ip):
                        return self._json({"error": "cert_failed_deploy_pages_or_install_openssl"}, 500)
                    url = theme_url(ip)
                cloud = Cloud()
                results = []
                for did in dids:
                    entry = {"did": str(did), "url": url}
                    try:
                        # 同地址重复推送时开关不会重新下载（主题值没变），
                        # 先切到官方主题并确认落地，再切回本机地址强制重拉
                        try:
                            got0 = cloud.get_props([{"did": str(did), "siid": 11, "piid": 7}])
                            cur = got0[0].get("value") if got0 else None
                        except Exception:
                            cur = None
                        if cur == url:
                            entry["note"] = "同地址强制刷新（切换官方主题后重推）"
                            try:
                                cloud.set_props([{"did": str(did), "siid": 11, "piid": 7, "value": OFFICIAL_THEME_URL}])
                                for _ in range(5):
                                    time.sleep(2)
                                    got = cloud.get_props([{"did": str(did), "siid": 11, "piid": 7}])
                                    if got and got[0].get("value") == OFFICIAL_THEME_URL:
                                        break
                            except Exception:
                                pass  # 切官方失败也继续直推本机地址
                        r = cloud.set_props([{"did": str(did), "siid": 11, "piid": 7, "value": url}])
                        entry["set_result"] = r
                        # 回读确认是否被设备回滚
                        confirmed = False
                        last = None
                        for _ in range(6):
                            time.sleep(3)
                            got = cloud.get_props([{"did": str(did), "siid": 11, "piid": 7}])
                            last = got[0].get("value") if got else None
                            if last == url:
                                confirmed = True
                                break
                        entry["ok"] = confirmed
                        entry["final_value"] = last
                        if not confirmed:
                            entry["detail"] = "设备回滚了主题地址（多为文件超约 100KB 上限）"
                    except Exception as e:
                        entry["ok"] = False
                        entry["detail"] = str(e)
                    results.append(entry)
                return self._json({"ok": True, "results": results})
            return self._json({"error": "not_found"}, 404)
        except Exception as e:
            return self._json({"error": str(e)}, 500)

    def log_message(self, *a):
        pass


class CaptureHandler(BaseHTTPRequestHandler):
    """homeassistant.local 解析到本机时，自动接住 OAuth 跳转（可选，失败不影响粘贴模式）。"""
    def do_GET(self):
        q = urllib.parse.parse_qs(urllib.parse.urlparse(self.path).query)
        code = (q.get("code") or [None])[0]
        body = "<meta charset=utf-8><h2>小米授权完成</h2><p>可以关闭此页回本地页面。</p>".encode()
        self.send_response(200)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers(); self.wfile.write(body)
        if code:
            try:
                get_token_by_code(code)
                print("[auth] 已通过 8123 捕获自动登录")
            except Exception as e:
                print("[auth] 捕获换 token 失败:", e)

    def log_message(self, *a):
        pass



def ensure_hosts_entry():
    """Windows: 把 homeassistant.local 指到 127.0.0.1，使 OAuth 跳转能被 8123 捕获自动登录。
    需要管理员(UAC)时弹一次确认；用户拒绝则回落到「粘贴网址」方式，不阻断使用。"""
    if os.name != "nt":
        return False
    hosts = r"C:\Windows\System32\drivers\etc\hosts"
    try:
        cur = open(hosts, encoding="utf-8", errors="ignore").read()
        if "homeassistant.local" in cur:
            return True
    except Exception:
        pass
    try:
        with open(hosts, "a", encoding="ascii") as f:
            f.write("\n127.0.0.1 homeassistant.local\n")
        print("[auth] hosts 已写入 homeassistant.local -> 127.0.0.1")
        return True
    except Exception:
        pass
    # 提权写入（弹 UAC）
    try:
        ps1 = os.path.join(DATA_DIR, "_add_hosts.ps1")
        open(ps1, "w", encoding="ascii").write(
            "Add-Content -Path 'C:\\Windows\\System32\\drivers\\etc\\hosts' "
            "-Value '127.0.0.1 homeassistant.local' -Encoding Ascii\n")
        r = subprocess.run(["powershell.exe", "-NoProfile", "-Command",
                            f"Start-Process powershell -Verb RunAs -Wait -ArgumentList '-NoProfile','-File','{ps1}'"],
                           timeout=120)
        cur = open(hosts, encoding="utf-8", errors="ignore").read()
        if "homeassistant.local" in cur:
            print("[auth] hosts 已写入（提权）")
            return True
    except Exception as e:
        print("[auth] hosts 提权写入失败/已取消，可用粘贴网址登录:", e)
    return False


def main():
    if (FROZEN or "--auto-hosts" in sys.argv) and not os.environ.get("LINPTECH_NO_AUTO_HOSTS"):
        threading.Thread(target=ensure_hosts_entry, daemon=True).start()
    ip = lan_ip()
    ui = ThreadingHTTPServer(("127.0.0.1", UI_PORT), UIHandler)
    threading.Thread(target=ui.serve_forever, daemon=True).start()
    try:
        cap = ThreadingHTTPServer(("0.0.0.0", CAPTURE_PORT), CaptureHandler)
        threading.Thread(target=cap.serve_forever, daemon=True).start()
        print(f"[auth] 8123 捕获已开（homeassistant.local 指向本机时自动登录）")
    except OSError as e:
        print(f"[auth] 8123 捕获未开（端口占用或无权限，可用粘贴网址方式）: {e}")
    if os.path.exists(THEME_FILE):
        start_theme_server(ip)
    url = f"http://127.0.0.1:{UI_PORT}/"
    print(f"一键页面：{url}")
    print(f"主题直链（设备拉取）：{theme_url(ip)}")
    try:
        if "--no-browser" not in sys.argv:
            webbrowser.open(url)
    except Exception:
        pass
    try:
        while True:
            time.sleep(3600)
    except KeyboardInterrupt:
        print("退出")


if __name__ == "__main__":
    main()
