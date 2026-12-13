"""One fixed synthetic test destination. Never forwards, resolves or connects to any other service."""
import base64
from collections import Counter
import contextlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from pathlib import Path
import re
import socketserver
import ssl
import threading
from urllib.parse import quote

from guard import verify, require

IP = "203.0.113.42"
DEST = bytes([203, 0, 113, 42]) + (18080).to_bytes(2, "big")
AUTHORITY = "10.0.2.2:18443"
PROFILE = "https://" + AUTHORITY + "/sub/qa"
NODES = {"NL": (19001, "🇳🇱 Буран · Основной"), "FI": (19002, "🇫🇮 Ледокол · Резерв"), "KZ": (19003, "🇰🇿 Ирбис · Южный")}


class State:
    def __init__(self):
        self.mode = "active"
        self.down = False
        self.counts = Counter()
        self.seen = {}
        self.outages = {}
        self.lock = threading.Lock()

    def mark(self, what):
        with self.lock:
            self.counts[what] += 1

    def contract(self, method, path):
        if method=="POST" and path in ("/app/api/v1/device","/app/api/v1/status"):
            self.mark(("status", self.mode))
            if self.mode == "status503":
                return 503, {"ok":False}
            state = self.mode if self.mode in ("expired","blocked","device_limit","relogin") else "active"
            value = {"ok":True,"status":{"state":state,"app_only":True,"paid":False,
                                        "days_left":7, "link":PROFILE if state=="active" else ""}}
            if path.endswith("/device"):
                value["token"] = "qa-device-not-a-real-session"
            return 200, value
        if method=="GET" and path=="/sub/qa":
            self.mark(("sub", self.mode))
            if self.mode == "sub503":
                return 503, b""
            if self.mode == "refused":
                return 200, base64.b64encode(("socks://127.0.0.1:1#" + quote("🔒 Ключ не принят") + "\n").encode())
            lines = [f"socks://10.0.2.2:{p}#{quote(label)}" for p,label in NODES.values()]
            return 200, base64.b64encode(("\n".join(lines)+"\n").encode())
        if path=="/app/api/v1/nodes/rank":
            return 200, {"ok":True,"nodes":[]}
        if path=="/app/api/me":
            return 200, {"ok":True,"status":"active","plans":[]}
        if path=="/app/season.json":
            return 200, {"on":False}
        if path=="/app/api/v1/telemetry":
            return 200, {"ok":True,"accepted":False}
        return 404, {"ok":False}

    def answer(self, node, first):
        if self.down and node=="KZ":
            attempt=re.fullmatch(r"GET /probe/([0-9a-f]{32}) HTTP/1\.[01]", first)
            if attempt:
                with self.lock:
                    self.outages[attempt[1]]=node
            return None
        if first in ("GET /check HTTP/1.1","GET /check HTTP/1.0"):
            return b""
        if first in ("GET /bulk HTTP/1.1","GET /bulk HTTP/1.0"):
            return b"x"*131072
        m=re.fullmatch(r"GET /probe/([0-9a-f]{32}) HTTP/1\.[01]", first)
        if not m:
            return None
        with self.lock:
            if m[1] in self.seen:
                return None
            self.seen[m[1]] = node
        return ("SCQA:"+m[1]+":"+node).encode()


class Api(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def handle_api(self):
        self.connection.settimeout(4)
        size=int(self.headers.get("Content-Length","0"))
        if self.headers.get("Host")!=AUTHORITY or not 0<=size<=65536 or "?" in self.path:
            self.send_error(400)
            return
        if size:
            self.rfile.read(size)  # discard; do not log identifiers or secrets
        code, body=self.server.state.contract(self.command,self.path)
        kind="text/plain" if isinstance(body,bytes) else "application/json"
        data=body if isinstance(body,bytes) else json.dumps(body).encode()
        self.send_response(code)
        self.send_header("Content-Type",kind)
        self.send_header("Content-Length",str(len(data)))
        self.send_header("Connection","close")
        self.end_headers()
        self.wfile.write(data)

    do_GET=handle_api
    do_POST=handle_api


class Endpoint(socketserver.StreamRequestHandler):
    """Emulate just the fixed output expected by the app; no outbound socket or relay is implemented."""
    def handle(self):
        try:
            self.request.settimeout(3)
            if self.rfile.read(3)!=bytes([5,1,0]):
                return
            self.wfile.write(bytes([5,0]))
            if self.rfile.read(10)!=bytes([5,1,0,1])+DEST:
                self.wfile.write(bytes([5,2,0,1,0,0,0,0,0,0]))
                return
            self.wfile.write(bytes([5,0,0,1,127,0,0,1,0,1]))
            first=self.rfile.readline(130).decode("ascii").strip()
            for _ in range(32):
                if self.rfile.readline(1024) in (b"\r\n",b"\n"):
                    break
            else:
                return
            body=self.server.state.answer(self.server.node,first)
            if body is None:
                return
            status="200 OK" if body else "204 No Content"
            self.wfile.write((f"HTTP/1.1 {status}\r\nContent-Length: {len(body)}\r\nConnection: close\r\n\r\n").encode()+body)
        except (OSError,ValueError):
            return


@contextlib.contextmanager
def serve(tls):
    verify()
    state=State()
    ctx=ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.load_cert_chain(tls/"leaf.pem", tls/"leaf.key")
    with contextlib.ExitStack() as stack:
        servers=[]
        for node,(port,_) in NODES.items():
            s=stack.enter_context(socketserver.ThreadingTCPServer(("127.0.0.1",port),Endpoint))
            s.daemon_threads=True
            s.node=node
            servers.append(s)
        a=stack.enter_context(ThreadingHTTPServer(("127.0.0.1",18443),Api))
        a.socket=ctx.wrap_socket(a.socket,server_side=True)
        servers.append(a)
        for s in servers:
            s.state=state
            threading.Thread(target=s.serve_forever,daemon=True).start()
            stack.callback(s.shutdown)
        verify(True)
        yield state
