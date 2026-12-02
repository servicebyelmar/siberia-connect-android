"""HTTP-обвязка тестового контура «Свои» (stdlib). Запуск: python svoi_server.py --port 8099 --test

Маршруты (как в клиентах):
  POST /app/api/v1/svoi/tv/<op>   X-App-Token       — ТВ: help state probe cancel consent apply report
  POST /app/api/svoi/<op>          X-Init-Data      — Mini App (в --test допускается X-Test-User: <telegram id>)
  POST /bot/<op>                   X-Bot-Secret     — действия бота: invite_preview invite_accept bind_preview bind
  POST /billing/event              X-Sig (HMAC)     — платёжное событие тестового провайдера
  POST /test/<op>                  только --test    — pair_start, sink, clock, flag, pilot, main_exp, metrics, order_pay
Секреты задаются переменными окружения SVOI_BOT_TOKEN, SVOI_BOT_SECRET, SVOI_BILLING_SECRET (значения не печатаются).
"""
import argparse
import hashlib
import hmac
import json
import os
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from svoi_core import Svoi, SvoiError, verify_init_data


class Env:
    """Тестовое окружение: управляемое время, приёмник уведомлений «бота», настраиваемая основная подписка и каталог узлов."""

    def __init__(self, db=":memory:"):
        self.offset = 0
        self.sink = []
        self.main = {}
        self.nodes = ["Тайга", "Лёд", "Ирбис – Южный"]
        self.names = {}
        self.svoi = Svoi(db, clock=lambda: time.time() + self.offset, main_exp=lambda u: self.main.get(u, 0),
                         catalog=lambda u: list(self.nodes), name_of=lambda u: self.names.get(u, "Организатор"),
                         notify=lambda chat, text, link=None: self.sink.append({"chat": chat, "text": text, "link": link}),
                         billing_secret=os.environ.get("SVOI_BILLING_SECRET", "test-billing"))


def make_handler(env: Env, test_mode: bool):
    s = env.svoi
    bot_token = os.environ.get("SVOI_BOT_TOKEN", "")
    bot_secret = os.environ.get("SVOI_BOT_SECRET", "test-bot")

    class Hd(BaseHTTPRequestHandler):
        def log_message(self, *a):          # в логах нет токенов, кодов и тел запросов
            pass

        def _send(self, code, obj):
            raw = json.dumps(obj, ensure_ascii=False).encode()
            self.send_response(code)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(raw)))
            self.end_headers()
            self.wfile.write(raw)

        def do_POST(self):
            n = int(self.headers.get("Content-Length") or 0)
            raw = self.rfile.read(n) if n else b""
            try:
                body = json.loads(raw or b"{}")
            except ValueError:
                return self._send(400, {"ok": False, "error": "json"})
            try:
                self._send(200, self.route(self.path.split("?")[0], body, raw))
            except SvoiError as e:
                self._send(e.code, {"ok": False, "error": e.msg})
            except Exception:
                self._send(500, {"ok": False, "error": "internal"})

        def route(self, p, b, raw):
            h = self.headers
            if p.startswith("/app/api/v1/svoi/tv/"):
                op, tok = p.rsplit("/", 1)[1], h.get("X-App-Token", "")
                rid = b.get("id")
                return {"help": lambda: s.tv_help(tok, b), "state": lambda: s.tv_state(tok, rid),
                        "probe": lambda: s.tv_probe(tok, rid, b.get("probe")), "cancel": lambda: s.tv_cancel(tok, rid),
                        "consent": lambda: s.tv_consent(tok, rid, b.get("prop_id"), b.get("decision")),
                        "apply": lambda: s.tv_apply(tok, rid, b.get("consent_id")),
                        "report": lambda: s.tv_report(tok, rid, b.get("consent_id"), b.get("outcome")),
                        "pair_start": lambda: s.tv_pair_start(tok, str(b.get("label", "Android TV")))}[op]()
            if p.startswith("/app/api/svoi/"):
                op = p.rsplit("/", 1)[1]
                uid = None
                if h.get("X-Init-Data"):
                    u = verify_init_data(h["X-Init-Data"], bot_token)
                    uid = u and u.get("id")
                elif test_mode and h.get("X-Test-User"):
                    uid = int(h["X-Test-User"])
                if not uid:
                    raise SvoiError(401, "initData")
                return {"info": lambda: s.info(uid), "buy": lambda: s.buy(uid), "invite_new": lambda: s.invite_new(uid),
                        "invite_rm": lambda: s.invite_rm(uid, b.get("id")), "seat_rm": lambda: s.seat_rm(uid, b.get("id")),
                        "rel_leave": lambda: s.rel_leave(uid, b.get("seat_id")), "req": lambda: s.req(uid, b.get("id")),
                        "recheck": lambda: s.recheck(uid, b.get("id")), "propose": lambda: s.propose(uid, b.get("id"), b.get("node")),
                        "support": lambda: s.support(uid)}[op]()
            if p.startswith("/bot/"):
                if not hmac.compare_digest(h.get("X-Bot-Secret", ""), bot_secret):
                    raise SvoiError(401, "bot")
                op, uid = p.rsplit("/", 1)[1], int(b.get("uid", 0))
                return {"invite_preview": lambda: s.bot_invite_preview(uid, b["token"]),
                        "invite_accept": lambda: s.bot_accept_invite(uid, b.get("name", ""), b["token"]),
                        "bind_preview": lambda: s.bot_bind_preview(uid, b["code"]),
                        "bind": lambda: s.bot_bind_tv(uid, b["code"], b.get("tv_name", ""))}[op]()
            if p == "/billing/event":
                return s.billing_event(raw, h.get("X-Sig", ""))
            if test_mode and p.startswith("/test/"):
                op = p.rsplit("/", 1)[1]
                if op == "pair_start":
                    return s.tv_pair_start(h.get("X-App-Token", ""), str(b.get("label", "Android TV")))
                if op == "sink":
                    out, env.sink[:] = list(env.sink), []
                    return {"ok": True, "messages": out}
                if op == "clock":
                    env.offset += int(b.get("advance", 0))
                    return {"ok": True}
                if op == "flag":
                    s.set_enabled(bool(b.get("on")))
                    return {"ok": True}
                if op == "pilot":
                    s.add_pilot(int(b["uid"]), b.get("name", ""))
                    env.names[int(b["uid"])] = b.get("name", "Организатор")
                    return {"ok": True}
                if op == "main_exp":
                    env.main[int(b["uid"])] = int(time.time() + env.offset) + int(b["days"]) * 86400
                    return {"ok": True}
                if op == "metrics":
                    return {"ok": True, **s.metrics()}
                if op == "order_pay":      # имитатор провайдера: формирует подписанное событие
                    ev = json.dumps({"ext_id": b["ext_id"], "kind": b.get("kind", "succeeded"), "order_id": b["order_id"],
                                     "amount": b.get("amount", 99)}).encode()
                    sig = hmac.new(s.billing_secret.encode(), ev, hashlib.sha256).hexdigest()
                    return s.billing_event(ev, sig)
            raise SvoiError(404, "route")

    return Hd


def serve(env, port, test_mode, host="127.0.0.1"):
    srv = ThreadingHTTPServer((host, port), make_handler(env, test_mode))
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    return srv


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--port", type=int, default=8099)
    ap.add_argument("--host", default="127.0.0.1")
    ap.add_argument("--db", default=":memory:")
    ap.add_argument("--test", action="store_true")
    a = ap.parse_args()
    serve(Env(a.db), a.port, a.test, a.host)
    print(f"svoi test contour on {a.host}:{a.port} test={a.test}", flush=True)
    while True:
        time.sleep(3600)
