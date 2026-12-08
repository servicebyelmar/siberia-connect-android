#!/usr/bin/env python3
"""Изолированный backend для e2e (08.12.2026): подменяет API, канал обновлений и подписку Siberia Connect в CI.

Никаких обращений к боевым серверам: DNS эмулятора ведёт наши домены сюда (dnsmasq), боевые адреса закрыты iptables.
Данные синтетические: один тестовый «аккаунт», ключ — на собственный Xray раннера.

  python3 mock_backend.py <каталог> <cert.pem> <key.pem>
Каталог: channel.json (что отдавать как version.json), apk/ (файлы), requests.jsonl (журнал запросов), cut.txt (сколько
байт отдать при ПЕРВОЙ полной загрузке перед обрывом; 0 — без обрыва), rate.txt (байт/с при отдаче APK; 0 — без лимита).
"""
import hashlib, json, os, ssl, sys, threading, time, uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

ROOT, CERT, KEY = sys.argv[1], sys.argv[2], sys.argv[3]
VLESS_UUID = os.environ.get("E2E_VLESS_UUID", "6f0c1a2e-0000-4000-8000-00000000e2e0")
XRAY_PORT = int(os.environ.get("E2E_XRAY_PORT", "10443"))
LOCK = threading.Lock()
STATE = {"cut_done": set(), "tokens": {}}


def rd(name, default=""):
    try:
        return open(os.path.join(ROOT, name), encoding="utf-8").read().strip()
    except OSError:
        return default


def log(rec):
    with LOCK, open(os.path.join(ROOT, "requests.jsonl"), "a", encoding="utf-8") as f:
        f.write(json.dumps(rec, ensure_ascii=False) + "\n")


def status_obj():
    return {"uid": 900000001, "state": "active", "message": "", "app_only": True, "days_left": 30,
            "expires_at": int(time.time()) + 30 * 86400, "paid": False, "trial_used": True,
            "link": "https://sibirapp.duckdns.org/sub/e2e-iso", "maintenance": False, "maintenance_message": ""}


class H(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *a):
        pass

    def _body(self):
        n = int(self.headers.get("Content-Length") or 0)
        raw = self.rfile.read(n) if n else b""
        try:
            return json.loads(raw or b"{}")
        except ValueError:
            return {}

    def _send(self, code, data, ctype="application/json", extra=None):
        b = data if isinstance(data, bytes) else json.dumps(data).encode()
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(b)))
        self.send_header("Cache-Control", "no-store")
        for k, v in (extra or {}).items():
            self.send_header(k, v)
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(b)

    def _rec(self, body=None, **kw):
        tok = self.headers.get("X-App-Token", "")
        r = {"t": round(time.time(), 2), "m": self.command, "host": self.headers.get("Host", ""), "path": self.path.split("?")[0],
             "ua": self.headers.get("User-Agent", "")[:120], "xver": self.headers.get("X-App-Ver", ""),
             "tok": hashlib.sha256(tok.encode()).hexdigest()[:12] if tok else "", "range": self.headers.get("Range", "")}
        if body and isinstance(body, dict):
            r["did"] = hashlib.sha256(str(body.get("did", "")).encode()).hexdigest()[:12] if body.get("did") else ""
        r.update(kw)
        log(r)

    def do_POST(self):
        b = self._body()
        p = self.path.split("?")[0]
        self._rec(b)
        if p.endswith("/v1/device") or p.endswith("/v1/activate"):
            t = "e2e-" + uuid.uuid4().hex
            log({"t": round(time.time(), 2), "event": "issued", "tok": hashlib.sha256(t.encode()).hexdigest()[:12],
                 "did": hashlib.sha256(str(b.get("did", "")).encode()).hexdigest()[:12]})
            return self._send(200, {"ok": True, "token": t, "code": "E2E-ISO", "status": status_obj()})
        if p.endswith("/v1/status"):
            return self._send(200, {"ok": True, "status": status_obj()})
        if p.endswith("/v1/nodes/rank"):
            return self._send(200, {"ok": True, "nodes": [], "rank": []})
        if p.startswith("/app/api/"):
            return self._send(200, {"ok": True})
        return self._send(404, {"ok": False})

    def do_HEAD(self):
        self.do_GET()

    def do_GET(self):
        p = self.path.split("?")[0]
        name = p.rsplit("/", 1)[-1]
        if p.endswith("/version.json"):
            self._rec()
            return self._send(200, rd("channel.json", "{}").encode())
        if p.startswith("/sub/"):
            self._rec()
            link = f"vless://{VLESS_UUID}@10.0.2.2:{XRAY_PORT}?encryption=none&type=tcp&security=none#E2E%20Xray"  # прямой адрес: ядро VPN может разрешать имена своим DNS мимо подмены
            import base64
            return self._send(200, base64.b64encode((link + "\n").encode()), "text/plain",
                              {"subscription-userinfo": "upload=0; download=0; total=3221225472; expire=0"})
        f = os.path.join(ROOT, "apk", name)
        if name.endswith(".apk") and os.path.isfile(f):
            return self._apk(f, name)
        if p.startswith("/app/api/v1/netrules"):
            self._rec()
            return self._send(404, {"ok": False})
        self._rec()
        return self._send(404, b"not found", "text/plain")

    def _apk(self, f, name):
        size = os.path.getsize(f)
        rng = self.headers.get("Range", "")
        start = 0
        if rng.startswith("bytes="):
            try:
                start = int(rng[6:].split("-")[0])
            except ValueError:
                start = 0
        cut = int(rd("cut.txt", "0") or 0)
        rate = int(rd("rate.txt", "0") or 0)
        first_full = start == 0 and name not in STATE["cut_done"] and cut > 0
        if first_full:
            STATE["cut_done"].add(name)
        self._rec(apk=name, start=start, cut=cut if first_full else 0)
        if start >= size:
            return self._send(416, b"", "application/octet-stream", {"Content-Range": f"bytes */{size}"})
        self.send_response(206 if start else 200)
        self.send_header("Content-Type", "application/vnd.android.package-archive")
        self.send_header("Content-Length", str(size - start))
        if start:
            self.send_header("Content-Range", f"bytes {start}-{size - 1}/{size}")
        self.send_header("Accept-Ranges", "bytes")
        self.end_headers()
        if self.command == "HEAD":
            return
        sent = 0
        limit = cut if first_full else None
        t0 = time.time()
        with open(f, "rb") as fh:
            fh.seek(start)
            while True:
                chunk = fh.read(65536)
                if not chunk:
                    break
                if limit is not None and sent + len(chunk) > limit:
                    chunk = chunk[:max(0, limit - sent)]
                try:
                    self.wfile.write(chunk)
                except OSError:
                    return
                sent += len(chunk)
                if limit is not None and sent >= limit:
                    log({"t": round(time.time(), 2), "event": "cut", "apk": name, "sent": sent})
                    self.close_connection = True
                    try:
                        self.connection.shutdown(2)
                    except OSError:
                        pass
                    return
                if rate:
                    want = sent / rate
                    el = time.time() - t0
                    if want > el:
                        time.sleep(want - el)


def serve(port):
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.load_cert_chain(CERT, KEY)
    srv = ThreadingHTTPServer(("0.0.0.0", port), H)
    srv.socket = ctx.wrap_socket(srv.socket, server_side=True)
    srv.serve_forever()


if __name__ == "__main__":
    for port in [int(x) for x in os.environ.get("MOCK_PORTS", "443,9443,2096").split(",")]:
        threading.Thread(target=serve, args=(port,), daemon=True).start()
    log({"t": time.time(), "event": "mock started", "ports": [443, 9443, 2096]})
    while True:
        time.sleep(3600)
