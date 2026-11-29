#!/usr/bin/env python3
"""E2E в эмуляторе: обновление Android-клиента по боевому каналу (version.json и APK скачивает само приложение).

Источники версий (все — публичные ссылки раздачи, SHA-256 сверяется с каналом):
  PUB143_APK — официальный 1.4.3, PUB150_APK — официальный 1.5.0 (старые клиенты), NEW_APK — текущий опубликованный (канал);
  OLD_APK    — тот же код, что в релизе, но с меньшей версией (-PscVersionCode): проверка НОВОГО механизма запуска.
Группа M (старые клиенты и ручная установка): клиент ставится, приложение само заводит гостевой аккаунт (вход), подключается («Автовыбор»),
фиксируется, что показал клиент при ответе канала (предложение обновления), затем установка поверх опубликованного пакета (как у пользователя
вручную: данные сохраняются) — вход на месте, повторного предложения нет, через VPN открывается сайт.
Группа N (новый механизм, сборка OLD_APK): N1 «доступно обновление» (заставка, статус, «Позже», установщик Android), N2 «версия актуальна»,
N3 «сервер недоступен», N4 «Позже» и «Подключить», N5 разрешение на установку, N6 отмена установки.
Окно разрешения на уведомления закрывается отдельно и только оно (dismiss); остальные системные окна проходятся как пользователь.
Переменные: PUB143_APK, PUB150_APK, NEW_APK, OLD_APK, OUT, CHANNEL."""
import json, os, re, subprocess, sys, time, urllib.request
import xml.etree.ElementTree as ET

PKG = "com.siberiaconnect.vpn"
PUB143, PUB150, NEW, OLD = (os.environ[k] for k in ("PUB143_APK", "PUB150_APK", "NEW_APK", "OLD_APK"))
OUT = os.environ.get("OUT", "e2e_out")
CHANNEL = os.environ.get("CHANNEL", "https://sibir-cloud-api.site/dl/version.json")
os.makedirs(OUT, exist_ok=True)
RES = []
NOTIF = []   # закрытые запросы разрешения на уведомления
OVERLAY = (r"Checking for updates|Downloading update|Confirm the installation|Allow installing from Siberia|"
           r"Проверяю обновления|Скачиваю обновление|Подтвердите установку|Разрешите установку")
OFFER = OVERLAY + r"|Доступно обновление"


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


def dismiss(nodes):
    """Закрывает ИМЕННО запрос разрешения на уведомления («Allow … to send you notifications?»): он не относится к обновлению.
    Окно распознаётся по тексту вопроса; нажимается «Не разрешать». Остальные окна не трогаем."""
    asks = [n for n in nodes if "permissioncontroller" in n["pkg"]
            and re.search(r"send you notifications|отправлять вам уведомления|отправлять уведомления", n["text"] or "", re.I)]
    if not asks:
        return False
    deny = [n for n in nodes if "permissioncontroller" in n["pkg"] and re.search(r"^(Don.t allow|Не разрешать)$", n["text"] or "", re.I)]
    if not deny:
        return False
    tap(deny[0])
    NOTIF.append(asks[0]["text"][:60])
    time.sleep(1)
    return True


def wait_ui(rx, timeout=60):
    t0 = time.time()
    nodes = []
    while time.time() - t0 < timeout:
        nodes = dump()
        if dismiss(nodes):
            continue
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
    sh("svc wifi enable; svc data enable" if on else "svc wifi disable; svc data disable")
    time.sleep(4)


def fresh(apk, allow_install=True):
    """Чистая установка. -g выдаёт обычные разрешения; «установка из этого источника» — отдельно (allow_install)."""
    adb("uninstall", PKG)
    out = adb("install", "-r", "-g", apk, timeout=300)
    sh("cmd appops set %s REQUEST_INSTALL_PACKAGES %s" % (PKG, "allow" if allow_install else "default"))
    return out


def is_installer(nodes):
    return any("packageinstaller" in n["pkg"] for n in nodes)


def installer_button(nodes, rx):
    return (find(nodes, rx) or [None])[0] if is_installer(nodes) else None


def wait_installer(rx, timeout=240):
    t0 = time.time()
    nodes = []
    while time.time() - t0 < timeout:
        nodes = dump()
        if dismiss(nodes):
            continue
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
    """Экран «Установка неизвестных приложений» (как пользователь): включаем переключатель и возвращаемся назад."""
    t0 = time.time()
    while time.time() - t0 < 90:
        nodes = dump()
        if dismiss(nodes):
            continue
        sw = find(nodes, r"Allow from this source|Разрешить установку|Разрешить из этого")
        if sw and any("settings" in n["pkg"] for n in nodes):
            shot("perm_settings")
            tap(sw[0])
            time.sleep(2)
            sh("input keyevent KEYCODE_BACK")
            return True
        time.sleep(2)
    return False


def apk_cache_stamp():
    """Размер и время изменения скачанного обновления в кеше приложения."""
    return sh("stat -c '%%s %%Y' /data/data/%s/cache/updates/SiberiaConnect.apk 2>/dev/null" % PKG).strip()


def rx_total():
    """Принято байт по всем сетевым интерфейсам эмулятора (кроме lo и tun) — сетевое доказательство «скачивание не начиналось заново»."""
    out = sh("for f in /sys/class/net/*/statistics/rx_bytes; do n=${f%/statistics/rx_bytes}; echo ${n##*/} $(cat $f); done")
    total = 0
    for line in out.splitlines():
        m = re.match(r"(\S+) (\d+)$", line.strip())
        if m and m.group(1) != "lo" and not m.group(1).startswith("tun"):
            total += int(m.group(2))
    return total


NET_NOTE = []


def http_get(host, path):
    """HTTP GET из эмулятора: пробуем несколько утилит (в образе может не быть какой-то из них)."""
    cmds = [
        # stdin держим открытым (sleep): иначе nc завершается раньше, чем придёт ответ
        "(printf 'GET %s HTTP/1.0\\r\\nHost: %s\\r\\nUser-Agent: curl/8\\r\\n\\r\\n'; sleep 6) | toybox nc %s 80" % (path, host, host),
        "(printf 'GET %s HTTP/1.0\\r\\nHost: %s\\r\\nUser-Agent: curl/8\\r\\n\\r\\n'; sleep 6) | nc %s 80" % (path, host, host),
        "toybox wget -q -O - -T 10 http://%s%s" % (host, path),
        "curl -s -m 10 http://%s%s" % (host, path),
    ]
    for c in cmds:
        out = sh(c, timeout=40)
        if re.search(r"HTTP/1\.\d \d{3}|\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}|<html|<!doctype", out, re.I):
            return out
        NET_NOTE.append("%s → %r" % (c.split("|")[-1].strip()[:40], out[:80]))
    return ""


def egress_ip():
    out = http_get("api.ipify.org", "/")
    body = out.split("\r\n\r\n", 1)[-1] if "\r\n\r\n" in out else out
    m = re.search(r"(\d{1,3}(?:\.\d{1,3}){3})", body)
    return m.group(1) if m else None


def site_ok():
    out = http_get("example.com", "/")
    return bool(re.search(r"HTTP/1\.\d 200|<title>Example Domain", out, re.I))


def tun_up():
    return bool(re.search(r"\btun\d*\b", sh("ip -o link show")))


def vpn_connect():
    sh("am start -n %s/com.v2ray.ang.ui.shortcut.ScStartActivity" % PKG)
    t0 = time.time()
    while time.time() - t0 < 70 and not tun_up():
        nodes = dump()
        if dismiss(nodes):
            continue
        ok = find(nodes, r"^(OK|ОК|Ok)$")
        if ok:
            tap(ok[0])          # системный запрос разрешения VPN
        time.sleep(3)
    time.sleep(8)
    return tun_up()


def vpn_stop():
    sh("am start -n %s/com.v2ray.ang.ui.shortcut.ScStopActivity" % PKG)
    time.sleep(8)


def prefs_listing():
    return sh("ls /data/data/%s/shared_prefs /data/data/%s/files 2>/dev/null" % (PKG, PKG))


def diag(tag):
    """Диагностика при сбое: иерархия экрана, снимок и журнал приложения (крэши, ANR, наши теги)."""
    try:
        sh("uiautomator dump /sdcard/u_%s.xml" % tag)
        raw = subprocess.run(["adb", "exec-out", "cat", "/sdcard/u_%s.xml" % tag], capture_output=True, timeout=60).stdout
        open(os.path.join(OUT, "ui_%s.xml" % tag), "wb").write(raw)
        shot("diag_" + tag)
        lg = adb("logcat", "-d", "-t", "800")
        keep = [l for l in lg.splitlines() if re.search(r"FATAL|ANR|ScUpdater|ScActivity|%s" % re.escape(PKG), l)]
        open(os.path.join(OUT, "logcat_%s.txt" % tag), "w", encoding="utf-8").write(chr(10).join(keep[-300:]))
        log("[diag %s] фокус: %s; строк журнала: %d" % (tag, focus()[:80], len(keep)))
    except Exception as e:  # noqa: BLE001
        log("[diag %s] ошибка: %r" % (tag, e))


def group_m(label, apk, base_ip, want):
    """Старый клиент: что видит при ответе канала, вход и подключение, затем установка поверх опубликованного пакета."""
    out = fresh(apk, allow_install=False)
    pv = version()
    rec("M%s-1" % label, "официальный %s установлен из публичной раздачи" % label, "Success" in out and pv != want, "версия %s, канал %s" % (pv, want))
    t_first = first_install()
    start()
    time.sleep(25)                        # первый запуск: приложение само заводит гостевой аккаунт и получает ключ
    nodes = dump(); dismiss(nodes)
    files = prefs_listing()
    rec("M%s-2" % label, "вход выполнен: хранилище ключа создано приложением", "sc_secure" in files, ", ".join(sorted(set(re.findall(r"sc_\w+", files)))))
    up = vpn_connect()
    ip_a = egress_ip() if up else None
    rec("M%s-3" % label, "«Автовыбор»: VPN поднят, трафик идёт через туннель", up and ip_a and ip_a != base_ip, "выходной адрес %s (без VPN %s)" % (ip_a, base_ip))
    rec("M%s-4" % label, "через VPN открывается сайт (example.com)", up and site_ok())
    vpn_stop(); stop()
    # что делает старый клиент при ответе канала: перезапуск и ожидание предложения
    start()
    hit, nodes = wait_ui(r"Доступно обновление|Downloading update", 45)
    shot("m%s_offer" % label)
    rec("M%s-5" % label, "наблюдение: клиент %s при ответе канала %s %s предложения обновления" % (label, want, "показал" if hit else "НЕ показал"),
        True, "метки: " + ", ".join(labels(nodes)[:6]))
    offered = bool(hit)
    # установка поверх опубликованного пакета (вручную, как пользователь): данные сохраняются
    stop()
    out = adb("install", "-r", "-g", NEW, timeout=300)
    rec("M%s-6" % label, "установка поверх опубликованного %s (данные не удаляются)" % want, "Success" in out and version() == want, "версия %s; %s" % (version(), out.strip()[-60:]))
    rec("M%s-7" % label, "это установка поверх: время первой установки прежнее", first_install() == t_first, "%s → %s" % (t_first, first_install()))
    files2 = prefs_listing()
    rec("M%s-8" % label, "данные и вход на месте (хранилище прежнее)", "sc_secure" in files2, ", ".join(sorted(set(re.findall(r"sc_\w+", files2)))))
    start(); time.sleep(20)
    nodes = dump(); dismiss(nodes)
    lab = " ".join(labels(nodes))
    shot("m%s_after" % label)
    rec("M%s-9" % label, "после установки: заставки/предложения нет (установленная версия повторно не предлагается), входа не требуют",
        not re.search(OFFER + r"|Нужен (вход|ключ)|Sign in to Siberia|Войти", lab), "метки: " + ", ".join(labels(nodes)[:6]))
    up = vpn_connect()
    ip_b = egress_ip() if up else None
    rec("M%s-10" % label, "после установки «Автовыбор» подключает, трафик идёт через туннель", up and ip_b and ip_b != base_ip, "выходной адрес %s (до установки %s)" % (ip_b, ip_a))
    rec("M%s-11" % label, "через VPN открывается сайт (example.com)", up and site_ok())
    vpn_stop(); stop()
    return offered


def main():
    meta = json.load(urllib.request.urlopen(CHANNEL, timeout=30))
    want = meta["version"]
    log("ответ канала (его получают клиенты): %s" % json.dumps(meta, ensure_ascii=False)[:400])
    adb("root"); time.sleep(2)
    for k in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"):
        sh("settings put global %s 0" % k)
    net(True)
    base_ip = egress_ip()
    rec("E0", "эмулятор Android API 34: интернет есть, адрес без VPN определён", bool(base_ip), "адрес без VPN: %s; %s" % (base_ip, "; ".join(NET_NOTE[:3])))
    try:
        # ───────── Группа M: старые клиенты ─────────
        o143 = group_m("1.4.3", PUB143, base_ip, want)
        o150 = group_m("1.5.0", PUB150, base_ip, want)
        log("ИТОГ по предложению: 1.4.3 предложил=%s; 1.5.0 предложил=%s" % (o143, o150))

        # ───────── Группа N: новый механизм запуска (сборка кода 790) ─────────
        out = fresh(OLD, allow_install=True)
        ov = version()
        rec("N1a", "сборка нового механизма с меньшей версией установлена", "Success" in out and ov != want, "версия %s, канал %s" % (ov, want))
        t_first = first_install()
        start()
        hit, nodes = wait_ui(r"Downloading update|Скачиваю обновление", 60)
        shot("n1_gate")
        if not hit:
            diag("n1")
        rec("N1b", "«доступно обновление»: на заставке понятный статус и загрузка", bool(hit), "метки: " + ", ".join(labels(nodes)[:8]))
        rec("N1c", "на заставке есть «Позже» до начала установки", bool(find(nodes, r"^(Later|Позже)$")))
        b, nodes = wait_installer(r"^(Update|Install|Обновить|Установить)$")
        shot("n1_installer")
        rec("N1d", "пакет скачан и проверен, открыт штатный установщик Android", bool(b))
        if b:
            tap(b)
            rec("N1e", "после установки версия = опубликованной", wait_version(want), "версия %s" % version())
            rec("N1f", "обновление поверх (время первой установки то же)", first_install() == t_first)
            rec("N1g", "данные на месте", "sc_" in prefs_listing())

        stop(); start(); time.sleep(14)
        nodes = dump(); dismiss(nodes)
        shot("n2_uptodate")
        rec("N2a", "«версия актуальна»: заставки и уведомлений нет, приложение открыто",
            version() == want and not re.search(OVERLAY, " ".join(labels(nodes))), focus()[:70])
        fresh(NEW, allow_install=True)
        start(); time.sleep(14)
        nodes = dump(); dismiss(nodes)
        rec("N2b", "чистая установка опубликованного пакета: заставка обновления не появляется",
            version() == want and not re.search(OVERLAY, " ".join(labels(nodes))), "версия %s" % version())

        fresh(OLD, allow_install=True)
        net(False)
        stop(); start()
        t0 = time.time(); gone = False
        while time.time() - t0 < 20:
            nodes = dump()
            if dismiss(nodes):
                continue
            if not re.search(OVERLAY, " ".join(labels(nodes))):
                gone = True
                break
            time.sleep(1)
        shot("n3_offline")
        rec("N3", "«сервер недоступен»: заставка не зависает, приложение открывается", gone and PKG in focus(), "%.1f с; %s" % (time.time() - t0, focus()[:60]))
        net(True)

        fresh(OLD, allow_install=True)
        start()
        hit, nodes = wait_ui(r"^(Later|Позже)$", 60)
        if hit:
            tap(hit); time.sleep(4)
            nodes = dump(); dismiss(nodes)
            time.sleep(25)      # первый запуск: приложение заводит гостевой аккаунт и получает ключ
            rec("N4a", "«Позже» закрывает заставку", not re.search(OVERLAY, " ".join(labels(nodes))) and PKG in focus(), focus()[:70])
            up = vpn_connect()        # то же действие, что кнопка «Подключить»
            time.sleep(10)
            nodes = dump(); dismiss(nodes)
            rec("N4b", "после «Позже» «Подключить» не возвращает заставку и не запускает установщик; VPN поднимается",
                up and not re.search(OVERLAY, " ".join(labels(nodes))) and not is_installer(nodes) and version() == ov, "tun=%s версия %s" % (up, version()))
            vpn_stop()
            sh("input keyevent KEYCODE_HOME"); time.sleep(2); start(); time.sleep(10)
            nodes = dump(); dismiss(nodes)
            rec("N4c", "возврат в приложение в том же сеансе: обновление не предлагается снова", not re.search(OVERLAY, " ".join(labels(nodes))) and version() == ov)
        else:
            rec("N4a", "кнопка «Позже» не найдена", False, ", ".join(labels(nodes)[:8]))

        fresh(OLD, allow_install=False)
        start()
        # клиент скачал файл, показал подсказку и сразу открыл настройки «установка из этого источника» — ждём любое из двух
        hit, nodes = wait_ui(r"Allow installing from Siberia|Разрешите установку|Allow from this source", 240)
        shot("n5_perm")
        rec("N5a", "без разрешения: клиент скачал файл и просит разрешить установку", bool(hit), "метки: " + ", ".join(labels(nodes)[:6]))
        if hit:
            rec("N5b", "открыты настройки; разрешение включено как пользователь", grant_via_settings())
            s1 = apk_cache_stamp()
            rx1, ts1 = rx_total(), int(time.time())
            b, nodes = wait_installer(r"^(Update|Install|Обновить|Установить)$", 120)
            s2 = apk_cache_stamp()
            rx2, ts2 = rx_total(), int(time.time())
            log("TS n5 permission_returned=%d installer_opened=%d" % (ts1, ts2))
            rec("N5c", "после возврата из настроек установка продолжилась с уже скачанным файлом: сеть почти не использовалась (%.2f МБ)" % ((rx2 - rx1) / 1048576.0),
                bool(b) and (rx2 - rx1) < 8 * 1048576 and s1 == s2, "rx %d → %d; кеш %s → %s; окно %d–%d" % (rx1, rx2, s1, s2, ts1, ts2))
            if b:
                tap(b)
                rec("N5d", "версия обновлена", wait_version(want), "версия %s" % version())

        fresh(OLD, allow_install=True)
        start()
        b, nodes = wait_installer(r"^(Cancel|Отмена)$")
        rec("N6a", "установщик Android открыт, есть «Отмена»", bool(b))
        if b:
            tap(b); time.sleep(6)
            shot("n6_cancelled")
            nodes = dump(); dismiss(nodes)
            rec("N6b", "после отмены открыт главный экран (не установщик, не заставка)",
                PKG in focus() and not is_installer(nodes) and not re.search(OVERLAY, " ".join(labels(nodes))), focus()[:70])
            time.sleep(20)
            rec("N6c", "установщик повторно не запускается; версия прежняя", not is_installer(dump()) and version() == ov, "версия %s" % version())
    except Exception as e:  # noqa: BLE001
        rec("EXC", "сбой сценария", False, repr(e)[:300])
    finally:
        net(True)
        lg = adb("logcat", "-d", "-s", "ScUpdater:I")
        open(os.path.join(OUT, "logcat_updater.txt"), "w", encoding="utf-8").write(lg)
        log("── журнал загрузчика (logcat, тег ScUpdater) ──")
        for line in lg.splitlines()[-60:]:
            log(line)
        rec("Z", "системное окно, которое закрывал сценарий, — только запрос разрешения на уведомления (раз: %d)" % len(NOTIF), True, "; ".join(sorted(set(NOTIF))))
        json.dump(RES, open(os.path.join(OUT, "results.json"), "w"), ensure_ascii=False, indent=1)
        bad = [r for r in RES if not r["ok"]]
        log("ИТОГ: %d проверок, не прошли: %d" % (len(RES), len(bad)))
        sys.exit(1 if bad else 0)


if __name__ == "__main__":
    main()
