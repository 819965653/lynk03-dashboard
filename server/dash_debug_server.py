#!/usr/bin/env python3
"""领克03仪表远程调试服务：App 主动上报诊断，网页查看并下发指令。
纯标准库，HTTP 轮询（App 每 2 秒 POST 一次，响应带待执行指令）。
鉴权：请求头 X-Token 必须等于环境变量 DASH_TOKEN。
"""
import json, os, time, socket, threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from collections import deque

TOKENS = [t for t in os.environ.get("DASH_TOKEN", "").split(",") if t]
PORT = int(os.environ.get("DASH_PORT", "8080"))
state = {"report": None, "report_at": 0, "commands": deque(), "log": deque(maxlen=200), "shell_queue": deque(), "shell_results": []}

PAGE = """<!doctype html><html lang=zh><meta charset=utf-8>
<meta name=viewport content="width=device-width,initial-scale=1">
<title>领克03仪表远程调试</title>
<style>body{background:#0a0e16;color:#dbe7f5;font-family:sans-serif;margin:16px}
button{background:#105cb4;color:#fff;border:0;border-radius:10px;padding:14px 20px;font-size:17px;margin:4px}
pre{background:#121a28;border:1px solid #26364e;border-radius:12px;padding:16px;white-space:pre-wrap;word-break:break-all}
h2{margin:18px 0 6px}.dim{color:#8fa8c4}</style>
<h1>领克03仪表远程调试</h1>
<div id=meta class=dim>等待车机上报…</div>
<div>
<button onclick="cmd('start')">▶ 开始投影</button>
<button onclick="cmd('stop')">■ 停止投影</button>
<button onclick="cmd('refresh')">刷新状态</button>
</div>
<h2>信号诊断</h2><pre id=diag>无数据</pre>
<h2>设备 / 副屏</h2><pre id=info>无数据</pre>
<h2>远程 Shell</h2>
<input id=sh style="width:75%;padding:12px" placeholder="id">
<button onclick="shell()">执行</button>
<pre id=shout></pre>
<h2>日志</h2><pre id=log></pre>
<script>
const token=new URLSearchParams(location.search).get('token')||localStorage.getItem('t')||prompt('输入调试 token');
localStorage.setItem('t',token);
async function shell(){const v=document.getElementById('sh').value;await fetch('/api/shell',{method:'POST',headers:{'X-Token':token,'Content-Type':'application/json'},body:JSON.stringify({cmd:v})});}
async function cmd(c){await fetch('/api/cmd',{method:'POST',headers:{'X-Token':token,'Content-Type':'application/json'},body:JSON.stringify({cmd:c})});}
async function tick(){
 try{
  const r=await fetch('/api/state',{headers:{'X-Token':token}}); const s=await r.json();
  if(s.report){
    const age=Math.round(Date.now()/1000-s.report_at);
    meta.textContent=`设备 ${s.report.device||''} · 投影 ${s.report.projecting?'中':'未开启'} · ${age} 秒前上报`;
    diag.textContent=s.report.diagnostics||'无';
    info.textContent=s.report.info||'无';
  }
  log.textContent=(s.log||[]).join('\\n');shout.textContent=(s.shell_results||[]).map(x=>'$ '+x.cmd+'\\n'+x.output).join('\\n---\\n');
 }catch(e){meta.textContent='连接服务失败: '+e}
}
setInterval(tick,1000);tick();
</script></html>"""

class H(BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def _auth(self):
        return self.headers.get("X-Token") in TOKENS
    def _send(self, code, body, ctype="application/json"):
        b = body if isinstance(body, bytes) else body.encode()
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(b)))
        self.end_headers()
        self.wfile.write(b)
    def do_GET(self):
        if self.path == "/" or self.path.startswith("/?"):
            return self._send(200, PAGE, "text/html; charset=utf-8")
        if self.path == "/download/app.apk":
            if not self._auth(): return self._send(401, '{"error":"bad token"}')
            try:
                with open("/opt/dash-debug/app.apk", "rb") as f: data = f.read()
            except Exception: return self._send(404, '{"error":"no apk"}')
            return self._send(200, data, "application/vnd.android.package-archive")
        if self.path == "/api/state":
            if not self._auth(): return self._send(401, '{"error":"bad token"}')
            return self._send(200, json.dumps({
                "report": state["report"], "report_at": state["report_at"],
                "log": list(state["log"]), "shell_results": state["shell_results"][-20:]}))
        return self._send(404, '{"error":"not found"}')
    def do_POST(self):
        if not self._auth(): return self._send(401, '{"error":"bad token"}')
        try:
            data = json.loads(self.rfile.read(int(self.headers.get("Content-Length", 0))) or b"{}")
        except Exception:
            return self._send(400, '{"error":"bad json"}')
        if self.path == "/api/report":
            state["report"] = data
            state["report_at"] = time.time()
            for line in (data.get("log") or []):
                state["log"].append(line)
            cmds = list(state["commands"]); state["commands"].clear()
            upd = None
            try:
                with open("/opt/dash-debug/update.json") as f: upd = json.load(f)
                if int(upd.get("versionCode", 0)) <= int(data.get("versionCode", 0)): upd = None
            except Exception: upd = None
            shell = list(state["shell_queue"]); state["shell_queue"].clear()
            if data.get("shell_results"):
                state["shell_results"].extend(data["shell_results"])
                state["shell_results"] = state["shell_results"][-50:]
            return self._send(200, json.dumps({"commands": cmds, "update": upd, "shell": shell}))
        if self.path == "/api/shell":
            if not self._auth(): return self._send(401, '{"error":"bad token"}')
            pass  # data already parsed above
            cmd = str(data.get("cmd", "")).strip()
            if not cmd: return self._send(400, '{"error":"empty cmd"}')
            state["shell_queue"].append(cmd)
            return self._send(200, '{"ok":true,"queued":true}')
        if self.path == "/api/cmd":
            c = data.get("cmd")
            if c in ("start", "stop", "refresh"):
                state["commands"].append(c)
                state["log"].append(f"[{time.strftime('%H:%M:%S')}] 下发指令: {c}")
                return self._send(200, '{"ok":true}')
            return self._send(400, '{"error":"unknown cmd"}')
        return self._send(404, '{"error":"not found"}')


# ---- ADB reverse tunnel ----
# App connects outbound to :8082 (auth line = token), waits for "CONNECT".
# adb client connects to 127.0.0.1:15555 on this server; bytes are bridged
# app <-> adb client, app relays to head-unit adbd 127.0.0.1:5555.
_tunnel_app = {"sock": None}
def _relay(a, b):
    try:
        while True:
            data = a.recv(65536)
            if not data: break
            b.sendall(data)
    except Exception: pass
    for x in (a, b):
        try: x.shutdown(socket.SHUT_RDWR)
        except Exception: pass
def _tunnel_app_listener():
    srv = socket.socket(); srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    srv.bind(("0.0.0.0", 8082)); srv.listen(5)
    while True:
        conn, _ = srv.accept()
        try:
            conn.settimeout(10)
            auth = b""
            while not auth.endswith(b"\n") and len(auth) < 200:
                chunk = conn.recv(1)
                if not chunk: break
                auth += chunk
            if auth.decode(errors="ignore").strip() not in TOKENS:
                conn.close(); continue
            conn.settimeout(None)
            old = _tunnel_app["sock"]
            if old:
                try: old.close()
                except Exception: pass
            _tunnel_app["sock"] = conn
        except Exception:
            try: conn.close()
            except Exception: pass
def _tunnel_adb_listener():
    srv = socket.socket(); srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    srv.bind(("127.0.0.1", 15555)); srv.listen(5)
    while True:
        client, _ = srv.accept()
        app = _tunnel_app["sock"]
        if app is None:
            client.close(); continue
        try:
            app.sendall(b"CONNECT\n")
        except Exception:
            _tunnel_app["sock"] = None; client.close(); continue
        t1 = threading.Thread(target=_relay, args=(client, app), daemon=True)
        t2 = threading.Thread(target=_relay, args=(app, client), daemon=True)
        t1.start(); t2.start()
        t1.join(); t2.join()
        _tunnel_app["sock"] = None
        try: client.close()
        except Exception: pass
        try: app.close()
        except Exception: pass

if __name__ == "__main__":
    print(f"dash debug server on :{PORT}", flush=True)
    threading.Thread(target=_tunnel_app_listener, daemon=True).start()
    threading.Thread(target=_tunnel_adb_listener, daemon=True).start()
    ThreadingHTTPServer(("0.0.0.0", PORT), H).serve_forever()
