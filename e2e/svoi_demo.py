#!/usr/bin/env python3
"""Демонстрация «Свои» на эмуляторе Android TV: сценарий проходит через интерфейс самого APK (пульт: стрелки/OK).

Реальные компоненты: APK (тестовая сборка), эмулятор Android TV, ядро VPN в APK, два узла xray на хосте, серверное ядро «Свои».
Имитация: Telegram (приёмник сообщений, действия бота и Mini App — теми же HTTP-вызовами), платёжный провайдер, контрольный адрес
(условный адрес внутри туннеля, оба тестовых узла направляют запрос на локальный сервер).
Результат: demo_out/RESULT.md + скриншоты, записи экрана, журналы узлов и сервера.
"""
import json
import os
import re
import subprocess
import sys
import time
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET

OUT = "demo_out"
BASE = "http://127.0.0.1:8099"
PKG = "com.siberiaconnect.vpn.tv.svoitest"
ORG, REL = 100, 200
NODE_SRC = {"Тайга": "127.0.0.2", "Лёд": "127.0.0.3"}      # исходящий адрес узла (sendThrough) = то, что видит контрольный адрес
CHECKS = []
os.makedirs(OUT, exist_ok=True)


def log(*a):
    print(time.strftime("%H:%M:%S"), *a, flush=True)


def sh(*a, timeout=60):
    return subprocess.run(a, capture_output=True, timeout=timeout)


def adb(*a, timeout=60):
    return sh("adb", *a, timeout=timeout).stdout.decode("utf8", "replace")


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        raise RuntimeError("The local test fixture must not redirect")


LOCAL = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirect())


def http(path, body=None, **hdr):
    req = urllib.request.Request(BASE + path, json.dumps(body or {}).encode(), {"Content-Type": "application/json", **hdr})
    try:
        with LOCAL.open(req, timeout=10) as r:
            return json.loads(r.read())
    except urllib.error.HTTPError as e:
        return {"ok": False, "http": e.code, **json.loads(e.read() or b"{}")}


def helper(op, body=None):
    return http(f"/app/api/svoi/{op}", body, **{"X-Test-User": str(ORG)})


def bot(op, body):
    return http(f"/bot/{op}", body, **{"X-Bot-Secret": "test-bot"})


def check(name, ok, detail=""):
    CHECKS.append((name, bool(ok), detail))
    log(("PASS" if ok else "FAIL"), name, detail)
    return ok


# ---------- интерфейс эмулятора ----------
def dump():
    # Не используем дамп предыдущего экрана, если новый запрос не удался.
    path = f"/sdcard/svoi_{time.monotonic_ns()}.xml"
    if sh("adb", "shell", "uiautomator", "dump", path).returncode:
        return []
    raw = sh("adb", "exec-out", "cat", path).stdout.decode("utf8", "replace")
    try:
        root = ET.fromstring(raw)
    except ET.ParseError:
        return []
    return [{"text": n.get("text", ""), "focused": n.get("focused") == "true",
             "package": n.get("package", ""), "id": n.get("resource-id", ""),
             "bounds": n.get("bounds", ""), "enabled": n.get("enabled") == "true"} for n in root.iter("node")]


def choices_fit(first, second):
    """Проверяем именно начальное положение до движения фокуса. Отсечённый нижний край не проходит."""
    sizes = re.findall(r"(?:Physical|Override) size: (\d+)x(\d+)", adb("shell", "wm", "size"))
    if not sizes:
        return False
    width, height = map(int, sizes[-1])
    buttons = {n["text"]: n for n in dump() if n["package"] == PKG and n["enabled"]}
    if not all(t in buttons for t in (first, second)) or not buttons[first]["focused"]:
        return False
    for label in (first, second):
        coords = [int(x) for x in re.findall(r"-?\d+", buttons[label]["bounds"])]
        if len(coords) != 4:
            return False
        x1, y1, x2, y2 = coords
        if not (0 < x1 < x2 < width and 0 < y1 < y2 < height):
            return False
    return True


def texts():
    return " | ".join(n["text"] for n in dump() if n["text"])


def wait_text(sub, timeout=60, step=2):
    end = time.time() + timeout
    while time.time() < end:
        t = texts()
        if sub in t:
            return True
        time.sleep(step)
    return False


def key(k):
    adb("shell", "input", "keyevent", k)
    time.sleep(0.8)


def vpn_dialog(nodes):
    """Строго стандартный английский диалог Android 14 и предложение именно от этого приложения."""
    if not nodes or {n["package"] for n in nodes} != {"com.android.vpndialogs"}:
        return False
    title = any(n["text"].strip().casefold() == "connection request" for n in nodes)
    warning = any(n["id"] == "com.android.vpndialogs:id/warning"
                  and re.match(r"^Siberia Connect(?: TV)? wants to set up a VPN connection\b",
                               " ".join(n["text"].split())) for n in nodes)
    ok = [n for n in nodes if n["id"] == "android:id/button1" and n["text"].strip().upper() == "OK"]
    cancel = any(n["id"] == "android:id/button2" and n["text"].strip().upper() == "CANCEL" for n in nodes)
    return title and warning and cancel and len(ok) == 1 and ok[0]["enabled"]


def accept_vpn_prompt():
    deadline = time.monotonic() + 90
    moves = iter(["RIGHT", "DOWN", "LEFT", "UP"] * 2)
    while time.monotonic() < deadline:
        nodes = dump()
        if not nodes or {n["package"] for n in nodes} == {PKG}:
            time.sleep(1)
            continue
        if not vpn_dialog(nodes):
            raise RuntimeError("Unexpected VPN dialog: no confirmation sent")
        if any(n["id"] == "android:id/button1" and n["focused"] and n["enabled"]
               and n["text"].strip().upper() == "OK" for n in nodes):
            key("KEYCODE_DPAD_CENTER")
            check("штатный диалог VPN: фокус на OK для тестового приложения", True)
            return
        direction = next(moves, None)
        if not direction:
            raise RuntimeError("Cannot focus OK in Android VPN dialog")
        key("KEYCODE_DPAD_" + direction)
    raise RuntimeError("No Android VPN prompt")


def focus_to(sub, tries=10):
    """Пультом (вниз/вверх) подвести фокус к кнопке с текстом sub."""
    seq = (["KEYCODE_DPAD_DOWN"] * 4 + ["KEYCODE_DPAD_RIGHT"] + ["KEYCODE_DPAD_UP"] * 5 + ["KEYCODE_DPAD_LEFT"]) * 2
    for i in range(len(seq) + 1):
        if any(sub in n["text"] for n in dump() if n["focused"] and n["enabled"] and n["package"] == PKG):
            return True
        key(seq[i % len(seq)])
    return any(sub in n["text"] for n in dump() if n["focused"] and n["enabled"] and n["package"] == PKG)


def click(sub):
    """OK нажимаем только когда фокус пультом доведён до нужной кнопки; иначе сценарий останавливается (никаких случайных нажатий)."""
    if not focus_to(sub):
        check(f"фокус пультом доведён до «{sub}»", False, texts())
        raise RuntimeError(f"нет фокуса на «{sub}»")
    key("KEYCODE_DPAD_CENTER")


def shot(name):
    open(f"{OUT}/{name}.png", "wb").write(sh("adb", "exec-out", "screencap", "-p").stdout)
    open(f"{OUT}/{name}.txt", "w", encoding="utf8").write(texts())


class Rec:
    def __init__(self, name):
        self.name = name
        self.p = subprocess.Popen(["adb", "shell", "screenrecord", "--time-limit", "170", f"/sdcard/{name}.mp4"])
        time.sleep(2)

    def stop(self):
        adb("shell", "kill -2 $(pidof screenrecord)")
        time.sleep(4)
        try:
            self.p.wait(timeout=15)
        except Exception:
            self.p.kill()
        sh("adb", "pull", f"/sdcard/{self.name}.mp4", f"{OUT}/{self.name}.mp4", timeout=120)


def ctl_lines():
    """Строки «CTL from <ip>» из журнала сервера: 127.0.0.1 — прямой запрос, 127.0.0.2 — через узел «Тайга», 127.0.0.3 — через «Лёд»."""
    try:
        return [l.split()[-1] for l in open(f"{OUT}/server.log", encoding="utf8", errors="replace") if l.startswith("CTL from")]
    except FileNotFoundError:
        return []


def xray_accepts(node_file):
    try:
        return sum(1 for l in open(f"{OUT}/{node_file}", encoding="utf8", errors="replace") if "accepted" in l)
    except FileNotFoundError:
        return 0


def wait_request(timeout=90):
    end = time.time() + timeout
    while time.time() < end:
        act = helper("info").get("active_requests", [])
        if act:
            return act[0]
        time.sleep(2)
    return None


def main():
    # --- организатор: оплата → приглашение → место ---
    http("/test/flag", {"on": True})
    http("/test/pilot", {"uid": ORG, "name": "Антон"})
    http("/test/main_exp", {"uid": ORG, "days": 90})
    order = helper("buy")
    check("оплата: заказ создан, услуга ещё не активна", order.get("ok") and not helper("info")["entitlement"]["active"])
    http("/test/order_pay", {"ext_id": "demo-pay-1", "order_id": order["order_id"]})
    check("оплата подтверждена событием провайдера (тестовый режим)", helper("info")["entitlement"]["active"])
    tok = helper("invite_new")["link"].split("start=svoi_")[1]
    pv = bot("invite_preview", {"uid": REL, "token": tok})
    bot("invite_accept", {"uid": REL, "name": "Мама", "token": tok})
    check("приглашение принято близким (бот — приёмник сообщений)", pv.get("ok") and helper("info")["seats"][0]["status"] == "accepted")

    # --- установка и запуск APK ---
    adb("shell", "monkey", "-p", PKG, "-c", "android.intent.category.LEANBACK_LAUNCHER", "1")
    check("ТВ показывает вход (код привязки)", wait_text("Siberia Connect", 60))
    shot("01_pair_screen")
    code = None
    for _ in range(30):
        c = http("/test/pairs").get("codes", [])
        if c:
            code = c[-1]
            break
        time.sleep(2)
    check("ТВ запросил код привязки у тестового сервера", bool(code))
    shown = code in texts().replace(" ", "").replace("-", "")
    log("код виден в дампе UI:", shown)      # справочно: на экране входа код может быть только в QR
    pvb = bot("bind_preview", {"uid": REL, "code": code})
    check("близкий видит устройство перед привязкой", pvb.get("ok"), pvb.get("device", ""))
    bot("bind", {"uid": REL, "code": code, "tv_name": "Телевизор в гостиной"})
    check("ТВ вошёл по коду, привязанному близким, и показывает главный экран", wait_text("Подключить", 90))
    shot("02_main_screen")

    # --- подключение VPN на самом ТВ ---
    click("Подключить")
    accept_vpn_prompt()
    ok = wait_text("Подключено", 150)
    shot("03_connected")
    check("VPN на ТВ подключён через узел (ядро в APK)", ok)
    if not ok:
        return
    check("на ТВ появилась кнопка «Попросить помощи» (место «Свои» привязано)", wait_text("Попросить помощи", 60))
    time.sleep(4)

    # ======== Сценарий 1: помощь → предложение другого узла → «Переключить» ========
    rec = Rec("demo_accept")
    c0 = len(ctl_lines())
    click("Попросить помощи")
    check("экран подтверждения запроса: получатель и состав данных", wait_text("Получатель", 15))
    check("до движения пульта видны обе кнопки запроса", choices_fit("Отправить", "Назад"))
    shot("04_help_confirm")
    click("Отправить")
    rid = wait_request()
    check("запрос с пульта дошёл до помощника", bool(rid))
    shot("05_request_sent")
    msgs = http("/test/sink")["messages"]
    check("помощник получил одно личное сообщение без ключей", len([m for m in msgs if "просит помощи" in m["text"]]) == 1
          and not any("vless" in m["text"] or "://" in m["text"] for m in msgs))
    r = helper("req", {"id": rid})["request"]
    cur = (r.get("current") or {}).get("name")
    others = [c for c in r["candidates"] if c["allowed"]]
    check("помощник видит текущий узел и проверенных кандидатов", cur in NODE_SRC and len(others) >= 1, f"текущий={cur}, кандидаты={[c['name'] for c in others]}")
    target = [n for n in NODE_SRC if n != cur][0]
    before = ctl_lines()[c0:]
    tunnel_before = [x for x in before if x != "127.0.0.1"]
    check("ДО переключения контрольный запрос шёл через первый узел", NODE_SRC[cur] in tunnel_before and NODE_SRC[target] not in tunnel_before,
          f"узел {cur} ({NODE_SRC[cur]}); журнал сервера: {before}")
    p = helper("propose", {"id": rid, "node": target})
    check("помощник предложил другой узел", p.get("ok"), f"«{target}»")
    check("ТВ показывает «Антон предлагает переключить VPN на …»", wait_text(f"Антон предлагает переключить VPN на «{target}»", 30))
    check("обе кнопки предложения видны до прокрутки", choices_fit("Переключить", "Отклонить"))
    shot("06_proposal_on_tv")
    c1 = len(ctl_lines())
    click("Переключить")
    done = wait_text("Соединение восстановлено", 120)
    shot("07_result_on_tv")
    check("результат на ТВ: «Соединение восстановлено»", done)
    after = ctl_lines()[c1:]
    tunnel_after = [x for x in after if x != "127.0.0.1"]
    check("ПОСЛЕ переключения контрольный запрос шёл через второй узел", NODE_SRC[target] in tunnel_after and NODE_SRC[cur] not in tunnel_after[-1:],
          f"узел {target} ({NODE_SRC[target]}); журнал сервера: {after}")
    res = helper("req", {"id": rid})["request"]
    check("результат у помощника совпадает", res["outcome"] == "restored" and res["outcome_text"] == "Соединение восстановлено", res["outcome_text"])
    check("помощник получил итог сообщением", any("восстановлено" in m["text"] for m in http("/test/sink")["messages"]))
    rec.stop()
    click("Готово")
    time.sleep(3)

    # ======== Сценарий 2: «Отклонить» — текущий узел сохраняется ========
    rec = Rec("demo_decline")
    click("Попросить помощи")
    wait_text("Получатель", 15)
    click("Отправить")
    rid2 = wait_request()
    check("второй запрос дошёл до помощника", bool(rid2) and rid2 != rid)
    r2 = helper("req", {"id": rid2})["request"]
    check("перед отказом текущий узел — выбранный на предыдущем шаге", (r2.get("current") or {}).get("name") == target, str((r2.get("current") or {}).get("name")))
    helper("propose", {"id": rid2, "node": cur})
    wait_text(f"предлагает переключить VPN на «{cur}»", 30)
    shot("08_second_proposal")
    if not check("с пульта доступен отказ", focus_to("Отклонить")):
        return
    time.sleep(7)
    if not check("опрос не сбросил фокус с отказа", any(
            n["package"] == PKG and n["enabled"] and n["focused"] and n["text"] == "Отклонить" for n in dump())):
        return
    click("Отклонить")
    check("ТВ: «Вы отклонили предложение. Ничего не менялось.»", wait_text("Ничего не менялось", 30))
    shot("09_declined")
    time.sleep(3)
    rec.stop()
    st = helper("req", {"id": rid2})["request"]
    check("у помощника запрос закрыт как отклонённый", st["status"] == "declined", st["status"])
    click("Назад")
    time.sleep(2)
    shot("10_after_decline")
    # Только новая проверка из самого APK ПОСЛЕ отказа доказывает, что туннель остался прежним.
    # Повторное согласие с настоящими id и сессией проверяется отдельно в e2e_svoi.scenario_decline.
    c2 = len(ctl_lines())
    click("Попросить помощи")
    click("Отправить")
    rid3 = wait_request()
    if not check("получен отдельный контрольный запрос после отказа", bool(rid3) and rid3 not in (rid, rid2)):
        return
    r3 = helper("req", {"id": rid3})["request"]
    after_decline = ctl_lines()[c2:]
    tail = [x for x in after_decline if x != "127.0.0.1"]
    check("после отказа трафик по-прежнему через второй узел",
          (r3.get("current") or {}).get("name") == target and bool(tail) and set(tail) == {NODE_SRC[target]},
          f"журнал сервера после отказа: {after_decline}")
    click("Отменить запрос")
    check("контрольный запрос закрыт с пульта", wait_text("Попросить помощи", 30)
          and helper("req", {"id": rid3})["request"]["status"] == "cancelled")
    # Подтверждаем четвёртое предложение. «Назад» во время применения закрывает только экран.
    click("Попросить помощи")
    click("Отправить")
    rid4 = wait_request()
    if not check("запрос на проверку «Назад» отдельный", bool(rid4) and rid4 not in (rid, rid2, rid3)):
        return
    if not check("обратное предложение получено", helper("propose", {"id": rid4, "node": cur}).get("ok")
                 and wait_text(f"предлагает переключить VPN на «{cur}»", 30)):
        return
    start = len(ctl_lines())
    click("Переключить")
    end = time.monotonic() + 5
    status = None
    while time.monotonic() < end:
        status = helper("req", {"id": rid4})["request"]["status"]
        if status in ("applying", "done"):
            break
        time.sleep(0.1)
    if not check("перед «Назад» операция действительно началась", status == "applying"):
        return
    key("KEYCODE_BACK")
    if not check("экран закрыт, операция завершилась на главном экране", wait_text("Попросить помощи", 120)):
        return
    result = helper("req", {"id": rid4})["request"]
    check("«Назад» не прервал отчёт помощнику", result["status"] == "done" and result["outcome"] == "restored")
    log_tail = [x for x in ctl_lines()[start:] if x != "127.0.0.1"]
    check("после «Назад» трафик пошёл через подтверждённый узел", bool(log_tail) and log_tail[-1] == NODE_SRC[cur])
    screen = texts()
    check("результат виден без возврата к диалогу", "Соединение восстановлено" in screen and "Готово" not in screen)
    log("метрики:", json.dumps(http("/test/metrics"), ensure_ascii=False))


if __name__ == "__main__":
    if (os.getenv("GITHUB_ACTIONS") != "true" or os.getenv("SVOI_DISPOSABLE") != "github-hosted"
            or os.getenv("SVOI_PKG") != PKG or not re.fullmatch(r"emulator-\d+", os.getenv("ANDROID_SERIAL", ""))):
        raise SystemExit("Run e2e/svoi_demo.sh on the isolated CI emulator")
    from svoi_net import verify
    verify(services=True)
    try:
        main()
    except Exception as e:                                   # любая неожиданность попадает в отчёт, артефакты сохраняются
        check("сценарий завершился без исключения", False, repr(e))
    finally:
        shot("99_final")
        bad = [c for c in CHECKS if not c[1]]
        with open(f"{OUT}/RESULT.md", "w", encoding="utf8") as f:
            f.write(f"# «Свои» — демонстрация на эмуляторе Android TV\n\nИТОГО: {len(CHECKS) - len(bad)}/{len(CHECKS)} PASS\n\n")
            for n, ok, d in CHECKS:
                f.write(f"- {'PASS' if ok else 'FAIL'} {n}" + (f" — {d}" if d else "") + "\n")
        sys.exit(1 if bad else 0)
