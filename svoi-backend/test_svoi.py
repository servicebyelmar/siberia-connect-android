"""Тесты серверного ядра «Свои». Запуск: python -m unittest -v test_svoi   (из каталога svoi-backend)"""
import hashlib
import hmac
import json
import threading
import time
import unittest
import urllib.parse

import svoi_core as C
from svoi_core import SvoiError
from svoi_server import Env

ORG, ORG2, REL, REL2 = 100, 101, 200, 201
GOOD = {"cur": {"name": "Тайга", "ok": False, "ms": 0, "why": "refused"},
        "cands": [{"name": "Лёд", "ok": True, "ms": 80}, {"name": "Ирбис – Южный", "ok": True, "ms": 120}, {"name": "Чужой", "ok": True, "ms": 5}]}


def err(fn, *a, **k):
    try:
        fn(*a, **k)
    except SvoiError as e:
        return e.code
    return None


class W:
    def __init__(self):
        self.e = Env()
        self.s = self.e.svoi
        self.s.set_enabled(True)
        for u, n in ((ORG, "Антон"), (ORG2, "Борис")):
            self.s.add_pilot(u, n)
            self.e.names[u] = n
            self.e.main[u] = int(time.time()) + 90 * 86400
        self.n = 0

    def pay(self, org=ORG, ext=None):
        oid = self.s.buy(org)["order_id"]
        self.n += 1
        ev = json.dumps({"ext_id": ext or f"p{self.n}", "kind": "succeeded", "order_id": oid, "amount": 99}).encode()
        self.s.billing_event(ev, hmac.new(self.s.billing_secret.encode(), ev, hashlib.sha256).hexdigest())
        return oid

    def event(self, oid, kind, ext):
        ev = json.dumps({"ext_id": ext, "kind": kind, "order_id": oid, "amount": 99}).encode()
        return self.s.billing_event(ev, hmac.new(self.s.billing_secret.encode(), ev, hashlib.sha256).hexdigest())

    def tok(self, link):
        return link.split("start=svoi_")[1]

    def bound(self, org=ORG, rel=REL, tv="tvtoken-1", name="Мама"):
        if not self.s.entitlement(org)["active"]:
            self.pay(org)
        tok = self.tok(self.s.invite_new(org)["link"])
        self.s.bot_invite_preview(rel, tok)
        self.s.bot_accept_invite(rel, name, tok)
        code = self.s.tv_pair_start(tv, "Телевизор в гостиной")["code"]
        self.s.bot_bind_preview(rel, code)
        self.s.bot_bind_tv(rel, code, "Телевизор в гостиной")
        return tv

    def help(self, tv="tvtoken-1", crid="c1", probe=GOOD):
        return self.s.tv_help(tv, {"client_req_id": crid, "vpn_state": "no_traffic", "net_state": "node_refused", "probe": probe})["id"]

    def to_consent(self, tv="tvtoken-1", org=ORG, node="Лёд"):
        rid = self.help(tv)
        pid = self.s.propose(org, rid, node)["prop_id"]
        return rid, pid, self.s.tv_consent(tv, rid, pid, "accept")["consent_id"]


class Payments(unittest.TestCase):
    def test_button_does_not_activate_only_confirmed_event_does(self):
        w = W()
        w.s.buy(ORG)
        self.assertFalse(w.s.info(ORG)["entitlement"]["active"])          # «Оплатить»/открытие страницы не активируют
        w.pay()
        self.assertTrue(w.s.info(ORG)["entitlement"]["active"])

    def test_bad_signature_and_amount(self):
        w = W()
        oid = w.s.buy(ORG)["order_id"]
        ev = json.dumps({"ext_id": "x", "kind": "succeeded", "order_id": oid, "amount": 99}).encode()
        self.assertEqual(err(w.s.billing_event, ev, "00"), 401)
        bad = json.dumps({"ext_id": "x", "kind": "succeeded", "order_id": oid, "amount": 1}).encode()
        self.assertEqual(err(w.s.billing_event, bad, hmac.new(w.s.billing_secret.encode(), bad, hashlib.sha256).hexdigest()), 400)

    def test_replay_does_not_double_period(self):
        w = W()
        oid = w.pay(ext="same")
        end = w.s.addon_until(ORG)
        w.event(oid, "succeeded", "same")
        w.event(oid, "succeeded", "other-ext")      # тот же заказ, другое событие
        self.assertEqual(w.s.addon_until(ORG), end)

    def test_cancel_refund_and_recompute(self):
        w = W()
        oid1 = w.pay()
        oid2 = w.pay()                                # продление: два валидных платежа
        self.assertGreater(w.s.addon_until(ORG), time.time() + 59 * 86400)
        w.event(oid2, "refunded", "r2")               # пересчёт по оставшимся действительным
        self.assertLess(w.s.addon_until(ORG), time.time() + 31 * 86400)
        self.assertTrue(w.s.entitlement(ORG)["active"])
        w.event(oid1, "refunded", "r1")
        self.assertFalse(w.s.entitlement(ORG)["active"])
        o = w.s.buy(ORG)["order_id"]
        w.event(o, "canceled", "c1")
        self.assertFalse(w.s.entitlement(ORG)["active"])

    def test_dates_show_both_terms_and_remainder(self):
        w = W()
        w.e.main[ORG] = int(time.time()) + 10 * 86400              # основная кончается раньше, чем +30 дней дополнения
        ap = w.s.info(ORG)["entitlement"]["after_purchase"]
        self.assertTrue(ap["paid_longer"])
        self.assertAlmostEqual(ap["eff_end"], w.e.main[ORG], delta=5)
        self.assertGreater(ap["remainder_until"], ap["eff_end"])
        w.pay()
        e = w.s.info(ORG)["entitlement"]
        self.assertTrue(e["active"] and e["paid_longer"])
        w.e.offset += 11 * 86400                                    # основная кончилась
        self.assertFalse(w.s.entitlement(ORG)["active"])
        w.e.main[ORG] = int(time.time() + w.e.offset) + 60 * 86400  # продлили основную: остаток заработал
        self.assertTrue(w.s.entitlement(ORG)["active"])

    def test_addon_expiry_and_main_expiry_close_requests(self):
        w = W()
        tv = w.bound()
        rid = w.help(tv)
        w.e.main[ORG] = int(time.time() + w.e.offset) - 10         # основная подписка организатора закончилась
        self.assertEqual(err(w.s.tv_state, tv, rid), None)           # ТВ ещё достучится, но активности нет
        self.assertFalse(w.s.tv_state(tv, rid)["active"])
        self.assertEqual(w.s.tv_state(tv, rid)["request"]["status"], "revoked")

    def test_buy_needs_main_subscription_and_flag(self):
        w = W()
        w.e.main[ORG] = 0
        self.assertEqual(err(w.s.buy, ORG), 402)
        w.e.main[ORG] = int(time.time()) + 86400 * 30
        w.s.set_enabled(False)
        self.assertEqual(err(w.s.buy, ORG), 423)
        self.assertEqual(err(w.s.buy, 999), 403)                   # не пилот


class Seats(unittest.TestCase):
    def test_link_once_expired_revoked(self):
        w = W()
        w.pay()
        tok = w.tok(w.s.invite_new(ORG)["link"])
        w.s.bot_accept_invite(REL, "Мама", tok)
        self.assertEqual(err(w.s.bot_accept_invite, REL2, "Другой", tok), 410)     # открытие дважды
        i2 = w.s.invite_new(ORG)
        w.s.invite_rm(ORG, i2["id"])
        self.assertEqual(err(w.s.bot_accept_invite, REL2, "Другой", w.tok(i2["link"])), 410)
        i3 = w.s.invite_new(ORG)
        w.e.offset += C.TTL["invite"] + 5
        self.assertEqual(err(w.s.bot_accept_invite, REL2, "Другой", w.tok(i3["link"])), 410)

    def test_accept_requires_explicit_step_and_own_invite_rejected(self):
        w = W()
        w.pay()
        tok = w.tok(w.s.invite_new(ORG)["link"])
        w.s.bot_invite_preview(REL, tok)
        self.assertEqual(len(w.s.info(ORG)["seats"]), 0)            # просмотр не занимает место
        self.assertEqual(err(w.s.bot_accept_invite, ORG, "Я", tok), 400)

    def test_two_invites_one_last_slot_concurrent(self):
        w = W()
        w.pay()
        t1 = w.tok(w.s.invite_new(ORG)["link"])
        t2 = w.tok(w.s.invite_new(ORG)["link"])
        self.assertEqual(err(w.s.invite_new, ORG), 409)             # место зарезервировано приглашениями
        w.s.bot_accept_invite(REL, "Мама", t1)
        res = []
        def go(u, t): res.append(err(w.s.bot_accept_invite, u, "x", t))
        w.s.bot_accept_invite(300, "Брат", t2)                      # второе место
        self.assertEqual(w.s.info(ORG)["seats"].__len__(), 2)
        # теперь гонка за ОДНО место: освободим одно и два приглашения принимают параллельно
        sid = w.s.info(ORG)["seats"][0]["id"]
        w.s.seat_rm(ORG, sid)
        a = w.s.invite_new(ORG)
        tokens = [w.tok(a["link"])]
        # второе приглашение создать нельзя (лимит), поэтому гонка двух принимающих за один токен и один слот
        ts = [threading.Thread(target=go, args=(u, tokens[0])) for u in (400, 401)]
        [t.start() for t in ts]; [t.join() for t in ts]
        self.assertEqual(sorted(x or 0 for x in res), [0, 410])
        self.assertEqual(len(w.s.info(ORG)["seats"]), 2)

    def test_slot_limit_enforced_in_transaction_even_with_stale_invites(self):
        w = W()
        w.pay()
        t1 = w.tok(w.s.invite_new(ORG)["link"])
        t2 = w.tok(w.s.invite_new(ORG)["link"])
        # имитация «старого» третьего приглашения напрямую в БД: лимит всё равно держится при принятии
        w.s.db.execute("INSERT INTO svoi_invites(org_id,token_hash,status,created,expires) VALUES(?,?,?,?,?)",
                       (ORG, C.H("third"), "pending", w.s.now(), w.s.now() + 999))
        w.s.bot_accept_invite(REL, "a", t1)
        w.s.bot_accept_invite(REL2, "b", t2)
        self.assertEqual(err(w.s.bot_accept_invite, 300, "c", "third"), 409)

    def test_bind_code_attempt_limit_and_distinct_steps(self):
        w = W()
        w.pay()
        w.s.bot_accept_invite(REL, "Мама", w.tok(w.s.invite_new(ORG)["link"]))
        for _ in range(C.CODE_FAILS_MAX):
            self.assertEqual(err(w.s.bot_bind_tv, REL, "000000", "x"), 400)
        real = w.s.tv_pair_start("tv-x", "ТВ")["code"]
        self.assertEqual(err(w.s.bot_bind_tv, REL, real, "x"), 429)  # перебор остановлен
        self.assertEqual(w.s.info(REL)["relative"]["status"], "accepted")      # принятие ≠ привязка

    def test_code_expires_and_is_hashed(self):
        w = W()
        w.pay()
        w.s.bot_accept_invite(REL, "Мама", w.tok(w.s.invite_new(ORG)["link"]))
        code = w.s.tv_pair_start("tv-x", "ТВ")["code"]
        rows = w.s.qa("SELECT * FROM svoi_tvcodes")
        self.assertNotIn(code, [c for r in rows for c in tuple(r)])
        w.e.offset += C.TTL["tvcode"] + 1
        self.assertEqual(err(w.s.bot_bind_tv, REL, code, "x"), 400)

    def test_replace_tv_and_revoke_both_sides(self):
        w = W()
        tv = w.bound()
        rid = w.help(tv)
        code = w.s.tv_pair_start("tv-new", "Кухня")["code"]
        self.assertEqual(w.s.bot_bind_preview(REL, code)["replaces"], "Телевизор в гостиной")
        w.s.bot_bind_tv(REL, code, "Кухня")
        self.assertEqual(err(w.s.tv_state, tv, rid), 403)           # старый ТВ потерял доступ немедленно
        self.assertEqual(err(w.s.tv_state, "tv-new", None), None)
        sid = w.s.info(ORG)["seats"][0]["id"]
        w.s.seat_rm(ORG, sid)
        self.assertEqual(err(w.s.tv_state, "tv-new", None), 403)
        w.pay()  # неважно
        w.bound(rel=REL2, tv="tv-r2", name="Папа")
        sid2 = w.s.info(REL2)["relative"]["seat_id"]
        w.s.rel_leave(REL2, sid2)                                   # выход самим близким
        self.assertEqual(err(w.s.tv_state, "tv-r2", None), 403)
        self.assertEqual(w.s.info(REL2)["role"], "none")

    def test_personal_rights_independent(self):
        w = W()
        w.bound()
        w.e.main[REL] = int(time.time()) + 5 * 86400                 # личная подписка близкого
        sid = w.s.info(ORG)["seats"][0]["id"]
        w.s.seat_rm(ORG, sid)
        self.assertEqual(w.e.main[REL] > time.time(), True)           # отзыв «Свои» её не трогает


class Help(unittest.TestCase):
    def test_full_happy_path_with_dedup(self):
        w = W()
        tv = w.bound()
        rid = w.help(tv)
        self.assertEqual(w.help(tv), rid)                            # повторная доставка — тот же запрос
        self.assertEqual(err(w.help, tv, "c2"), 409)                 # один активный запрос на ТВ
        sink = [m for m in w.e.sink if "просит помощи" in m["text"]]
        self.assertEqual(len(sink), 1)                               # одно адресное уведомление
        r = w.s.req(ORG, rid)["request"]
        self.assertEqual([c["allowed"] for c in r["candidates"]], [True, True, False])   # «Чужой» нет в каталоге
        pid = w.s.propose(ORG, rid, "Лёд")["prop_id"]
        self.assertEqual(w.s.tv_state(tv, rid)["request"]["prop_id"], pid)
        cid = w.s.tv_consent(tv, rid, pid, "accept")["consent_id"]
        self.assertEqual(w.s.tv_consent(tv, rid, pid, "accept")["consent_id"], cid)   # двойной клик — то же согласие
        self.assertEqual(w.s.tv_apply(tv, rid, cid)["node"], "Лёд")
        self.assertEqual(err(w.s.tv_apply, tv, rid, cid), 409)                        # одна попытка на согласие
        self.assertEqual(w.s.tv_report(tv, rid, cid, "restored")["outcome"], "restored")
        self.assertEqual(w.s.tv_report(tv, rid, cid, "unknown")["outcome"], "restored")  # дубль/опоздавший не меняют итог
        self.assertEqual(w.s.req(ORG, rid)["request"]["outcome_text"], "Соединение восстановлено")
        self.assertTrue(any("восстановлено" in m["text"] for m in w.e.sink))
        for m in w.e.sink:                                           # в уведомлениях нет ключей/ссылок подписки
            self.assertNotRegex(m["text"], r"vless|vmess|trojan|://")

    def test_decline_keeps_previous_and_proposal_unavailable(self):
        w = W()
        tv = w.bound()
        rid = w.help(tv)
        pid = w.s.propose(ORG, rid, "Лёд")["prop_id"]
        w.s.tv_consent(tv, rid, pid, "decline")
        st = w.s.tv_state(tv, rid)["request"]
        self.assertEqual((st["status"], st["consent_id"], st["prop_id"]), ("declined", "", ""))
        self.assertEqual(err(w.s.tv_consent, tv, rid, pid, "accept"), 409)
        self.assertEqual(err(w.s.tv_apply, tv, rid, "x"), 409)
        self.assertEqual(w.s.req(ORG, rid)["request"]["proposed"], "")

    def test_revoke_before_apply_blocks_apply(self):
        w = W()
        tv = w.bound()
        rid, pid, cid = w.to_consent(tv)
        w.s.seat_rm(ORG, w.s.info(ORG)["seats"][0]["id"])
        self.assertEqual(err(w.s.tv_apply, tv, rid, cid), 403)
        self.assertEqual(w.s.req(ORG, rid)["request"]["status"], "revoked")

    def test_leave_before_apply(self):
        w = W()
        tv = w.bound()
        rid, pid, cid = w.to_consent(tv)
        w.s.rel_leave(REL, w.s.info(REL)["relative"]["seat_id"])
        self.assertEqual(err(w.s.tv_apply, tv, rid, cid), 403)

    def test_cross_tenant_isolation(self):
        w = W()
        tv = w.bound()
        w.bound(org=ORG2, rel=REL2, tv="tv-2", name="Папа")
        rid = w.help(tv)
        self.assertEqual(err(w.s.req, ORG2, rid), 404)               # чужой организатор
        self.assertEqual(err(w.s.propose, ORG2, rid, "Лёд"), 404)
        self.assertEqual(err(w.s.recheck, ORG2, rid), 404)
        self.assertEqual(err(w.s.tv_state, "tv-2", rid), 404)        # чужой ТВ
        self.assertEqual(err(w.s.tv_cancel, "tv-2", rid), 404)
        pid = w.s.propose(ORG, rid, "Лёд")["prop_id"]
        self.assertEqual(err(w.s.tv_consent, "tv-2", rid, pid, "accept"), 404)
        self.assertEqual(err(w.s.tv_state, "unknown-token", rid), 403)
        self.assertEqual(err(w.s.req, 555, rid), 403)                # не из пилота

    def test_stale_probe_forces_recheck_and_bad_node_refused(self):
        w = W()
        tv = w.bound()
        rid = w.help(tv)
        self.assertEqual(err(w.s.propose, ORG, rid, "Чужой"), 400)
        w.e.offset += C.TTL["probe_fresh"] + 5
        self.assertEqual(err(w.s.propose, ORG, rid, "Лёд"), 409)
        self.assertTrue(w.s.tv_state(tv, rid)["request"]["recheck"])
        w.s.tv_probe(tv, rid, GOOD)
        self.assertFalse(w.s.tv_state(tv, rid)["request"]["recheck"])
        w.s.propose(ORG, rid, "Лёд")
        self.assertEqual(err(w.s.propose, ORG, rid, "Тайга"), 400)    # узел не прошёл проверку

    def test_expiry_of_proposal_consent_request_and_late_callbacks(self):
        w = W()
        tv = w.bound()
        rid = w.help(tv)
        pid = w.s.propose(ORG, rid, "Лёд")["prop_id"]
        w.e.offset += C.TTL["proposal"] + 1
        self.assertEqual(err(w.s.tv_consent, tv, rid, pid, "accept"), 409)   # просроченное предложение
        w.s.tv_probe(tv, rid, GOOD)
        pid2 = w.s.propose(ORG, rid, "Лёд")["prop_id"]
        cid = w.s.tv_consent(tv, rid, pid2, "accept")["consent_id"]
        w.e.offset += C.TTL["consent"] + 1
        self.assertEqual(err(w.s.tv_apply, tv, rid, cid), 409)                # просроченное согласие
        w.e.offset += C.TTL["request"] + 1
        self.assertEqual(w.s.tv_state(tv, rid)["request"]["status"], "expired")
        self.assertEqual(err(w.s.tv_probe, tv, rid, GOOD), 409)               # устаревшее не оживает

    def test_apply_timeout_closes_as_unknown_and_late_report_ignored(self):
        w = W()
        tv = w.bound()
        rid, pid, cid = w.to_consent(tv)
        w.s.tv_apply(tv, rid, cid)
        w.e.offset += C.TTL["applying"] + 1
        self.assertEqual(w.s.tv_state(tv, rid)["request"]["outcome"], "unknown")
        self.assertEqual(w.s.tv_report(tv, rid, cid, "restored")["outcome"], "unknown")   # команда не оживает

    def test_disabled_during_apply_rejects_late_reports_without_success_or_notification(self):
        w = W()
        tv = w.bound()
        rid, _, cid = w.to_consent(tv)
        w.s.tv_apply(tv, rid, cid)
        w.s.set_enabled(False)
        before = len(w.e.sink)
        for result in ("restored", "restored", "unknown"):
            self.assertEqual(w.s.tv_report(tv, rid, cid, result), {"ok": True, "outcome": None, "final": True})
        self.assertEqual(w.s.tv_state(tv, rid)["request"]["status"], "revoked")
        self.assertEqual(w.s.metrics()["restored"], 0)
        self.assertEqual(len(w.e.sink), before)
        w.s.set_enabled(True)
        self.assertTrue(w.s.entitlement(ORG)["active"])

    def test_cancel_and_new_request_after(self):
        w = W()
        tv = w.bound()
        rid = w.help(tv)
        w.s.tv_cancel(tv, rid)
        self.assertEqual(w.s.req(ORG, rid)["request"]["status"], "cancelled")
        self.assertNotEqual(w.help(tv, crid="c9"), rid)

    def test_probe_data_minimal_and_purged(self):
        w = W()
        tv = w.bound()
        rid = w.help(tv, probe={"cur": {"name": "Тайга", "ok": False, "ms": 5, "why": "refused", "ip": "1.2.3.4", "domain": "x.ru"}, "cands": []})
        raw = w.s.q1("SELECT probe FROM svoi_requests WHERE id=?", rid)["probe"]
        self.assertNotIn("1.2.3.4", raw)
        self.assertNotIn("x.ru", raw)
        w.s.tv_cancel(tv, rid)
        w.e.offset += C.TTL["tech_retention"] + 5
        w.s.info(ORG)
        self.assertIsNone(w.s.q1("SELECT probe FROM svoi_requests WHERE id=?", rid)["probe"])

    def test_flag_off_blocks_everything_but_keeps_paid_rights(self):
        w = W()
        tv = w.bound()
        rid = w.help(tv)
        w.s.set_enabled(False)
        self.assertEqual(err(w.s.invite_new, ORG), 423)
        self.assertEqual(err(w.s.propose, ORG, rid, "Лёд"), 423)
        self.assertEqual(err(w.help, tv, "new"), 423)
        st = w.s.tv_state(tv, None)
        self.assertEqual((st["enabled"], st["active"]), (False, False))
        self.assertEqual(w.s.req(ORG, rid)["request"]["status"], "revoked")
        self.assertGreater(w.s.addon_until(ORG), time.time())          # оплаченное право сохранено
        w.s.set_enabled(True)                                          # восстановление обслуживания
        self.assertTrue(w.s.entitlement(ORG)["active"])
        self.assertTrue(w.s.tv_state(tv, None)["active"])

    def test_user_outside_pilot_and_old_client(self):
        w = W()
        self.assertEqual(w.s.info(777)["role"], "none")
        self.assertEqual(err(w.s.tv_state, "old-client-token", None), 403)    # штатные потоки не затронуты, «Свои» просто нет

    def test_rate_limit(self):
        w = W()
        tv = w.bound()
        res = [err(w.s.tv_state, tv, None) for _ in range(C.TV_RATE[0] + 5)]
        self.assertIn(429, res)


class Auth(unittest.TestCase):
    def test_init_data(self):
        token = "123:ABC"
        user = json.dumps({"id": 42})
        kv = {"auth_date": str(int(time.time())), "user": user}
        chk = "\n".join(f"{k}={kv[k]}" for k in sorted(kv))
        key = hmac.new(b"WebAppData", token.encode(), hashlib.sha256).digest()
        kv["hash"] = hmac.new(key, chk.encode(), hashlib.sha256).hexdigest()
        raw = urllib.parse.urlencode(kv)
        self.assertEqual(C.verify_init_data(raw, token)["id"], 42)
        self.assertIsNone(C.verify_init_data(raw.replace("42", "43"), token))
        self.assertIsNone(C.verify_init_data(raw, "other:token"))
        self.assertIsNone(C.verify_init_data(raw, token, now=time.time() + 10 * 86400))


class Metrics(unittest.TestCase):
    def test_metrics_counts_and_unavailable(self):
        w = W()
        tv = w.bound()
        rid, pid, cid = w.to_consent(tv)
        w.s.tv_apply(tv, rid, cid)
        w.s.tv_report(tv, rid, cid, "restored")
        m = w.s.metrics()
        self.assertEqual((m["paid"], m["bound_tv"], m["help_requested"], m["restored"]), (1, 1, 1, 1))
        self.assertTrue(str(m["offered_to_buy"]).startswith("unavailable"))
        self.assertIsNone(m["costs_input"]["support"])


if __name__ == "__main__":
    unittest.main()
