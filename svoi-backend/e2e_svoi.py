"""Сквозной тест «Свои» по HTTP на изолированном тестовом контуре. Запуск: python e2e_svoi.py
Реальные компоненты: серверное ядро, БД (SQLite), HTTP-маршруты, подпись платёжных событий, лимиты, сроки.
Имитация: Telegram (приёмник сообщений), платёжный провайдер, Mini App (вызовы тех же API), ТВ-клиент (Python-порт
протокола ScSvoiFlow.kt) и VPN-устройство (узлы с «исходящим адресом»; туннель «ломается» по таблице). Реальный VPN/эмулятор — не здесь.
"""
import hashlib
import hmac
import json
import socket
import sys
import time
import urllib.error
import urllib.request

from svoi_server import Env, serve

ORG, REL = 100, 200
TV_TOKEN = "e2e-tv-session-token"
RESULTS = []


def free_port():
    s = socket.socket()
    s.bind(("127.0.0.1", 0))
    p = s.getsockname()[1]
    s.close()
    return p


class Http:
    def __init__(self, base):
        self.base = base

    def post(self, path, body=None, **hdr):
        req = urllib.request.Request(self.base + path, json.dumps(body or {}).encode(), {"Content-Type": "application/json", **hdr})
        try:
            with urllib.request.urlopen(req, timeout=5) as r:
                return r.status, json.loads(r.read())
        except urllib.error.HTTPError as e:
            return e.code, json.loads(e.read() or b"{}")
        except OSError:
            return 0, None


class Helper:   # Mini App организатора
    def __init__(self, h, uid):
        self.h, self.uid = h, uid

    def call(self, op, b=None):
        return self.h.post(f"/app/api/svoi/{op}", b, **{"X-Test-User": str(self.uid)})[1]


class FakeDevice:
    """Имитация ТВ-устройства: узлы, выбранный узел, «исходящий адрес» напрямую и через туннель."""

    def __init__(self, nodes, selected, broken=()):
        self.nodes, self.sel, self.broken, self.running_, self.wifi, self.api_up = nodes, selected, set(broken), True, True, True
        self.restarts, self.last_apply_calls = 0, 0

    def egress(self, node):
        return None if node in self.broken else f"203.0.113.{10 + self.nodes.index(node)}"


class Tv:
    """Порт ScSvoiFlow.kt: те же вызовы API, тот же порядок, одна попытка применения, откат и отдельная проверка."""

    def __init__(self, h, dev):
        self.h, self.dev, self.store = h, dev, {}

    def call(self, op, b=None):
        if not self.dev.api_up:
            return 0, None
        return self.h.post(f"/app/api/v1/svoi/tv/{op}", b, **{"X-App-Token": TV_TOKEN})

    def probe(self):
        ent = lambda n: {"name": n, "ok": self.dev.egress(n) is not None, "ms": 80, "why": "" if self.dev.egress(n) else "refused"}
        return {"cur": ent(self.dev.sel), "cands": [ent(n) for n in self.dev.nodes if n != self.dev.sel]}

    def tunnel_ok(self):
        direct, tun = "198.51.100.7", self.dev.egress(self.dev.sel) if self.dev.running_ else None
        return bool(tun) and tun != direct

    def create(self):
        if not self.dev.wifi:
            return "no_network"
        if not self.dev.api_up:
            return "api_down"
        t = self.tunnel_ok()
        p = self.probe()
        vpn = "connected" if t else ("no_traffic" if self.dev.running_ else "disconnected")
        net = "ok" if t else ("tunnel_broken" if self.dev.running_ else ("node_refused" if not p["cur"]["ok"] else "unknown"))
        code, j = self.call("help", {"client_req_id": "crid-" + str(time.time_ns()), "vpn_state": vpn, "net_state": net, "probe": p})
        if code == 0:
            return "api_down"
        if j and j.get("ok"):
            self.store["req"] = j["id"]
            return "sent"
        return "refused"

    def state(self):
        c, j = self.call("state", {"id": self.store["req"]})
        return None if c == 0 else (c, j)

    def consent(self, accept):
        st = self.state()[1]["request"]
        c, j = self.call("consent", {"id": self.store["req"], "prop_id": st["prop_id"], "decision": "accept" if accept else "decline"})
        return j.get("consent_id", "") if accept and j and j.get("ok") else ""

    def apply(self, cid, crash_before_report=False):
        c, j = self.call("apply", {"id": self.store["req"], "consent_id": cid})
        if not (j and j.get("ok")):
            return "stale"
        self.dev.last_apply_calls += 1
        node, prev = j["node"], self.dev.sel
        self.store.update(phase="applying", consent=cid, node=node, prev=prev)
        self.dev.sel = node
        self.dev.restarts += 1
        new_ok = self.tunnel_ok()
        if new_ok:
            outcome = "restored"
        else:
            self.dev.sel = prev
            self.dev.restarts += 1
            outcome = "kept_prev" if self.tunnel_ok() else "unknown"
        if crash_before_report:
            return "CRASH"
        return self.report(outcome)

    def report(self, outcome):
        c, j = self.call("report", {"id": self.store["req"], "consent_id": self.store["consent"], "outcome": outcome})
        self.store.pop("phase", None)
        return j["outcome"] if j and j.get("ok") else outcome

    def recover(self):
        """После перезапуска: команда НЕ запускается повторно, только проверка состояния и отчёт."""
        if self.store.get("phase") != "applying":
            return None
        st = self.state()
        if st and st[1]["request"]["status"] != "applying":
            return st[1]["request"]["outcome"]
        if self.dev.sel == self.store["node"] and self.tunnel_ok():
            return self.report("restored")
        self.dev.sel = self.store["prev"]
        return self.report("kept_prev" if self.tunnel_ok() else "unknown")


def rec(name, ok, detail=""):
    RESULTS.append((name, ok, detail))
    print(("PASS " if ok else "FAIL ") + name + (f"  [{detail}]" if detail else ""), flush=True)


def world():
    env = Env()
    port = free_port()
    srv = serve(env, port, True)
    h = Http(f"http://127.0.0.1:{port}")
    h.post("/test/flag", {"on": True})
    h.post("/test/pilot", {"uid": ORG, "name": "Антон"})
    h.post("/test/main_exp", {"uid": ORG, "days": 90})
    return env, srv, h, Helper(h, ORG)


def onboard(h, org, pay_id="pay-1"):
    order = org.call("buy")
    rec("оплата: кнопка не активирует услугу", not org.call("info")["entitlement"]["active"])
    h.post("/test/order_pay", {"ext_id": pay_id, "order_id": order["order_id"]})
    h.post("/test/order_pay", {"ext_id": pay_id, "order_id": order["order_id"]})    # повтор события
    e = org.call("info")["entitlement"]
    rec("оплата: подтверждение активирует, повтор не удваивает срок", e["active"] and e["addon_until"] - time.time() < 31 * 86400)
    inv = org.call("invite_new")
    tok = inv["link"].split("start=svoi_")[1]
    bot = lambda op, b: h.post(f"/bot/{op}", b, **{"X-Bot-Secret": "test-bot"})
    pv = bot("invite_preview", {"uid": REL, "token": tok})[1]
    rec("приглашение: условия показаны до принятия", pv["ok"] and "Антон" in pv["org_name"] and org.call("info")["seats"] == [])
    bot("invite_accept", {"uid": REL, "name": "Мама", "token": tok})
    c, again = bot("invite_accept", {"uid": 201, "name": "Чужая", "token": tok})
    rec("приглашение: второе открытие ссылки отклонено", c == 410)
    code = h.post("/test/pair_start", {"label": "Android TV · Nvidia Shield"}, **{"X-App-Token": TV_TOKEN})[1]["code"]
    bp = bot("bind_preview", {"uid": REL, "code": code})[1]
    rec("привязка ТВ: близкий видит устройство, отдельное подтверждение", bp["ok"] and "Shield" in bp["device"])
    bot("bind", {"uid": REL, "code": code, "tv_name": "Телевизор в гостиной"})
    seat = org.call("info")["seats"][0]
    rec("привязка ТВ: организатор видит имя устройства", seat["status"] == "bound" and seat["tv_name"] == "Телевизор в гостиной")
    return bot


def scenario_main():
    env, srv, h, org = world()
    bot = onboard(h, org)
    dev = FakeDevice(["Тайга", "Лёд", "Ирбис – Южный"], "Тайга", broken={"Тайга"})
    tv = Tv(h, dev)
    rec("ТВ: сбой текущего узла → запрос отправлен", tv.create() == "sent")
    msgs = h.post("/test/sink")[1]["messages"]
    help_msgs = [m for m in msgs if "просит помощи" in m["text"]]
    rid = tv.store["req"]
    rec("бот: одно адресное уведомление организатору, без ключей", len(help_msgs) == 1 and rid in help_msgs[0]["link"]
        and "vless" not in json.dumps(msgs) and "://" not in help_msgs[0]["text"])
    r = org.call("req", {"id": rid})["request"]
    rec("помощник видит проверку с ТВ", r["current"]["ok"] is False and [c["name"] for c in r["candidates"] if c["allowed"]] == ["Лёд", "Ирбис – Южный"])
    rec("предложение: узел вне проверки отклонён", org.call("propose", {"id": rid, "node": "Тайга"}).get("ok") is not True)
    rec("предложение отправлено", org.call("propose", {"id": rid, "node": "Лёд"})["ok"])
    st = tv.state()[1]["request"]
    rec("ТВ видит имя помощника и узел до согласия", st["helper"] == "Антон" and st["node"] == "Лёд" and st["status"] == "proposed")
    cid = tv.consent(True)
    out = tv.apply(cid)
    rec("применение: трафик идёт через новый туннель → «Соединение восстановлено»", out == "restored" and dev.sel == "Лёд")
    rec("повтор применения по тому же согласию отклонён (одна попытка)", tv.call("apply", {"id": rid, "consent_id": cid})[0] == 409)
    seen = org.call("req", {"id": rid})["request"]
    rec("оба видят один итог", seen["outcome"] == "restored" and seen["outcome_text"] == "Соединение восстановлено"
        and tv.state()[1]["request"]["outcome"] == "restored")
    rec("бот: итог помощнику", any("восстановлено" in m["text"] for m in h.post("/test/sink")[1]["messages"]))
    m = h.post("/test/metrics")[1]
    rec("метрики пилота", (m["paid"], m["bound_tv"], m["help_requested"], m["restored"]) == (1, 1, 1, 1), json.dumps(m["revenue_rub"]))
    srv.shutdown()


def scenario_decline():
    env, srv, h, org = world()
    onboard(h, org)
    dev = FakeDevice(["Тайга", "Лёд"], "Тайга", broken={"Тайга"})
    tv = Tv(h, dev)
    tv.create()
    rid = tv.store["req"]
    org.call("propose", {"id": rid, "node": "Лёд"})
    pid = tv.state()[1]["request"]["prop_id"]
    tv.consent(False)
    rec("отказ на ТВ: узел остаётся прежним, переключений не было", dev.sel == "Тайга" and dev.restarts == 0)
    rec("отказ: предложение больше недоступно", tv.call("consent", {"id": rid, "prop_id": pid, "decision": "accept"})[0] == 409
        and org.call("req", {"id": rid})["request"]["status"] == "declined")
    srv.shutdown()


def scenario_failures():
    env, srv, h, org = world()
    onboard(h, org)
    # сбой переключения, возврат работает
    dev = FakeDevice(["Тайга", "Лёд"], "Тайга")
    tv = Tv(h, dev)
    tv.create()
    rid = tv.store["req"]
    dev.broken = {"Лёд"}
    org.call("propose", {"id": rid, "node": "Лёд"})
    out = tv.apply(tv.consent(True))
    rec("сбой переключения, прежнее работает → «прежнее соединение работает»", out == "kept_prev" and dev.sel == "Тайга")
    # сбой переключения и возврата
    h2 = Tv(h, FakeDevice(["Тайга", "Лёд"], "Тайга"))
    h2.create()
    r2 = h2.store["req"]
    h2.dev.broken = {"Лёд", "Тайга"}
    org.call("propose", {"id": r2, "node": "Лёд"})
    rec("сбой и переключения, и возврата → «Связь подтвердить не удалось»", h2.apply(h2.consent(True)) == "unknown")
    # перезапуск приложения посреди применения: команда не запускается повторно
    org.call("req", {"id": r2})
    t3 = Tv(h, FakeDevice(["Тайга", "Лёд"], "Тайга"))
    t3.create()
    r3 = t3.store["req"]
    org.call("propose", {"id": r3, "node": "Лёд"})
    cid = t3.consent(True)
    rec("перезапуск: приложение упало до отчёта", t3.apply(cid, crash_before_report=True) == "CRASH")
    res = t3.recover()
    rec("перезапуск: восстановление без повторного запуска команды", res == "restored" and t3.dev.last_apply_calls == 1
        and tv.call("apply", {"id": r3, "consent_id": cid})[0] in (403, 404, 409))
    srv.shutdown()


def scenario_network():
    env, srv, h, org = world()
    onboard(h, org)
    # API доступен, туннель неисправен
    dev = FakeDevice(["Тайга", "Лёд"], "Тайга", broken={"Тайга"})
    tv = Tv(h, dev)
    rec("API доступен, туннель сломан: запрос уходит с честным состоянием", tv.create() == "sent"
        and org.call("req", {"id": tv.store["req"]})["request"]["vpn_state"] == "no_traffic")
    # API недоступен
    t2 = Tv(h, FakeDevice(["Тайга"], "Тайга"))
    t2.dev.api_up = False
    rec("API недоступен: «Не удалось отправить запрос», ложного успеха нет", t2.create() == "api_down" and "req" not in t2.store)
    # Wi-Fi отключён
    t3 = Tv(h, FakeDevice(["Тайга"], "Тайга"))
    t3.dev.wifi = False
    rec("Wi-Fi отключён: локальные шаги, запрос не создаётся", t3.create() == "no_network")
    srv.shutdown()


def scenario_isolation_and_revoke():
    env, srv, h, org = world()
    onboard(h, org)
    h.post("/test/pilot", {"uid": 101, "name": "Борис"})
    other = Helper(h, 101)
    tv = Tv(h, FakeDevice(["Тайга", "Лёд"], "Тайга", broken={"Тайга"}))
    tv.create()
    rid = tv.store["req"]
    rec("чужой организатор не видит запрос и не может действовать", other.call("req", {"id": rid}).get("ok") is not True
        and other.call("propose", {"id": rid, "node": "Лёд"}).get("ok") is not True)
    c, _ = h.post("/app/api/v1/svoi/tv/state", {"id": rid}, **{"X-App-Token": "other-tv"})
    rec("другой ТВ не видит чужой запрос", c == 403)
    org.call("propose", {"id": rid, "node": "Лёд"})
    cid = tv.consent(True)
    org.call("seat_rm", {"id": org.call("info")["seats"][0]["id"]})
    c, _ = tv.call("apply", {"id": rid, "consent_id": cid})
    rec("отзыв до применения: ТВ не может применить, запрос закрыт", c == 403)
    h.post("/test/flag", {"on": False})
    rec("флаг выключен: покупки/приглашения заблокированы, оплаченное сохранено",
        org.call("invite_new").get("ok") is not True and org.call("info")["entitlement"]["addon_until"] > time.time())
    srv.shutdown()


if __name__ == "__main__":
    for f in (scenario_main, scenario_decline, scenario_failures, scenario_network, scenario_isolation_and_revoke):
        f()
    bad = [r for r in RESULTS if not r[1]]
    print(f"\nИТОГО: {len(RESULTS) - len(bad)}/{len(RESULTS)} PASS")
    sys.exit(1 if bad else 0)
