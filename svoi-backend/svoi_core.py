"""«Свои» — серверное ядро (тестовый контур). Только стандартная библиотека.

Модель: организатор платит за дополнение (+99 ₽ / 30 дней / 2 места), приглашает близких, у близкого на Android TV
кнопка «Попросить помощи» → помощник предлагает узел → согласие на ТВ → ОДНА попытка применения → итог обоим.

Все переходы — атомарные UPDATE ... WHERE status=? AND срок не истёк, внутри BEGIN IMMEDIATE (rowcount решает).
Токены/коды случайные, в БД только sha256. В таблицах нет доменов, IP, истории трафика и логов диагностики.
"""
import hashlib
import hmac
import json
import secrets
import sqlite3
import threading
import time
import urllib.parse
from contextlib import contextmanager

# --- сроки (сек) и правила пилота: отражены в отчёте ---
TTL = dict(invite=48 * 3600, tvcode=600, request=900, proposal=300, consent=120, applying=180,
           probe_fresh=120, tech_retention=24 * 3600)
PRICE_RUB, PERIOD_DAYS, SEATS_LIMIT = 99, 30, 2
CODE_FAILS_MAX, CODE_FAILS_WINDOW = 5, 600
TV_RATE = (60, 60)  # запросов в окно (сек)
VPN_STATES = {"connected", "disconnected", "no_traffic"}
NET_STATES = {"ok", "tunnel_broken", "node_refused", "unknown"}
OUTCOMES = {"restored", "kept_prev", "unknown"}
OUTCOME_TEXT = {"restored": "Соединение восстановлено",
                "kept_prev": "Не удалось переключить, прежнее соединение работает",
                "unknown": "Связь подтвердить не удалось"}
HELPER_SEES = "название телевизора, время запроса, состояние VPN и результат проверки узлов (без ключей, адресов и истории)"
LIVE = ("open", "proposed", "accepted", "applying")


class SvoiError(Exception):
    def __init__(self, code, msg):
        super().__init__(msg)
        self.code, self.msg = code, msg


def H(s):
    return hashlib.sha256(s.encode()).hexdigest()


SCHEMA = """
CREATE TABLE IF NOT EXISTS svoi_settings(key TEXT PRIMARY KEY, value TEXT);
CREATE TABLE IF NOT EXISTS svoi_pilot(user_id INTEGER PRIMARY KEY, name TEXT);
CREATE TABLE IF NOT EXISTS svoi_orders(id INTEGER PRIMARY KEY AUTOINCREMENT, org_id INTEGER, amount INTEGER, status TEXT, created INTEGER);
CREATE TABLE IF NOT EXISTS svoi_payments(ext_id TEXT PRIMARY KEY, order_id INTEGER, org_id INTEGER, amount INTEGER, days INTEGER,
  status TEXT, paid_at INTEGER, closed_at INTEGER);
CREATE TABLE IF NOT EXISTS svoi_invites(id INTEGER PRIMARY KEY AUTOINCREMENT, org_id INTEGER, token_hash TEXT UNIQUE, status TEXT,
  created INTEGER, expires INTEGER, seat_id INTEGER);
CREATE TABLE IF NOT EXISTS svoi_seats(id INTEGER PRIMARY KEY AUTOINCREMENT, org_id INTEGER, rel_id INTEGER, rel_name TEXT, status TEXT,
  tv_name TEXT, tv_token_hash TEXT, created INTEGER, last_seen INTEGER);
CREATE TABLE IF NOT EXISTS svoi_tvcodes(code_hash TEXT PRIMARY KEY, token_hash TEXT, label TEXT, expires INTEGER, used INTEGER DEFAULT 0);
CREATE TABLE IF NOT EXISTS svoi_code_fails(uid INTEGER, at INTEGER);
CREATE TABLE IF NOT EXISTS svoi_requests(id TEXT PRIMARY KEY, crid TEXT, seat_id INTEGER, org_id INTEGER, status TEXT, created INTEGER,
  expires INTEGER, last_tv INTEGER, vpn_state TEXT, net_state TEXT, probe TEXT, probe_at INTEGER, recheck INTEGER DEFAULT 0,
  outcome TEXT, closed_at INTEGER, node TEXT, applying_at INTEGER, notified INTEGER DEFAULT 0, UNIQUE(seat_id, crid));
CREATE TABLE IF NOT EXISTS svoi_props(id TEXT PRIMARY KEY, req_id TEXT, node TEXT, status TEXT, created INTEGER, expires INTEGER);
CREATE TABLE IF NOT EXISTS svoi_consents(id TEXT PRIMARY KEY, req_id TEXT, prop_id TEXT, seat_id INTEGER, node TEXT, status TEXT,
  created INTEGER, expires INTEGER);
CREATE TABLE IF NOT EXISTS svoi_events(id INTEGER PRIMARY KEY AUTOINCREMENT, at INTEGER, org_id INTEGER, kind TEXT);
CREATE UNIQUE INDEX IF NOT EXISTS svoi_one_active ON svoi_requests(seat_id) WHERE status IN ('open','proposed','accepted','applying');
"""


class Svoi:
    def __init__(self, db_path=":memory:", clock=time.time, main_exp=None, catalog=None, notify=None, name_of=None,
                 billing_secret="test-billing", bot_name="SiberiaTestBot", support_url="https://t.me/SiberiaTestSupport"):
        self.db = sqlite3.connect(db_path, check_same_thread=False, isolation_level=None)
        self.db.row_factory = sqlite3.Row
        self.lock = threading.RLock()
        self.clock = clock
        self.main_exp = main_exp or (lambda uid: 0)           # unix-время конца основной подписки организатора
        self.catalog = catalog or (lambda uid: [])            # допустимые организатору/устройству узлы (имена)
        self.notify = notify or (lambda chat, text, link=None: None)
        self.name_of = name_of or (lambda uid: "Организатор")
        self.billing_secret, self.bot_name, self.support_url = billing_secret, bot_name, support_url
        self._rate = {}
        with self.lock:
            self.db.executescript(SCHEMA)

    # ---------- инфраструктура ----------
    def now(self):
        return int(self.clock())

    @contextmanager
    def tx(self):
        with self.lock:
            self.db.execute("BEGIN IMMEDIATE")
            try:
                yield self.db
                self.db.execute("COMMIT")
            except BaseException:
                self.db.execute("ROLLBACK")
                raise

    def q1(self, sql, *a):
        return self.db.execute(sql, a).fetchone()

    def qa(self, sql, *a):
        return self.db.execute(sql, a).fetchall()

    def event(self, org, kind):
        self.db.execute("INSERT INTO svoi_events(at,org_id,kind) VALUES(?,?,?)", (self.now(), org, kind))

    # ---------- флаг и пилот ----------
    def enabled(self):
        r = self.q1("SELECT value FROM svoi_settings WHERE key='enabled'")
        return bool(r and r["value"] == "1")

    def set_enabled(self, on):
        with self.tx() as d:
            d.execute("INSERT OR REPLACE INTO svoi_settings VALUES('enabled',?)", ("1" if on else "0",))
            if not on:  # снимает ожидающие операции, платёжные права сохраняются
                self._void_requests("1=1", (), "revoked")
                d.execute("UPDATE svoi_invites SET status='revoked' WHERE status='pending'")

    def add_pilot(self, uid, name=""):
        with self.tx() as d:
            d.execute("INSERT OR REPLACE INTO svoi_pilot VALUES(?,?)", (uid, name))

    def in_pilot(self, uid):
        return self.q1("SELECT 1 FROM svoi_pilot WHERE user_id=?", uid) is not None

    # ---------- право (оплата × основная подписка) ----------
    def addon_until(self, org):
        end = 0
        for p in self.qa("SELECT days,paid_at FROM svoi_payments WHERE org_id=? AND status='paid' ORDER BY paid_at,ext_id", org):
            end = max(p["paid_at"], end) + p["days"] * 86400
        return end

    def entitlement(self, org):
        now, main, add = self.now(), int(self.main_exp(org) or 0), self.addon_until(org)
        active = add > now and main > now
        start = max(now, add)
        new_add = start + PERIOD_DAYS * 86400
        return {"active": active, "main_exp": main, "addon_until": add, "eff_end": min(add, main) if add else 0,
                "paid_longer": bool(add and add > main),
                "after_purchase": {"eff_end": min(new_add, main), "paid_longer": new_add > main, "remainder_until": new_add}}

    # ---------- закрытие операций ----------
    def _void_requests(self, where, args, status):
        now = self.now()
        ids = [r["id"] for r in self.qa(f"SELECT id FROM svoi_requests WHERE status IN ('open','proposed','accepted','applying') AND ({where})", *args)]
        for rid in ids:
            self.db.execute("UPDATE svoi_requests SET status=?, closed_at=? WHERE id=?", (status, now, rid))
            self.db.execute("UPDATE svoi_props SET status='void' WHERE req_id=? AND status='offered'", (rid,))
            self.db.execute("UPDATE svoi_consents SET status='void' WHERE req_id=? AND status='granted'", (rid,))

    def _expire(self):
        now = self.now()
        with self.tx() as d:
            d.execute("UPDATE svoi_invites SET status='expired' WHERE status='pending' AND expires<=?", (now,))
            d.execute("UPDATE svoi_tvcodes SET used=2 WHERE used=0 AND expires<=?", (now,))
            for r in self.qa("SELECT id FROM svoi_requests WHERE status IN ('open','proposed') AND expires<=?", now):
                d.execute("UPDATE svoi_requests SET status='expired', closed_at=? WHERE id=?", (now, r["id"]))
                d.execute("UPDATE svoi_props SET status='void' WHERE req_id=? AND status='offered'", (r["id"],))
            for p in self.qa("SELECT id,req_id FROM svoi_props WHERE status='offered' AND expires<=?", now):
                d.execute("UPDATE svoi_props SET status='expired' WHERE id=?", (p["id"],))
                d.execute("UPDATE svoi_requests SET status='open', node=NULL WHERE id=? AND status='proposed'", (p["req_id"],))
            for c in self.qa("SELECT id,req_id FROM svoi_consents WHERE status='granted' AND expires<=?", now):
                d.execute("UPDATE svoi_consents SET status='expired' WHERE id=?", (c["id"],))
                d.execute("UPDATE svoi_requests SET status='open', node=NULL WHERE id=? AND status='accepted'", (c["req_id"],))
            d.execute("UPDATE svoi_requests SET status='done', outcome='unknown', closed_at=? WHERE status='applying' AND applying_at<=?",
                      (now, now - TTL["applying"]))
            # приватность: технические результаты проверки живут недолго
            d.execute("UPDATE svoi_requests SET probe=NULL WHERE status NOT IN ('open','proposed','accepted','applying') AND closed_at<=?",
                      (now - TTL["tech_retention"],))
            # потеря права (оплата кончилась / возврат / основная подписка) закрывает живые запросы
            for r in self.qa("SELECT DISTINCT org_id FROM svoi_requests WHERE status IN ('open','proposed','accepted')"):
                if not self.entitlement(r["org_id"])["active"]:
                    self._void_requests("org_id=? AND status!='applying'", (r["org_id"],), "revoked")

    def _rate_ok(self, key):
        now, (n, win) = self.now(), TV_RATE
        hits = [t for t in self._rate.get(key, []) if t > now - win]
        if len(hits) >= n:
            self._rate[key] = hits
            return False
        hits.append(now)
        self._rate[key] = hits
        return True

    # ================= организатор / помощник (Mini App) =================
    def info(self, uid):
        self._expire()
        if self.in_pilot(uid):
            e = self.entitlement(uid)
            on = self.enabled()
            blocked = None if (on and self.main_exp(uid) > self.now()) else (
                "Функция временно отключена" if not on else "Нужна активная основная подписка")
            seats = [{"id": s["id"], "relative": s["rel_name"] or "Близкий", "status": "bound" if s["status"] == "bound" else "accepted",
                      "tv_name": s["tv_name"] or "", "last_seen": s["last_seen"] or 0}
                     for s in self.qa("SELECT * FROM svoi_seats WHERE org_id=? AND status IN ('accepted','bound') ORDER BY id", uid)]
            inv = [{"id": i["id"], "expires_at": i["expires"]}
                   for i in self.qa("SELECT * FROM svoi_invites WHERE org_id=? AND status='pending' ORDER BY id", uid)]
            act = [r["id"] for r in self.qa("SELECT id FROM svoi_requests WHERE org_id=? AND status IN ('open','proposed','accepted','applying') ORDER BY created", uid)]
            return {"ok": True, "role": "organizer", "enabled": on, "limit": SEATS_LIMIT, "entitlement": e, "seats": seats, "invites": inv,
                    "active_requests": act,
                    "offer": {"price_rub": PRICE_RUB, "period_days": PERIOD_DAYS, "seats": SEATS_LIMIT, "helper_sees": HELPER_SEES,
                              "can_buy": blocked is None, "buy_blocked": blocked or ""}}
        s = self.q1("SELECT * FROM svoi_seats WHERE rel_id=? AND status IN ('accepted','bound')", uid)
        if s and self.enabled():
            return {"ok": True, "role": "relative",
                    "relative": {"org_name": self.name_of(s["org_id"]), "status": s["status"], "tv_name": s["tv_name"] or "", "seat_id": s["id"]}}
        return {"ok": True, "role": "none"}

    def _org(self, uid):
        if not self.in_pilot(uid):
            raise SvoiError(403, "Раздел недоступен")
        return uid

    def _need_on(self):
        if not self.enabled():
            raise SvoiError(423, "Функция временно отключена")

    def buy(self, uid):
        self._org(uid)
        self._need_on()
        if self.main_exp(uid) <= self.now():
            raise SvoiError(402, "Нужна активная основная подписка")
        with self.tx() as d:
            cur = d.execute("INSERT INTO svoi_orders(org_id,amount,status,created) VALUES(?,?,?,?)", (uid, PRICE_RUB, "pending", self.now()))
        return {"ok": True, "order_id": cur.lastrowid, "message": "Заказ создан. Доступ откроется только после подтверждения платежа."}

    def billing_event(self, body: bytes, sig: str):
        """Подтверждённое платёжное событие. Подпись HMAC; повтор ext_id ничего не меняет."""
        if not hmac.compare_digest(hmac.new(self.billing_secret.encode(), body, hashlib.sha256).hexdigest(), sig or ""):
            raise SvoiError(401, "bad signature")
        ev = json.loads(body)
        ext, kind, oid, amt = str(ev["ext_id"]), ev["kind"], int(ev["order_id"]), int(ev["amount"])
        with self.tx() as d:
            o = self.q1("SELECT * FROM svoi_orders WHERE id=?", oid)
            if not o:
                raise SvoiError(404, "order")
            org = o["org_id"]
            if kind == "succeeded":
                if amt != PRICE_RUB:
                    raise SvoiError(400, "amount mismatch")
                if self.q1("SELECT 1 FROM svoi_payments WHERE ext_id=?", ext):
                    return {"ok": True, "dup": True}
                if o["status"] == "paid":
                    return {"ok": True, "dup": True}
                if o["status"] != "pending":
                    raise SvoiError(409, "order closed")
                d.execute("UPDATE svoi_orders SET status='paid' WHERE id=? AND status='pending'", (oid,))
                had = self.q1("SELECT 1 FROM svoi_payments WHERE org_id=?", org) is not None
                d.execute("INSERT INTO svoi_payments VALUES(?,?,?,?,?,?,?,NULL)", (ext, oid, org, amt, PERIOD_DAYS, "paid", self.now()))
                self.event(org, "renewed" if had else "paid")
            elif kind == "canceled":
                d.execute("UPDATE svoi_orders SET status='canceled' WHERE id=? AND status='pending'", (oid,))
            elif kind == "refunded":
                p = self.q1("SELECT * FROM svoi_payments WHERE order_id=? AND status='paid'", oid)
                if p:
                    d.execute("UPDATE svoi_payments SET status='refunded', closed_at=? WHERE ext_id=?", (self.now(), p["ext_id"]))
                    d.execute("UPDATE svoi_orders SET status='refunded' WHERE id=?", (oid,))
                    self.event(org, "refunded")
                    if not self.entitlement(org)["active"]:
                        self._void_requests("org_id=?", (org,), "revoked")
            else:
                raise SvoiError(400, "kind")
        return {"ok": True}

    def invite_new(self, uid):
        self._org(uid)
        self._need_on()
        with self.tx() as d:
            if not self.entitlement(uid)["active"]:
                raise SvoiError(402, "Нужна оплаченная «Свои» и активная основная подписка")
            used = self.q1("SELECT (SELECT COUNT(*) FROM svoi_seats WHERE org_id=? AND status IN ('accepted','bound'))"
                           "+(SELECT COUNT(*) FROM svoi_invites WHERE org_id=? AND status='pending') c", uid, uid)["c"]
            if used >= SEATS_LIMIT:
                raise SvoiError(409, "Все места заняты или зарезервированы приглашениями")
            tok = secrets.token_urlsafe(18)
            exp = self.now() + TTL["invite"]
            cur = d.execute("INSERT INTO svoi_invites(org_id,token_hash,status,created,expires) VALUES(?,?,?,?,?)",
                            (uid, H(tok), "pending", self.now(), exp))
        return {"ok": True, "id": cur.lastrowid, "expires_at": exp, "link": f"https://t.me/{self.bot_name}?start=svoi_{tok}"}

    def invite_rm(self, uid, iid):
        self._org(uid)
        with self.tx() as d:
            n = d.execute("UPDATE svoi_invites SET status='revoked' WHERE id=? AND org_id=? AND status='pending'", (iid, uid)).rowcount
        if not n:
            raise SvoiError(404, "Приглашение не найдено")
        return {"ok": True}

    def _revoke_seat(self, where, args):
        s = self.q1(f"SELECT * FROM svoi_seats WHERE status IN ('accepted','bound') AND ({where})", *args)
        if not s:
            raise SvoiError(404, "Место не найдено")
        self.db.execute("UPDATE svoi_seats SET status='revoked', tv_token_hash=NULL WHERE id=?", (s["id"],))
        self._void_requests("seat_id=?", (s["id"],), "revoked")   # сразу закрыть незавершённые запросы и право ТВ
        return s

    def seat_rm(self, uid, sid):
        self._org(uid)
        with self.tx():
            s = self._revoke_seat("id=? AND org_id=?", (sid, uid))
        if s["rel_id"]:
            self.notify(s["rel_id"], "Доступ «Свои» к вашему телевизору отозван организатором.")
        return {"ok": True}

    def rel_leave(self, uid, sid):
        with self.tx():
            s = self._revoke_seat("id=? AND rel_id=?", (sid, uid))
        self.notify(s["org_id"], f"{s['rel_name'] or 'Близкий'} вышел(а) из «Свои». Место свободно.")
        return {"ok": True}

    def _req_for_org(self, uid, rid):
        self._org(uid)
        r = self.q1("SELECT r.*, s.tv_name FROM svoi_requests r JOIN svoi_seats s ON s.id=r.seat_id WHERE r.id=? AND r.org_id=?", rid, uid)
        if not r:
            raise SvoiError(404, "Запрос не найден")      # чужой запрос неотличим от несуществующего
        return r

    def req(self, uid, rid):
        self._expire()
        r = self._req_for_org(uid, rid)
        now = self.now()
        probe = json.loads(r["probe"]) if r["probe"] else {"cur": None, "cands": []}
        allowed = set(self.catalog(uid))
        cands = [{"name": c["name"], "ok": bool(c["ok"]), "ms": c.get("ms", 0), "allowed": bool(c["ok"]) and c["name"] in allowed}
                 for c in probe.get("cands", [])]
        age = None if not r["probe_at"] else now - r["probe_at"]
        node = r["node"] if r["status"] in ("proposed", "accepted", "applying") else ""
        return {"ok": True, "request": {
            "id": r["id"], "status": r["status"], "tv_name": r["tv_name"] or "", "created_at": r["created"], "last_tv_ping": r["last_tv"] or 0,
            "vpn_state": r["vpn_state"], "current": probe.get("cur"), "candidates": cands, "proposed": node, "probe_age": age,
            "stale": age is None or age > TTL["probe_fresh"], "outcome": r["outcome"], "outcome_text": OUTCOME_TEXT.get(r["outcome"], "")}}

    def recheck(self, uid, rid):
        self._need_on()
        with self.tx() as d:
            r = self._req_for_org(uid, rid)
            if r["status"] not in ("open", "proposed"):
                raise SvoiError(409, "Запрос уже закрыт")
            d.execute("UPDATE svoi_requests SET recheck=1, status='open', node=NULL WHERE id=?", (rid,))
            d.execute("UPDATE svoi_props SET status='superseded' WHERE req_id=? AND status='offered'", (rid,))
        return {"ok": True}

    def propose(self, uid, rid, node):
        self._need_on()
        self._expire()
        with self.tx() as d:
            r = self._req_for_org(uid, rid)
            if not self.entitlement(uid)["active"]:
                raise SvoiError(402, "Право «Свои» не действует")
            if r["status"] not in ("open", "proposed"):
                raise SvoiError(409, "Запрос уже закрыт")
            probe = json.loads(r["probe"]) if r["probe"] else {"cands": []}
            fresh = r["probe_at"] and self.now() - r["probe_at"] <= TTL["probe_fresh"]
            if not fresh:
                d.execute("UPDATE svoi_requests SET recheck=1 WHERE id=?", (rid,))
                d.execute("COMMIT"); d.execute("BEGIN IMMEDIATE")
                raise SvoiError(409, "Измерение устарело — телевизору отправлена просьба проверить узлы заново")
            ok_nodes = {c["name"] for c in probe["cands"] if c.get("ok")} & set(self.catalog(uid))
            if node not in ok_nodes:
                raise SvoiError(400, "Этот узел не прошёл проверку на телевизоре")
            d.execute("UPDATE svoi_props SET status='superseded' WHERE req_id=? AND status='offered'", (rid,))
            pid = secrets.token_hex(8)
            d.execute("INSERT INTO svoi_props VALUES(?,?,?,?,?,?)", (pid, rid, node, "offered", self.now(), self.now() + TTL["proposal"]))
            d.execute("UPDATE svoi_requests SET status='proposed', node=? WHERE id=? AND status IN ('open','proposed')", (node, rid))
            self.event(uid, "offer_sent")
        return {"ok": True, "prop_id": pid}

    def support(self, uid):
        with self.tx():
            self.event(uid, "support")
        return {"ok": True, "url": self.support_url}

    # ================= бот: близкий =================
    def bot_invite_preview(self, uid, token):
        """Шаг 1: только показать условия. Состояние не меняется."""
        self._expire()
        i = self.q1("SELECT * FROM svoi_invites WHERE token_hash=?", H(token))
        if not i or i["status"] != "pending":
            raise SvoiError(410, "Ссылка недействительна: просрочена, уже использована или отозвана")
        if i["org_id"] == uid:
            raise SvoiError(400, "Это ваше собственное приглашение")
        return {"ok": True, "org_name": self.name_of(i["org_id"]),
                "terms": f"Платит {self.name_of(i['org_id'])}. В место входит VPN на одном Android TV. Ваша личная подписка не меняется. "
                         f"Помощник видит: {HELPER_SEES}."}

    def bot_accept_invite(self, uid, name, token):
        """Шаг 2: явное принятие. Лимит мест держит транзакция."""
        self._need_on()
        self._expire()
        with self.tx() as d:
            i = self.q1("SELECT * FROM svoi_invites WHERE token_hash=?", H(token))
            if not i or i["status"] != "pending":
                raise SvoiError(410, "Ссылка недействительна: просрочена, уже использована или отозвана")
            if i["org_id"] == uid:
                raise SvoiError(400, "Нельзя принять собственное приглашение")
            if not self.entitlement(i["org_id"])["active"]:
                raise SvoiError(402, "У организатора сейчас нет действующего права «Свои»")
            if self.q1("SELECT 1 FROM svoi_seats WHERE rel_id=? AND status IN ('accepted','bound')", uid):
                raise SvoiError(409, "У вас уже есть место «Свои»")
            taken = self.q1("SELECT COUNT(*) c FROM svoi_seats WHERE org_id=? AND status IN ('accepted','bound')", i["org_id"])["c"]
            if taken >= SEATS_LIMIT:
                raise SvoiError(409, "Свободных мест нет")
            cur = d.execute("INSERT INTO svoi_seats(org_id,rel_id,rel_name,status,created) VALUES(?,?,?,?,?)",
                            (i["org_id"], uid, name, "accepted", self.now()))
            n = d.execute("UPDATE svoi_invites SET status='accepted', seat_id=? WHERE id=? AND status='pending'", (cur.lastrowid, i["id"])).rowcount
            if n != 1:
                raise SvoiError(410, "Ссылка уже использована")
        self.notify(i["org_id"], f"{name} принял(а) приглашение. Ждём привязку телевизора.")
        return {"ok": True, "seat_id": cur.lastrowid}

    def tv_pair_start(self, app_token, label):
        """ТВ показывает короткий код (в проде — существующий вход по коду). Код не раскрывает токен."""
        code = f"{secrets.randbelow(10**6):06d}"
        with self.tx() as d:
            d.execute("INSERT INTO svoi_tvcodes VALUES(?,?,?,?,0)", (H(code), H(app_token), label[:40], self.now() + TTL["tvcode"]))
        return {"ok": True, "code": code, "expires_in": TTL["tvcode"]}

    def _code_guard(self, uid):
        now = self.now()
        self.db.execute("DELETE FROM svoi_code_fails WHERE at<=?", (now - CODE_FAILS_WINDOW,))
        if self.q1("SELECT COUNT(*) c FROM svoi_code_fails WHERE uid=?", uid)["c"] >= CODE_FAILS_MAX:
            raise SvoiError(429, "Слишком много неверных кодов. Подождите 10 минут.")

    def _code_row(self, uid, code):
        self._code_guard(uid)
        c = self.q1("SELECT * FROM svoi_tvcodes WHERE code_hash=? AND used=0 AND expires>?", H(code.strip()), self.now())
        if not c:
            self.db.execute("INSERT INTO svoi_code_fails VALUES(?,?)", (uid, self.now()))
            return None
        return c

    def bot_bind_preview(self, uid, code):
        """Показать, КАКОЕ устройство привязывается и какой телевизор потеряет доступ при замене."""
        with self.tx():
            c = self._code_row(uid, code)
            s = self.q1("SELECT * FROM svoi_seats WHERE rel_id=? AND status IN ('accepted','bound')", uid)
        if not s:
            raise SvoiError(404, "У вас нет принятого приглашения «Свои»")
        if not c:
            raise SvoiError(400, "Код неверный или просрочен")
        return {"ok": True, "device": c["label"], "replaces": s["tv_name"] if s["status"] == "bound" else ""}

    def bot_bind_tv(self, uid, code, tv_name):
        """Подтверждение конкретного телевизора — отдельное действие от принятия ссылки."""
        self._need_on()
        with self.tx() as d:
            c = self._code_row(uid, code)
            s = self.q1("SELECT * FROM svoi_seats WHERE rel_id=? AND status IN ('accepted','bound')", uid)
            if not s:
                raise SvoiError(404, "У вас нет принятого приглашения «Свои»")
            if not c:
                d.execute("COMMIT"); d.execute("BEGIN IMMEDIATE")
                raise SvoiError(400, "Код неверный или просрочен")
            if self.q1("SELECT 1 FROM svoi_seats WHERE tv_token_hash=? AND status='bound'", c["token_hash"]):
                raise SvoiError(409, "Этот телевизор уже привязан")
            if s["status"] == "bound":                      # замена ТВ: старый теряет доступ сразу
                self._void_requests("seat_id=?", (s["id"],), "revoked")
            d.execute("UPDATE svoi_tvcodes SET used=1 WHERE code_hash=? AND used=0", (c["code_hash"],))
            d.execute("UPDATE svoi_seats SET status='bound', tv_name=?, tv_token_hash=?, last_seen=? WHERE id=?",
                      ((tv_name or c["label"])[:40], c["token_hash"], self.now(), s["id"]))
            self.event(s["org_id"], "bound")
        self.notify(s["org_id"], f"Телевизор «{tv_name or c['label']}» привязан к месту {s['rel_name'] or 'близкого'}.")
        return {"ok": True}

    # ================= ТВ (собственная сессия X-App-Token) =================
    def _tv(self, token):
        self._expire()
        s = self.q1("SELECT * FROM svoi_seats WHERE tv_token_hash=? AND status='bound'", H(token or "-"))
        if not s:
            raise SvoiError(403, "Доступ «Свои» для этого телевизора не действует")
        if not self._rate_ok(("tv", s["id"])):
            raise SvoiError(429, "Слишком часто")
        self.db.execute("UPDATE svoi_seats SET last_seen=? WHERE id=?", (self.now(), s["id"]))
        return s

    def _tv_live(self, s):
        return self.enabled() and self.entitlement(s["org_id"])["active"]

    @staticmethod
    def _clean_probe(p):
        def ent(e):
            return {"name": str(e.get("name", ""))[:64], "ok": bool(e.get("ok")), "ms": max(0, min(int(e.get("ms", 0) or 0), 600000)),
                    "why": str(e.get("why", ""))[:40]}
        p = p or {}
        return {"cur": ent(p["cur"]) if p.get("cur") else None, "cands": [ent(c) for c in (p.get("cands") or [])[:20]]}

    def tv_help(self, token, b):
        s = self._tv(token)
        if not self._tv_live(s):
            raise SvoiError(423, "Помощь сейчас недоступна")
        crid = str(b.get("client_req_id", ""))[:40]
        if not crid:
            raise SvoiError(400, "client_req_id")
        vpn, net = b.get("vpn_state"), b.get("net_state")
        if vpn not in VPN_STATES or net not in NET_STATES:
            raise SvoiError(400, "bad state")
        with self.tx() as d:
            dup = self.q1("SELECT * FROM svoi_requests WHERE seat_id=? AND crid=?", s["id"], crid)
            if dup:
                return {"ok": True, "id": dup["id"]}                 # повторная доставка — тот же запрос
            if self.q1("SELECT 1 FROM svoi_requests WHERE seat_id=? AND status IN ('open','proposed','accepted','applying')", s["id"]):
                raise SvoiError(409, "Запрос уже отправлен")
            rid = secrets.token_hex(8)
            now = self.now()
            d.execute("INSERT INTO svoi_requests(id,crid,seat_id,org_id,status,created,expires,last_tv,vpn_state,net_state,probe,probe_at,notified)"
                      " VALUES(?,?,?,?,?,?,?,?,?,?,?,?,1)", (rid, crid, s["id"], s["org_id"], "open", now, now + TTL["request"], now, vpn, net,
                                                             json.dumps(self._clean_probe(b.get("probe"))), now))
            self.event(s["org_id"], "help_requested")
        self.notify(s["org_id"], f"🆘 {s['rel_name'] or 'Близкий'} просит помощи: «{s['tv_name']}». Откройте запрос в Mini App.",
                    link=f"?svoi={rid}")                               # одно адресное уведомление, без ключей
        return {"ok": True, "id": rid}

    def _own_req(self, s, rid):
        r = self.q1("SELECT * FROM svoi_requests WHERE id=? AND seat_id=?", str(rid), s["id"])
        if not r:
            raise SvoiError(404, "Запрос не найден")
        return r

    def tv_state(self, token, rid):
        s = self._tv(token)
        live = self._tv_live(s)
        if not rid:
            return {"ok": True, "active": live, "enabled": self.enabled()}
        r = self._own_req(s, rid)
        out = {"status": r["status"], "node": r["node"] or "", "helper": self.name_of(r["org_id"]), "prop_id": "", "consent_id": "",
               "recheck": bool(r["recheck"]) and r["status"] in LIVE, "outcome": r["outcome"],
               "expires_in": max(0, r["expires"] - self.now())}
        if r["status"] == "proposed":
            p = self.q1("SELECT id FROM svoi_props WHERE req_id=? AND status='offered'", rid)
            out["prop_id"] = p["id"] if p else ""
        if r["status"] == "accepted":
            c = self.q1("SELECT id FROM svoi_consents WHERE req_id=? AND status='granted'", rid)
            out["consent_id"] = c["id"] if c else ""
        return {"ok": True, "active": live, "enabled": self.enabled(), "request": out}

    def tv_probe(self, token, rid, probe):
        s = self._tv(token)
        with self.tx() as d:
            r = self._own_req(s, rid)
            if r["status"] not in ("open", "proposed"):
                raise SvoiError(409, "Запрос закрыт")
            d.execute("UPDATE svoi_requests SET probe=?, probe_at=?, recheck=0, last_tv=? WHERE id=?",
                      (json.dumps(self._clean_probe(probe)), self.now(), self.now(), rid))
        return {"ok": True}

    def tv_cancel(self, token, rid):
        s = self._tv(token)
        with self.tx():
            self._own_req(s, rid)
            self._void_requests("id=?", (rid,), "cancelled")
        return {"ok": True}

    def tv_consent(self, token, rid, prop_id, decision):
        s = self._tv(token)
        if not self._tv_live(s):
            raise SvoiError(423, "Недоступно")
        with self.tx() as d:
            r = self._own_req(s, rid)
            p = self.q1("SELECT * FROM svoi_props WHERE id=? AND req_id=?", str(prop_id), rid)
            if not p:
                raise SvoiError(404, "Предложение не найдено")
            now = self.now()
            if decision == "accept":
                prev = self.q1("SELECT id FROM svoi_consents WHERE prop_id=? AND status IN ('granted','used')", p["id"])
                if prev and p["status"] == "accepted":
                    return {"ok": True, "consent_id": prev["id"]}     # повтор той же кнопки — то же согласие
                n = d.execute("UPDATE svoi_props SET status='accepted' WHERE id=? AND status='offered' AND expires>?", (p["id"], now)).rowcount
                if not n or r["status"] != "proposed":
                    raise SvoiError(409, "Предложение устарело")
                cid = secrets.token_hex(8)
                d.execute("INSERT INTO svoi_consents VALUES(?,?,?,?,?,?,?,?)", (cid, rid, p["id"], s["id"], p["node"], "granted", now, now + TTL["consent"]))
                d.execute("UPDATE svoi_requests SET status='accepted' WHERE id=? AND status='proposed'", (rid,))
                return {"ok": True, "consent_id": cid}
            n = d.execute("UPDATE svoi_props SET status='declined' WHERE id=? AND status='offered'", (p["id"],)).rowcount
            if n:
                d.execute("UPDATE svoi_requests SET status='declined', closed_at=? WHERE id=? AND status='proposed'", (now, rid))
        if n:
            self.notify(r["org_id"], f"{s['rel_name'] or 'Близкий'} отклонил(а) предложение. Ничего не менялось.")
        return {"ok": True}

    def tv_apply(self, token, rid, consent_id):
        """Одна попытка на одно согласие: consent granted→used атомарно."""
        s = self._tv(token)
        if not self._tv_live(s):
            raise SvoiError(423, "Недоступно")
        with self.tx() as d:
            r = self._own_req(s, rid)
            now = self.now()
            n = d.execute("UPDATE svoi_consents SET status='used' WHERE id=? AND req_id=? AND seat_id=? AND status='granted' AND expires>?",
                          (str(consent_id), rid, s["id"], now)).rowcount
            if not n:
                raise SvoiError(409, "Согласие устарело или уже использовано")
            d.execute("UPDATE svoi_requests SET status='applying', applying_at=? WHERE id=? AND status='accepted'", (now, rid))
            node = self.q1("SELECT node FROM svoi_consents WHERE id=?", str(consent_id))["node"]
        return {"ok": True, "node": node}

    def tv_report(self, token, rid, consent_id, outcome):
        s = self._tv(token)
        if outcome not in OUTCOMES:
            raise SvoiError(400, "outcome")
        with self.tx() as d:
            r = self._own_req(s, rid)
            c = self.q1("SELECT * FROM svoi_consents WHERE id=? AND req_id=?", str(consent_id), rid)
            if not c or c["status"] != "used":
                raise SvoiError(409, "Нет применённого согласия")
            if r["status"] != "applying":                          # закрытый запрос не оживает, в том числе после отключения «Свои»
                return {"ok": True, "outcome": r["outcome"], "final": True}
            d.execute("UPDATE svoi_requests SET status='done', outcome=?, closed_at=? WHERE id=? AND status='applying'", (outcome, self.now(), rid))
            if outcome == "restored":
                self.event(r["org_id"], "restored")
        self.notify(r["org_id"], f"«{s['tv_name']}»: {OUTCOME_TEXT[outcome]}.", link=f"?svoi={rid}")
        return {"ok": True, "outcome": outcome, "final": True}

    # ================= администратор =================
    def metrics(self):
        def n(kind):
            return self.q1("SELECT COUNT(DISTINCT org_id) c FROM svoi_events WHERE kind=?", kind)["c"]
        pilots = self.q1("SELECT COUNT(*) c FROM svoi_pilot")["c"]
        gross = self.q1("SELECT COALESCE(SUM(amount),0) s FROM svoi_payments WHERE status='paid'")["s"]
        refunds = self.q1("SELECT COALESCE(SUM(amount),0) s FROM svoi_payments WHERE status='refunded'")["s"]
        return {"pilot_organizers": pilots, "target": 20, "paid": n("paid"), "bound_tv": n("bound"), "help_requested": n("help_requested"),
                "offers_sent": n("offer_sent"), "restored": n("restored"), "support": n("support"), "renewed": n("renewed"),
                "offered_to_buy": "unavailable: показ предложения не логируется",
                "revenue_rub": {"gross": gross, "refunds": refunds, "net": gross - refunds},
                "change_in_base_revenue": "unavailable: нужны данные основной подписки",
                "costs_input": {"payment_fees": None, "infrastructure": None, "support": None},
                "note": "sandbox-результаты и нажатия кнопки оплаты не доказывают коммерческий спрос"}


def verify_init_data(init_data, bot_token, max_age=86400, now=None):
    """Штатная проверка Telegram WebApp initData (HMAC). Возвращает user dict или None."""
    kv = dict(urllib.parse.parse_qsl(init_data, keep_blank_values=True))
    got = kv.pop("hash", "")
    chk = "\n".join(f"{k}={kv[k]}" for k in sorted(kv))
    key = hmac.new(b"WebAppData", bot_token.encode(), hashlib.sha256).digest()
    if not hmac.compare_digest(hmac.new(key, chk.encode(), hashlib.sha256).hexdigest(), got):
        return None
    if (now or time.time()) - int(kv.get("auth_date", 0)) > max_age:
        return None
    return json.loads(kv.get("user", "{}"))
