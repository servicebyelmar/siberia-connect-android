#!/usr/bin/env python3
"""E2E в эмуляторе: обновление Android-клиента по боевому каналу (version.json и APK скачивает само приложение).

Источники версий:
  PUBLIC_APK — публичный APK ДО смены канала (его сохранили перед выпуском; обновляет СТАРЫЙ апдейтер, как у пользователей);
  OLD_APK    — тот же код, что в релизе, но с меньшей версией (-PscVersionCode), подпись та же: проверка НОВОГО механизма запуска;
  NEW_APK    — опубликованный пакет, скачанный по публичной ссылке из канала (для «версия актуальна»).
Группы сценариев:
  L1  старый апдейтер: обновление поверх; ветка без разрешения «Установка из этого источника» — после возврата из настроек
      установка продолжается с уже скачанным файлом;  L2  отмена в окне Android — приложение остаётся рабочим.
  N1  новый механизм: «доступно обновление» (заставка, статус, «Позже»), установщик Android, данные на месте;
  N2  «версия актуальна» — ни заставки, ни уведомления;  N3  «сервер недоступен» — приложение открывается за секунды;
  N4  «Позже» закрывает заставку, нажатие «Подключить» не возвращает её и не запускает установщик;
  N5  разрешение на установку: возврат из настроек продолжает установку скачанного файла;  N6  отмена установки — главный экран.
Переменные: PUBLIC_APK, OLD_APK, NEW_APK, OUT, CHANNEL."""
import json, os, re, subprocess, sys, time, urllib.request
import xml.etree.ElementTree as ET

PKG = "com.siberiaconnect.vpn"
PUBLIC, OLD, NEW = os.environ["PUBLIC_APK"], os.environ["OLD_APK"], os.environ["NEW_APK"]
OUT = os.environ.get("OUT", "e2e_out")
CHANNEL = os.environ.get("CHANNEL", "https://sibir-cloud-api.site/dl/version.json")
os.makedirs(OUT, exist_ok=True)
RES = []
OVERLAY = r"Checking for updates|Downloading update|Confirm the installation|Allow installing from Siberia|Проверяю обновления|Скачиваю обновление|Подтвердите установку|Разрешите установку"


def adb(*a, timeout=180):
    p = subprocess.run(["adb"] + list(a), capture_output=True, text=True, timeout=timeout, errors="replace")
    return (p.stdout or "") + (p.stderr or "")


def sh(cmd, timeout=180):
    return adb("shell", cmd, timeout=timeout)


def log(m):
    print(m, flush=True)


def rec(sid, title, ok, detail=""):
    RES.append({"id": sid, "title": title, "ok": bool(ok), "detail": detail})
    log("[%s] %s — %s %s" % ("OK" if ok else "FAIL", sid, title, ("| " + detail) if detail else ""))


def shot(name):
    p = subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, timeout=60)
    open(os.path.join(OUT, name + ".png"), "wb").write(p.stdout)


def dump():
    for _ in range(4):
        sh("uiautomator dump /sdcard/u.xml")
        raw = subprocess.run(["adb", "exec-out", "cat", "/sdcard/u.xml"], capture_output=True, timeout=60).stdout
        try:
            root = ET.fromstring(raw)
        except ET.ParseError:
            time.sleep(1.5)
            continue
        out = []
        for n in root.iter("node"):
            m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds", ""))
            if m:
                out.append({"text": n.get("text", ""), "desc": n.get("content-desc", ""), "b": tuple(map(int, m.groups())),
                            "pkg": n.get("package", "")})
        if out:
            return out
        time.sleep(1.5)
    return []


def labels(nodes):
    return [x for n in nodes for x in (n["text"], n["desc"]) if x]


def find(nodes, rx):
    return [n for n in nodes if re.search(rx, n["text"] or "", re.I) or re.search(rx, n["desc"] or "", re.I)]


def tap(n):
    l, t, r, b = n["b"]
    sh("input tap %d %d" % ((l + r) // 2, (t + b) // 2))


def wait_ui(rx, timeout=60):
    t0 = time.time()
    nodes = []
    while time.time() - t0 < timeout:
        nodes = dump()
        hit = find(nodes, rx)
        if hit:
            return hit[0], nodes
        time.sleep(1.5)
    return None, nodes


def focus():
    return sh("dumpsys window | grep -E 'mCurrentFocus' | head -1").strip()


def version():
    m = re.search(r"versionName=(\S+)", sh("dumpsys package %s | grep versionName | head -1" % PKG))
    return m.group(1) if m else ""


def first_install():
    m = re.search(r"firstInstallTime=(.+)", sh("dumpsys package %s" % PKG))
    return m.group(1).strip() if m else ""


def start():
    sh("monkey -p %s -c android.intent.category.LAUNCHER 1" % PKG)


def stop():
    sh("am force-stop %s" % PKG)


def net(on):
    if on:
        sh("svc wifi enable; svc data enable")
    else:
        sh("svc wifi disable; svc data disable")
    time.sleep(4)


def fresh(apk, allow_install=True):
    adb("uninstall", PKG)
    out = adb("install", "-r", "-g", apk, timeout=300)      # -g: разрешения (уведомления) выданы, окно разрешений не перекрывает заставку
    if allow_install:
        sh("cmd appops set %s REQUEST_INSTALL_PACKAGES allow" % PKG)
    return out


def is_installer(nodes):
    return any(("packageinstaller" in n["pkg"]) for n in nodes)


def is_settings(nodes):
    return any(("settings" in n["pkg"]) and find([n], r"Allow from this source|Разрешить") for n in nodes)


def installer_button(nodes, rx):
    if not is_installer(nodes):
        return None
    return (find(nodes, rx) or [None])[0]


def wait_installer(rx, timeout=240):
    t0 = time.time()
    nodes = []
    while time.time() - t0 < timeout:
        nodes = dump()
        b = installer_button(nodes, rx)
        if b:
            return b, nodes
        time.sleep(2)
    return None, nodes


def wait_version(want, timeout=180):
    for _ in range(timeout // 3):
        if version() == want:
            return True
        time.sleep(3)
    return False


def grant_via_settings():
    """Экран «Установка неизвестных приложений»: включаем переключатель, возвращаемся."""
    t0 = time.time()
    while time.time() - t0 < 90:
        nodes = dump()
        sw = find(nodes, r"Allow from this source|Разрешить")
        if sw and any("settings" in n["pkg"] for n in nodes):
            shot("perm_settings")
            tap(sw[0])
            time.sleep(2)
            sh("input keyevent KEYCODE_BACK")
            return True
        time.sleep(2)
    return False


def main():
    meta = json.load(urllib.request.urlopen(CHANNEL, timeout=30))
    want = meta["version"]
    log("канал: %s (versionCode %s)" % (want, meta["versionCode"]))
    adb("root"); time.sleep(2)
    for k in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"):
        sh("settings put global %s 0" % k)
    net(True)
    try:
        # ───────── L1: старый апдейтер, ветка с разрешением на установку ─────────
        out = fresh(PUBLIC, allow_install=False)
        pv = version()
        rec("L1a", "публичная версия установлена (исходная для старого апдейтера)", "Success" in out and pv != want, "версия %s, канал %s" % (pv, want))
        t_first = first_install()
        start()
        hit, nodes = wait_ui(r"Доступно обновление", 90)
        shot("l1_dialog")
        rec("L1b", "старый клиент видит обновление из канала", bool(hit), "метки: " + ", ".join(labels(nodes)[:6]))
        if hit:
            tap((find(nodes, r"^Обновить$") or [hit])[0])
            granted = grant_via_settings()
            rec("L1c", "без разрешения открылись настройки «установка из этого источника»; разрешение включено", granted)
            b, nodes = wait_installer(r"^(Update|Install|Обновить|Установить)$")
            shot("l1_installer")
            rec("L1d", "после возврата из настроек установка продолжилась (скачанный файл → установщик Android)", bool(b), "метки: " + ", ".join(labels(nodes)[:6]))
            if b:
                tap(b)
                ok = wait_version(want)
                rec("L1e", "старый апдейтер доставил опубликованную версию поверх", ok, "версия %s" % version())
                rec("L1f", "это обновление, а не переустановка (время первой установки то же)", first_install() == t_first, "%s → %s" % (t_first, first_install()))
                files = sh("ls /data/data/%s/shared_prefs 2>/dev/null" % PKG)
                rec("L1g", "данные приложения на месте", "sc_" in files or "xml" in files, ", ".join(re.findall(r"sc_\w+", files))[:80])
                stop(); start(); time.sleep(12)
                lab = " ".join(labels(dump()))
                rec("L1h", "повторный запуск: версия %s, обновление не предлагается" % want, version() == want and not re.search(OVERLAY + r"|Доступно обновление", lab), focus()[:70])

        # ───────── L2: отмена в окне Android (старый апдейтер) ─────────
        fresh(PUBLIC, allow_install=True)
        start()
        hit, nodes = wait_ui(r"Доступно обновление", 90)
        if hit:
            tap((find(nodes, r"^Обновить$") or [hit])[0])
            b, nodes = wait_installer(r"^(Cancel|Отмена)$")
            rec("L2a", "старый клиент: установщик Android открыт, есть «Отмена»", bool(b))
            if b:
                tap(b); time.sleep(5)
                nodes = dump()
                hide = find(nodes, r"^(Скрыть|Hide)$")
                if hide:
                    tap(hide[0]); time.sleep(2)
                rec("L2b", "старый клиент после отмены: версия прежняя, приложение открывается", version() == pv and PKG in focus(), "версия %s, %s" % (version(), focus()[:60]))
        else:
            rec("L2a", "старый клиент: диалог обновления не появился", False)

        # ───────── N1: новый механизм — «доступно обновление» ─────────
        out = fresh(OLD, allow_install=True)
        ov = version()
        rec("N1a", "сборка нового механизма с меньшей версией установлена", "Success" in out and ov != want, "версия %s, канал %s" % (ov, want))
        t_first = first_install()
        start()
        hit, nodes = wait_ui(r"Downloading update|Скачиваю обновление", 60)
        shot("n1_gate")
        rec("N1b", "на заставке понятный статус и загрузка обновления", bool(hit), "метки: " + ", ".join(labels(nodes)[:8]))
        rec("N1c", "на заставке есть «Позже» до начала установки", bool(find(nodes, r"^(Later|Позже)$")))
        b, nodes = wait_installer(r"^(Update|Install|Обновить|Установить)$")
        shot("n1_installer")
        rec("N1d", "пакет скачан и проверен, открыт штатный установщик Android", bool(b))
        if b:
            tap(b)
            rec("N1e", "после установки версия = опубликованной", wait_version(want), "версия %s" % version())
            rec("N1f", "обновление поверх (время первой установки то же)", first_install() == t_first)
            files = sh("ls /data/data/%s/shared_prefs 2>/dev/null" % PKG)
            rec("N1g", "данные на месте", "sc_" in files or "xml" in files)

        # ───────── N2: версия актуальна ─────────
        stop(); start(); time.sleep(14)
        lab = " ".join(labels(dump()))
        shot("n2_uptodate")
        rec("N2a", "версия актуальна: заставки и уведомлений нет, приложение открыто", version() == want and not re.search(OVERLAY, lab), focus()[:70])
        fresh(NEW, allow_install=True)
        start(); time.sleep(14)
        lab = " ".join(labels(dump()))
        rec("N2b", "чистая установка опубликованного пакета: заставка обновления не появляется", version() == want and not re.search(OVERLAY, lab), "версия %s" % version())

        # ───────── N3: сервер недоступен ─────────
        fresh(OLD, allow_install=True)
        net(False)
        stop(); start()
        t0 = time.time(); gone = False
        while time.time() - t0 < 20:
            lab = " ".join(labels(dump()))
            if not re.search(OVERLAY, lab):
                gone = True; break
            time.sleep(1)
        shot("n3_offline")
        rec("N3", "сервер недоступен: заставка не зависает, приложение открывается", gone and PKG in focus(), "%.1f с; %s" % (time.time() - t0, focus()[:60]))
        net(True)

        # ───────── N4: «Позже», затем «Подключить» ─────────
        fresh(OLD, allow_install=True)
        start()
        hit, nodes = wait_ui(r"^(Later|Позже)$", 60)
        if hit:
            tap(hit); time.sleep(4)
            lab = " ".join(labels(dump()))
            rec("N4a", "«Позже» закрывает заставку", not re.search(OVERLAY, lab) and PKG in focus(), focus()[:70])
            conn, nodes = wait_ui(r"Подключить|Connect|Подключиться", 40)
            shot("n4_main")
            if conn:
                tap(conn); time.sleep(5)
                ok_btn = find(dump(), r"^(OK|ОК)$")      # системный запрос разрешения VPN
                if ok_btn:
                    tap(ok_btn[0])
                time.sleep(15)
                nodes = dump()
                lab = " ".join(labels(nodes))
                rec("N4b", "после «Позже» «Подключить» не возвращает заставку и не запускает установщик",
                    not re.search(OVERLAY, lab) and not is_installer(nodes) and version() == ov, "версия %s; %s" % (version(), focus()[:60]))
            else:
                rec("N4b", "кнопка «Подключить» не найдена в интерфейсе", False, ", ".join(labels(nodes)[:10]))
            sh("input keyevent KEYCODE_HOME"); time.sleep(2); start(); time.sleep(10)
            lab = " ".join(labels(dump()))
            rec("N4c", "возврат в приложение в том же сеансе: обновление не предлагается снова", not re.search(OVERLAY, lab) and version() == ov)
        else:
            rec("N4a", "кнопка «Позже» не найдена", False, ", ".join(labels(nodes)[:8]))

        # ───────── N5: разрешение на установку (новый механизм) ─────────
        fresh(OLD, allow_install=False)
        start()
        hit, nodes = wait_ui(r"Allow installing from Siberia|Разрешите установку", 240)
        shot("n5_perm")
        rec("N5a", "без разрешения: клиент скачал файл и просит разрешить установку", bool(hit), "метки: " + ", ".join(labels(nodes)[:6]))
        if hit:
            rec("N5b", "открыты настройки; разрешение включено", grant_via_settings())
            b, nodes = wait_installer(r"^(Update|Install|Обновить|Установить)$", 120)
            rec("N5c", "после возврата из настроек установка продолжилась с уже скачанным файлом", bool(b))
            if b:
                tap(b)
                rec("N5d", "версия обновлена", wait_version(want), "версия %s" % version())

        # ───────── N6: отмена установки ─────────
        fresh(OLD, allow_install=True)
        start()
        b, nodes = wait_installer(r"^(Cancel|Отмена)$")
        rec("N6a", "установщик Android открыт, есть «Отмена»", bool(b))
        if b:
            tap(b); time.sleep(6)
            shot("n6_cancelled")
            nodes = dump()
            lab = " ".join(labels(nodes))
            rec("N6b", "после отмены открыт главный экран (не установщик, не заставка)", PKG in focus() and not is_installer(nodes) and not re.search(OVERLAY, lab), focus()[:70])
            time.sleep(20)
            nodes = dump()
            rec("N6c", "установщик повторно не запускается; версия прежняя", not is_installer(nodes) and version() == ov, "версия %s" % version())
    except Exception as e:  # noqa: BLE001
        rec("EXC", "сбой сценария", False, repr(e)[:300])
    finally:
        net(True)
        json.dump(RES, open(os.path.join(OUT, "results.json"), "w"), ensure_ascii=False, indent=1)
        bad = [r for r in RES if not r["ok"]]
        log("ИТОГ: %d проверок, не прошли: %d" % (len(RES), len(bad)))
        sys.exit(1 if bad else 0)


if __name__ == "__main__":
    main()
