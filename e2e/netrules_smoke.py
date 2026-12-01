#!/usr/bin/env python3
"""E2E в Android-эмуляторе для сборки 1.6.0-test1 (netrules_v1): прежняя 1.5.2 → обновление поверх → проверки.
Что доказываем: приложение не падает и не показывает пустой экран (урок 1.5.0), данные при обновлении сохраняются,
новая функция действительно работает (правила с сервера принимаются, замеры и совет отправляются), VPN поднимается и отключается.
Переменные: OLD_APK, NEW_APK, OUT. Логи и дампы перед сохранением очищаются от токенов и ссылок."""
import io, os, re, subprocess, sys, time
import xml.etree.ElementTree as ET

PKG = "com.siberiaconnect.vpn"
ACT = "com.v2ray.ang.ui.sc.ScActivity"
OLD, NEW, OUT = os.environ["OLD_APK"], os.environ["NEW_APK"], os.environ.get("OUT", "e2e_out")
os.makedirs(OUT, exist_ok=True)
RES = []
SCRUB = [(re.compile(r"[A-Za-z0-9_\-]{28,}"), "<token>"), (re.compile(r"(vless|vmess|trojan|ss)://\S+"), "<key>"),
         (re.compile(r"https?://\S*(token|sub|key|auth)\S*", re.I), "<url>")]


def scrub(s):
    for rx, rep in SCRUB:
        s = rx.sub(rep, s)
    return s


def adb(*a, timeout=180):
    p = subprocess.run(["adb"] + list(a), capture_output=True, text=True, timeout=timeout, errors="replace")
    return (p.stdout or "") + (p.stderr or "")


def sh(cmd, timeout=120):
    return adb("shell", cmd, timeout=timeout)


def log(m):
    print(m, flush=True)


def rec(sid, title, ok, detail="", unproven=False):
    """unproven=True — инструмент не смог измерить: это НЕ «пройдено» и не «упало», а «не доказано» (в отчёте отдельной строкой)."""
    st = "UNPROVEN" if unproven else ("OK" if ok else "FAIL")
    if not unproven:
        RES.append((sid, bool(ok)))
    with open(os.path.join(OUT, "results.txt"), "a", encoding="utf-8") as f:
        f.write("%s\t%s\t%s\t%s\n" % (st, sid, title, scrub(detail)[:400].replace("\n", " ")))
    log("[%s] %s — %s %s" % (st, sid, title, ("| " + detail) if detail else ""))


def shot(name):
    p = subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, timeout=60)
    open(os.path.join(OUT, name + ".png"), "wb").write(p.stdout)
    return p.stdout


def screen_alive(png):
    """Экран не пустой: заметное число разных цветов и разброс яркости (пустой тёмный экран — это 1.5.0)."""
    try:
        from PIL import Image
        im = Image.open(io.BytesIO(png)).convert("L")
        cols = im.getcolors(maxcolors=1 << 20) or []
        px = list(im.getdata())
        mean = sum(px) / len(px)
        sd = (sum((p - mean) ** 2 for p in px) / len(px)) ** 0.5
        return len(cols) > 40 and sd > 12, "цветов=%d, разброс=%.1f" % (len(cols), sd)
    except Exception as e:
        return False, "не удалось разобрать снимок: %s" % e


def dump():
    for _ in range(4):
        sh("uiautomator dump /sdcard/u.xml")
        raw = subprocess.run(["adb", "exec-out", "cat", "/sdcard/u.xml"], capture_output=True, timeout=60).stdout
        try:
            root = ET.fromstring(raw)
        except ET.ParseError:
            time.sleep(1.5); continue
        out = []
        for n in root.iter("node"):
            m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds", ""))
            if m:
                out.append({"t": n.get("text", ""), "d": n.get("content-desc", ""), "c": n.get("class", "").split(".")[-1], "b": tuple(map(int, m.groups()))})
        if out:
            return out
        time.sleep(1.5)
    return []


def labels(nodes):
    return sorted({x for n in nodes for x in (n["t"], n["d"]) if x})


def find(nodes, rx):
    return [n for n in nodes if re.search(rx, n["t"] or "") or re.search(rx, n["d"] or "")]


def tap(n):
    l, t, r, b = n["b"]
    sh("input tap %d %d" % ((l + r) // 2, (t + b) // 2))


def net_ok():
    """Сеть эмулятора проверена системой (VALIDATED); ping в эмуляторе GitHub не работает — не используем."""
    return "VALIDATED" in sh("dumpsys connectivity", timeout=60)


RAW = []     # сырые ответы измерений адреса (для разбора; очищаются от лишнего)


def valid_ip(x):
    """Публичный IPv4: не пусто, не локальный/частный."""
    m = re.fullmatch(r"(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})", x or "")
    if not m:
        return False
    a, b = int(m.group(1)), int(m.group(2))
    if any(int(g) > 255 for g in m.groups()) or a in (0, 10, 127) or (a == 169 and b == 254) or (a == 172 and 16 <= b <= 31) or (a == 192 and b == 168):
        return False
    return True


def http_ip(host, path="/", tries=5):
    """Внешний адрес глазами эмулятора. Подключаемся к IPv4-АДРЕСУ (имя резолвится на раннере): в эмуляторе нет IPv6, и попытка идти
    по нему зависала. Ответ принимается только из ТЕЛА ответа 200 и только если это публичный IPv4."""
    import socket
    try:
        ip4 = socket.gethostbyname(host)
    except Exception as e:
        RAW.append("%s: не резолвится на раннере: %s" % (host, e)); return None
    for i in range(tries):
        out = sh("printf 'GET %s HTTP/1.0\\r\\nHost: %s\\r\\nUser-Agent: curl/8\\r\\n\\r\\n' | nc -w 10 %s 80" % (path, host, ip4), timeout=40)
        head, _, body = out.replace("\r", "").partition("\n\n")
        ok200 = head.lstrip().startswith("HTTP/") and " 200" in head.split("\n")[0]
        cand = re.search(r"(\d{1,3}(?:\.\d{1,3}){3})", body or "")
        RAW.append("%s(%s) try%d: head=%r body=%r" % (host, ip4, i + 1, head[:30], (body or "")[:30]))
        if ok200 and cand and valid_ip(cand.group(1)):
            return cand.group(1)
        time.sleep(4)
    return None


# российские сервисы «мой адрес» по обычному HTTP; домены .ru/yandex попадают под правила «напрямую»
RU_SERVICES = [("ifconfig.ru", "/"), ("ipv4-internet.yandex.net", "/api/v0/ip"), ("2ip.ru", "/")]


def ru_service():
    """Первый российский сервис, который отвечает раннеру: (хост, путь, адрес раннера в его глазах)."""
    import urllib.request
    for h, pth in RU_SERVICES:
        try:
            t = urllib.request.urlopen("http://" + h + pth, timeout=15).read(2000).decode("utf-8", "replace")
            m = re.search(r"(\d{1,3}(?:\.\d{1,3}){3})", t)
            if m and valid_ip(m.group(1)):
                return h, pth, m.group(1)
        except Exception as e:
            RAW.append("раннер %s: %s" % (h, type(e).__name__))
    return None, None, None


def runner_ip(url):
    """Адрес самого раннера (эмулятор выходит наружу через него) — независимая от эмулятора точка отсчёта."""
    import urllib.request
    try:
        t = urllib.request.urlopen(url, timeout=15).read().decode().strip().strip('"')
        m = re.search(r"(\d{1,3}(?:\.\d{1,3}){3})", t)
        return m.group(1) if m and valid_ip(m.group(1)) else None
    except Exception:
        return None


def ui_summary(nodes):
    cls = {}
    for n in nodes:
        cls[n.get("c", "?")] = cls.get(n.get("c", "?"), 0) + 1
    return "узлов=%d, с текстом=%d, классы=%s" % (len(nodes), len(labels(nodes)), dict(sorted(cls.items(), key=lambda x: -x[1])[:4]))


def tun_bytes():
    """Сумма принятых и переданных байт по туннельным интерфейсам (/proc/net/dev): растёт, только если трафик реально идёт через туннель."""
    tot = 0
    for l in sh("cat /proc/net/dev").splitlines():
        if ":" not in l:
            continue
        name, rest = l.split(":", 1)
        f = rest.split()
        if name.strip().startswith("tun") and len(f) >= 10:
            tot += int(f[0]) + int(f[8])
    return tot


RU = {"host": None, "path": None}


def traffic_proof(base_ip, base_ru):
    """Доказательство прохождения трафика через туннель. Условия жёсткие: оба адреса получены и валидны (не 127.x, не пусто),
    зарубежный ОТЛИЧАЕТСЯ от адреса раннера (трафик вышел через узел), российский РАВЕН адресу раннера (пошёл напрямую),
    байты туннельного интерфейса выросли."""
    b0 = tun_bytes()
    vpn_ip = http_ip("api.ipify.org")
    ru_ip = http_ip(RU["host"], RU["path"]) if RU["host"] else None
    b1 = tun_bytes()
    return {"vpn_ip": vpn_ip, "ru_ip": ru_ip, "bytes": b1 - b0,
            "ok_foreign": valid_ip(vpn_ip) and valid_ip(base_ip) and vpn_ip != base_ip,
            "ok_ru_direct": valid_ip(ru_ip) and valid_ip(base_ru) and ru_ip == base_ru and ru_ip != vpn_ip,
            "ok_bytes": (b1 - b0) > 500}


def tun_up():
    return bool(re.search(r"\btun\d*\b", sh("ip -o link show")))


def alive():
    return bool(sh("pidof %s" % PKG).strip())


def logcat(tag_filter=None):
    out = adb("logcat", "-d", "-v", "time", timeout=120)
    return out if tag_filter is None else "\n".join(l for l in out.splitlines() if re.search(tag_filter, l))


def crashes(txt):
    return [l for l in txt.splitlines() if ("FATAL EXCEPTION" in l or "ANR in " + PKG in l or "Process: " + PKG in l and "FATAL" in l)]


def prefs_keys(keys):
    txt = sh("cat /data/data/%s/shared_prefs/sc_app.xml 2>/dev/null" % PKG)
    out = {}
    for k in keys:
        m = re.search(r'<(boolean|string|int|long)\s+name="%s"\s+value="([^"]*)"' % re.escape(k), txt)
        m2 = re.search(r'<string\s+name="%s">([^<]*)</string>' % re.escape(k), txt)      # родной формат Android для строк
        if m:
            out[k] = m.group(2)
        elif m2:
            out[k] = m2.group(1)
        elif re.search(r'<set\s+name="%s"' % re.escape(k), txt):
            out[k] = "<set>"
    return out


def mmkv_has(needle):
    data = subprocess.run(["adb", "exec-out", "sh", "-c", "cat /data/data/%s/files/mmkv/* 2>/dev/null" % PKG], capture_output=True, timeout=120).stdout
    return needle.encode() in data


def diag(lc=None):
    """Состояние приложения для разбора: жив ли процесс, какая активность сверху, строки о падениях именно этого пакета."""
    top = re.sub(r"\s+", " ", sh("dumpsys activity activities | grep -E 'topResumedActivity|mResumedActivity' | head -1").strip())[:140]
    txt = lc if lc is not None else logcat()
    bad = [l for l in txt.splitlines() if (PKG in l and ("FATAL" in l or "ANR" in l or "died" in l.lower())) or "FATAL EXCEPTION" in l or "Process " + PKG + " (pid" in l and "has died" in l]
    return "alive=%s, top=%s, падения/смерть процесса: %s" % (alive(), top, "; ".join(bad[:3])[:300] or "нет")


def pkg_info():
    return re.sub(r"\s+", " ", sh("dumpsys package %s | grep -E 'versionName|versionCode' | head -2" % PKG).strip())


def main():
    adb("wait-for-device", timeout=300)
    for _ in range(90):
        if sh("getprop sys.boot_completed").strip() == "1":
            break
        time.sleep(3)
    adb("root"); adb("wait-for-device"); time.sleep(3)
    for s in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"):
        sh("settings put global %s 0" % s)
    sh("svc power stayon true"); sh("input keyevent 82")
    for _ in range(60):
        if net_ok():
            break
        time.sleep(3)
    base_ip = runner_ip("https://api.ipify.org")
    RU["host"], RU["path"], base_ru = ru_service()
    emu_ip = http_ip("api.ipify.org")
    rec("E0", "эмулятор готов, сеть проверена системой (VALIDATED)", net_ok() and valid_ip(base_ip), "android %s, адрес раннера (точка отсчёта): %s, российский сервис видит раннер как: %s" % (sh("getprop ro.build.version.release").strip(), base_ip, base_ru))
    rec("E0b", "метод измерения адреса в эмуляторе без VPN работает (совпадает с раннером)", emu_ip is not None and emu_ip == base_ip, "эмулятор видит %s, раннер %s | %s" % (emu_ip, base_ip, " ; ".join(RAW[-2:])), unproven=(emu_ip is None))   # нет ответа вообще = в стенде прямой HTTP недоступен: «не доказано»; чужой адрес = провал

    # 1. прежняя версия 1.5.2
    rec("E1", "установка 1.5.2", "Success" in adb("install", "-r", OLD, timeout=300), pkg_info())
    sh("appops set %s ACTIVATE_VPN allow" % PKG)
    sh("pm grant %s android.permission.POST_NOTIFICATIONS" % PKG)
    sh("am start -n %s/%s" % (PKG, ACT)); time.sleep(45)
    png = shot("01_old_152"); ok, d = screen_alive(png)
    rec("E2", "1.5.2 запускается и показывает интерфейс (эталон)", alive() and ok, d + " | " + diag())

    # 2. обновление поверх
    sh("am force-stop %s" % PKG); time.sleep(2)
    txt = sh("cat /data/data/%s/shared_prefs/sc_app.xml 2>/dev/null" % PKG)
    if "</map>" in txt:
        sh("sed -i 's#</map>#<string name=\"e2e_marker\">kept</string>\\n</map>#' /data/data/%s/shared_prefs/sc_app.xml" % PKG)
    KEYS = ["defaults_v6", "split_mode", "auto", "rules_kind", "direct_removed", "e2e_marker", "ru_direct"]
    snap_before = prefs_keys(KEYS)
    log("настройки до обновления: %s" % snap_before)
    prefs_before = sh("ls /data/data/%s/shared_prefs 2>/dev/null" % PKG).split()
    out = adb("install", "-r", NEW, timeout=300)
    info = pkg_info()
    rec("E3", "обновление 1.5.2 → 1.6.0-test1 поверх (install -r)", "Success" in out and "1.6.0-test1" in info, info)
    prefs_after = sh("ls /data/data/%s/shared_prefs 2>/dev/null" % PKG).split()
    rec("E4", "после установки поверх файлы данных на месте", set(prefs_before) <= set(prefs_after) and len(prefs_before) > 0, "файлов настроек: %d → %d" % (len(prefs_before), len(prefs_after)))

    # 3. первый запуск новой версии
    adb("logcat", "-c")
    sh("am start -n %s/%s" % (PKG, ACT)); time.sleep(50)
    png = shot("02_new_first_launch"); ok, d = screen_alive(png)
    nodes = dump(); open(os.path.join(OUT, "02_ui.txt"), "w", encoding="utf-8").write(scrub("\n".join(labels(nodes))))
    rec("E5", "новая версия запускается, процесс жив, экран НЕ пустой", alive() and ok, d)
    lc = logcat(); open(os.path.join(OUT, "logcat_launch.txt"), "w", encoding="utf-8").write(scrub(lc))
    rec("E6", "в журнале нет падений и ANR", not crashes(lc), "; ".join(crashes(lc))[:200])
    nr = logcat(r"ScNetRules")
    rec("E7", "правила с сервера получены и приняты (или не изменились)", re.search(r"rules: (accepted|not modified)", nr) is not None, scrub(nr)[-300:].replace("\n", " | "))
    snap_after = prefs_keys(KEYS)
    same = all(snap_after.get(k) == v for k, v in snap_before.items())
    rec("E4b", "настройки пользователя после обновления и первого запуска не изменились", same and snap_after.get("e2e_marker") == "kept", "до=%s после=%s" % (snap_before, snap_after))
    if os.environ.get("EXPECT_TEST_RULES") == "1":
        rec("E7b", "серверное правило «нужен VPN» применено к приложению (список обхода пересчитан)", re.search(r"apps: \d+ moved to VPN by server rules", nr) is not None, "")
        rec("E7c", "серверные домены попали в правила маршрутизации", re.search(r"domains applied to routing: [1-9]", nr) is not None and mmkv_has("domain:e2e-test.example"), "")
    cache = sh("cat /data/data/%s/shared_prefs/sc_netrules.xml 2>/dev/null" % PKG)
    rec("E8", "правила сохранены в кэше приложения", "rules_json" in cache, "размер кэша: %d байт" % len(cache))

    # 4. подключение: тот же путь, что у кнопки «Подключиться» (connectFlow → замер узлов → замеры и совет); запуск — по маркеру в настройках
    log("метки интерфейса: " + ", ".join(labels(nodes)[:25]) + " | " + ui_summary(nodes))
    sh("am force-stop %s" % PKG); time.sleep(2)
    sh("sed -i 's#</map>#<boolean name=\"e2e_autoconnect\" value=\"true\" />\\n</map>#' /data/data/%s/shared_prefs/sc_app.xml" % PKG)
    adb("logcat", "-c")
    sh("am start -n %s/%s" % (PKG, ACT))
    t0 = time.time()
    while time.time() - t0 < 150 and not tun_up():
        time.sleep(3)
        okb = find(dump(), r"^(OK|ОК|Ok)$") if int(time.time() - t0) % 15 < 4 else []
        if okb:
            tap(okb[0])
    elapsed = time.time() - t0
    time.sleep(20)
    shot("03_connected")
    up = tun_up()
    tp = traffic_proof(base_ip, base_ru) if up else {}
    rec("E9", "VPN поднимается через connectFlow, без зависаний (до 150 с)", up, "tun=%s, поднялся за %.0f с" % (up, elapsed))
    rec("E9b", "трафик идёт через туннель: зарубежный адрес сменился, байты туннеля растут", up and tp.get("ok_foreign") and tp.get("ok_bytes"), "без VPN=%s, с VPN=%s, байт через туннель=%s" % (base_ip, tp.get("vpn_ip"), tp.get("bytes")))
    rec("E9c", "умное разделение: российский адрес идёт напрямую (сервис %s)" % RU["host"], bool(up and tp.get("ok_ru_direct")),
        "адрес раннера для этого сервиса=%s, через приложение=%s, внешний через VPN=%s | %s" % (base_ru, tp.get("ru_ip"), tp.get("vpn_ip"), " ; ".join(RAW[-3:])),
        unproven=(base_ru is None or tp.get("ru_ip") is None))
    lc2 = logcat(); open(os.path.join(OUT, "logcat_connect.txt"), "w", encoding="utf-8").write(scrub(lc2))
    nr2 = logcat(r"ScNetRules")
    rec("E10", "замеры узлов отправлены на сервер и принят ответ", re.search(r"probe: sent \d+, accepted -?\d+", nr2) is not None, scrub(nr2)[-300:].replace("\n", " | "))
    rec("E11", "запрос совета выполнен", re.search(r"advice: best=", nr2) is not None, "")
    if os.environ.get("EXPECT_TEST_ADVICE") == "1":
        m = re.search(r"pick: advice best=(\d+) avoid=(\d+) chosenRank=(\d) candidates=(\d+)", nr2)
        rec("E11b", "совет сервера дошёл до клиента и участвовал в выборе узла (есть «советуют» и «не советуют», выбранный узел НЕ из «не советуют»)",
            m is not None and int(m.group(1)) >= 1 and int(m.group(2)) >= 1 and m.group(3) != "2", (m.group(0) if m else "строки pick нет") + " | " + scrub(nr2)[-250:].replace("\n", " | "))
    rec("E12", "после подключения нет падений", alive() and not crashes(lc2))
    sh("am start -n %s/com.v2ray.ang.ui.shortcut.ScStopActivity" % PKG); time.sleep(10)
    rec("E13", "VPN отключается, приложение живо", alive() and not tun_up(), "tun=%s" % tun_up())

    # 4b. сервер netrules недоступен ПОКА VPN подключён: соединение не рвётся (DROP — сервер «молчит», худший случай для зависаний)
    import socket
    try:
        api_ip = socket.gethostbyname("sibirapp.duckdns.org")
    except Exception:
        api_ip = ""
    if api_ip:
        sh("am force-stop %s" % PKG); time.sleep(2)
        sh("sed -i 's#</map>#<boolean name=\"e2e_autoconnect\" value=\"true\" />\\n</map>#' /data/data/%s/shared_prefs/sc_app.xml" % PKG)
        sh("am start -n %s/%s" % (PKG, ACT))
        t1 = time.time()
        while time.time() - t1 < 150 and not tun_up():
            time.sleep(3)
        time.sleep(15)
        up2 = tun_up()
        if up2:
            sh("iptables -I OUTPUT -d %s -j DROP" % api_ip)
            time.sleep(60)
            tp2 = traffic_proof(base_ip, base_ru)
            rec("E20", "сервер netrules «замолчал» при работающем VPN: туннель не рвётся, трафик идёт", tun_up() and alive() and tp2["ok_foreign"] and tp2["ok_bytes"], "tun=%s, адрес=%s, байт=%s" % (tun_up(), tp2["vpn_ip"], tp2["bytes"]))
            sh("iptables -D OUTPUT -d %s -j DROP" % api_ip)
        else:
            rec("E20", "для проверки нужен поднятый VPN", False, "VPN не поднялся")
        sh("am start -n %s/com.v2ray.ang.ui.shortcut.ScStopActivity" % PKG); time.sleep(10)
        # подключение, когда сервер уже недоступен (молчит): VPN должен подняться за то же время плюс небольшой запас
        sh("iptables -I OUTPUT -d %s -j DROP" % api_ip)
        sh("am force-stop %s" % PKG); time.sleep(2)
        sh("sed -i 's#</map>#<boolean name=\"e2e_autoconnect\" value=\"true\" />\\n</map>#' /data/data/%s/shared_prefs/sc_app.xml" % PKG)
        adb("logcat", "-c")
        sh("am start -n %s/%s" % (PKG, ACT))
        t2 = time.time()
        while time.time() - t2 < 180 and not tun_up():
            time.sleep(3)
        el2 = time.time() - t2
        time.sleep(10)
        up3 = tun_up()
        lc5 = logcat()
        tp3 = traffic_proof(base_ip, base_ru) if up3 else {}
        rec("E21", "сервер netrules недоступен при подключении: VPN поднимается на кэше, трафик идёт", up3 and tp3.get("ok_foreign") and tp3.get("ok_bytes") and alive() and not crashes(lc5),
            "поднялся за %.0f с (с работающим сервером: %.0f с), адрес=%s, байт=%s" % (el2, elapsed, tp3.get("vpn_ip"), tp3.get("bytes")))
        rec("E22", "недоступность сервера не удлинила подключение больше чем на 40 с", up3 and (el2 - 25) <= (elapsed - 25) + 40, "%.0f с против %.0f с (в обоих случаях есть 25 с до автозапуска)" % (el2, elapsed))
        sh("am start -n %s/com.v2ray.ang.ui.shortcut.ScStopActivity" % PKG); time.sleep(10)
        sh("iptables -D OUTPUT -d %s -j DROP" % api_ip)

    # 5. повторный холодный запуск
    sh("am force-stop %s" % PKG); time.sleep(2); adb("logcat", "-c")
    sh("am start -n %s/%s" % (PKG, ACT)); time.sleep(30)
    png = shot("04_relaunch"); ok, d = screen_alive(png)
    lc3 = logcat()
    rec("E14", "повторный холодный запуск: жив, экран не пустой, без падений", alive() and ok and not crashes(lc3), d)
    nr3 = logcat(r"ScNetRules")
    rec("E15", "повторный запуск: правила проверены по ETag", re.search(r"rules: (not modified|accepted)", nr3) is not None, "")
    # 6. сервер недоступен: адрес блокируется на уровне эмулятора; кэш правил остаётся, приложение не зависает
    import socket
    try:
        ip = socket.gethostbyname("sibirapp.duckdns.org")
    except Exception:
        ip = ""
    if ip:
        sh("iptables -I OUTPUT -d %s -j REJECT" % ip)
        sh("am force-stop %s" % PKG); time.sleep(2); adb("logcat", "-c")
        sh("am start -n %s/%s" % (PKG, ACT)); time.sleep(45)
        png = shot("05_server_blocked"); ok, d = screen_alive(png)
        lc4 = logcat(); nr4 = logcat(r"ScNetRules")
        rec("E17", "сервер недоступен: приложение живо, без падений и ANR", alive() and not crashes(lc4), "")
        rec("E18", "сервер недоступен: функция сообщает о недоступности и остаётся на кэше/зашитых списках", re.search(r"rules: server unreachable", nr4) is not None
            and "rules_json" in sh("cat /data/data/%s/shared_prefs/sc_netrules.xml 2>/dev/null" % PKG), scrub(nr4)[-200:].replace("\n", " | "))
        rec("E19", "сервер недоступен: число обращений функции ограничено (нет лавины запросов)", len(re.findall(r"ScNetRules", nr4)) <= 12, "строк ScNetRules: %d" % len(re.findall(r"ScNetRules", nr4)))
        sh("iptables -D OUTPUT -d %s -j REJECT" % ip)
    else:
        rec("E17", "сервер недоступен (адрес не определён)", False)
    secret = re.search(r"X-App-Token|auth_token|inst_secret", scrub(logcat(r"ScNetRules")))
    rec("E16", "в сообщениях функции нет секретов", secret is None)
    bad = [s for s, ok in RES if not ok]
    log("ИТОГ: %d проверок, не пройдено: %s" % (len(RES), bad or "нет"))
    open(os.path.join(OUT, "summary.txt"), "w").write("failed: %s\n" % (bad or "none"))
    sys.exit(1 if bad else 0)


def prepare():
    adb("wait-for-device", timeout=300)
    for _ in range(90):
        if sh("getprop sys.boot_completed").strip() == "1":
            break
        time.sleep(3)
    adb("root"); adb("wait-for-device"); time.sleep(3)
    for s_ in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"):
        sh("settings put global %s 0" % s_)
    sh("svc power stayon true"); sh("input keyevent 82")
    for _ in range(60):
        if net_ok():
            break
        time.sleep(3)


def main_flagoff():
    """Сборка с выключенным флагом: поведение 1.5.2 — ни строки в журнале функции, ни кэша, ни применения правил сервера."""
    prepare()
    base_ip = runner_ip("https://api.ipify.org")
    RU["host"], RU["path"], base_ru = ru_service()
    emu_ip = http_ip("api.ipify.org")
    rec("F0", "эмулятор готов, сеть проверена системой (VALIDATED)", net_ok() and valid_ip(base_ip), "адрес раннера (точка отсчёта): %s, российский сервис видит раннер как: %s" % (base_ip, base_ru))
    rec("F0b", "метод измерения адреса в эмуляторе без VPN работает (совпадает с раннером)", emu_ip is not None and emu_ip == base_ip, "эмулятор видит %s, раннер %s | %s" % (emu_ip, base_ip, " ; ".join(RAW[-2:])), unproven=(emu_ip is None))   # нет ответа вообще = в стенде прямой HTTP недоступен: «не доказано»; чужой адрес = провал
    rec("F1", "установка 1.5.2", "Success" in adb("install", "-r", OLD, timeout=300), pkg_info())
    sh("appops set %s ACTIVATE_VPN allow" % PKG); sh("pm grant %s android.permission.POST_NOTIFICATIONS" % PKG)
    sh("am start -n %s/%s" % (PKG, ACT)); time.sleep(45)
    ok, d = screen_alive(shot("01_old_152"))
    rec("F2", "1.5.2 запускается (эталон)", alive() and ok, d + " | " + diag())
    sh("am force-stop %s" % PKG); time.sleep(2)
    txt = sh("cat /data/data/%s/shared_prefs/sc_app.xml 2>/dev/null" % PKG)
    if "</map>" in txt:
        sh("sed -i 's#</map>#<string name=\"e2e_marker\">kept</string>\\n</map>#' /data/data/%s/shared_prefs/sc_app.xml" % PKG)
    KEYS = ["defaults_v6", "split_mode", "auto", "rules_kind", "direct_removed", "e2e_marker", "ru_direct"]
    snap_before = prefs_keys(KEYS)
    out = adb("install", "-r", NEW, timeout=300); info = pkg_info()
    rec("F3", "обновление поверх 1.5.2 сборкой с выключенным флагом", "Success" in out and "1.6.0-test1-off" in info, info)
    adb("logcat", "-c")
    sh("am start -n %s/%s" % (PKG, ACT)); time.sleep(50)
    ok, d = screen_alive(shot("02_flagoff_launch")); nodes = dump()
    lc = logcat()
    rec("F4", "запускается, экран не пустой, без падений и ANR", alive() and ok and not crashes(lc), d + " | " + diag(lc))
    snap_after = prefs_keys(KEYS)
    rec("F5", "настройки пользователя не изменились", all(snap_after.get(k) == v for k, v in snap_before.items()) and snap_after.get("e2e_marker") == "kept", "до=%s после=%s" % (snap_before, snap_after))
    nr = logcat(r"ScNetRules")
    rec("F6", "функция выключена: в журнале нет ни одной строки ScNetRules", nr.strip() == "", scrub(nr)[-200:])
    rec("F7", "функция выключена: кэш правил не создаётся", "rules_json" not in sh("cat /data/data/%s/shared_prefs/sc_netrules.xml 2>/dev/null" % PKG))
    rec("F8", "функция выключена: серверные правила (тестовый домен) НЕ применены к маршрутизации", not mmkv_has("domain:e2e-test.example"))
    # подключение штатным ярлыком приложения (тот же запуск ядра, что и в 1.5.2); сама сборка с выключенной функцией не содержит тестовых хуков
    adb("logcat", "-c")
    sh("am start -n %s/com.v2ray.ang.ui.shortcut.ScStartActivity" % PKG)
    t0 = time.time()
    while time.time() - t0 < 120 and not tun_up():
        time.sleep(3)
        okb = find(dump(), r"^(OK|ОК|Ok)$") if int(time.time() - t0) % 15 < 4 else []
        if okb:
            tap(okb[0])
    time.sleep(15); shot("03_connected")
    up = tun_up(); tp = traffic_proof(base_ip, base_ru) if up else {}
    rec("F9", "VPN поднимается как в 1.5.2, без зависаний", up, "tun=%s, ждали %.0f с" % (up, time.time() - t0))
    rec("F9b", "трафик идёт через туннель: зарубежный адрес сменился, байты туннеля растут", up and tp.get("ok_foreign") and tp.get("ok_bytes"), "без VPN=%s, с VPN=%s, байт через туннель=%s" % (base_ip, tp.get("vpn_ip"), tp.get("bytes")))
    rec("F9c", "умное разделение как в 1.5.2: российский адрес напрямую (сервис %s)" % RU["host"], bool(up and tp.get("ok_ru_direct")),
        "адрес раннера для этого сервиса=%s, через приложение=%s, внешний через VPN=%s | %s" % (base_ru, tp.get("ru_ip"), tp.get("vpn_ip"), " ; ".join(RAW[-3:])),
        unproven=(base_ru is None or tp.get("ru_ip") is None))
    lc2 = logcat()
    rec("F10", "при подключении функция молчит (нет замеров и советов), без падений", logcat(r"ScNetRules").strip() == "" and not crashes(lc2) and alive())
    sh("am start -n %s/com.v2ray.ang.ui.shortcut.ScStopActivity" % PKG); time.sleep(10)
    rec("F11", "VPN отключается", not tun_up() and alive())
    import socket
    try:
        ip = socket.gethostbyname("sibirapp.duckdns.org")
    except Exception:
        ip = ""
    if ip:
        sh("iptables -I OUTPUT -d %s -j REJECT" % ip)
        sh("am force-stop %s" % PKG); time.sleep(2); adb("logcat", "-c")
        sh("am start -n %s/%s" % (PKG, ACT)); time.sleep(40)
        lc4 = logcat()
        rec("F12", "сервер недоступен: приложение живо, без падений", alive() and not crashes(lc4) and logcat(r"ScNetRules").strip() == "")
        sh("iptables -D OUTPUT -d %s -j REJECT" % ip)
    bad = [x for x, ok_ in RES if not ok_]
    log("ИТОГ (flag off): %d проверок, не пройдено: %s" % (len(RES), bad or "нет"))
    sys.exit(1 if bad else 0)


def start_timing(act):
    """am start -W: ждёт, пока запуск завершится, и печатает ThisTime/TotalTime (мс)."""
    out = sh("am start -W -n %s/%s" % (PKG, act), timeout=120)
    m = re.search(r"TotalTime:\s*(\d+)", out)
    st = re.search(r"Status:\s*(\w+)", out)
    return (int(m.group(1)) if m else None), (st.group(1) if st else "?")


def main_coldstart():
    """Холодные запуски без VPN: force-stop → запуск → 25 с → живой процесс, экран не пустой, нет падений/ANR. N на каждую из трёх сборок."""
    prepare()
    N = int(os.environ.get("COLD_N", "10"))
    OFF = os.environ["OFF_APK"]
    rec("C0", "эмулятор готов, сеть проверена системой (VALIDATED)", net_ok())
    variants = [("1.5.2 (эталон)", "old", OLD), ("1.6.0-test1 ON", "on", NEW), ("1.6.0-test1 OFF", "off", OFF)]
    stats = {}
    for label, key, apk in variants:
        out = adb("install", "-r", apk, timeout=300)
        rec("C-%s-install" % key, "установка %s" % label, "Success" in out, pkg_info())
        sh("appops set %s ACTIVATE_VPN allow" % PKG); sh("pm grant %s android.permission.POST_NOTIFICATIONS" % PKG)
        sh("am force-stop %s" % PKG); time.sleep(2)
        t, st = start_timing(ACT); time.sleep(40)          # прогрев (не считается): оптимизация кода после установки, первичная настройка
        log("[прогрев %s] запуск %s мс, статус %s, %s" % (label, t, st, diag()))
        times, good = [], 0
        for i in range(1, N + 1):
            sh("am force-stop %s" % PKG); time.sleep(3)
            adb("logcat", "-c")
            t, st = start_timing(ACT)
            time.sleep(25)
            png = shot("cold_%s_%02d" % (key, i)); ok, d = screen_alive(png)
            lc = logcat(); cr = crashes(lc)
            al = alive()
            passed = al and ok and not cr and st == "ok"
            if passed:
                good += 1
            if t:
                times.append(t)
            rec("C-%s-%02d" % (key, i), "%s: холодный запуск %d из %d" % (label, i, N), passed,
                "запуск=%s мс, статус=%s, %s | %s" % (t, st, d, diag(lc)))
        stats[label] = (good, N, times)
        rec("C-%s-sum" % key, "%s: итог — %d из %d холодных запусков без сбоев" % (label, good, N), good == N,
            "время запуска мс: мин %s / медиана %s / макс %s" % (min(times) if times else None, sorted(times)[len(times) // 2] if times else None, max(times) if times else None))
    bad = [x for x, ok_ in RES if not ok_]
    log("ИТОГ (cold starts): %s | не пройдено: %s" % ({k: "%d/%d" % (v[0], v[1]) for k, v in stats.items()}, bad or "нет"))
    sys.exit(1 if bad else 0)


if __name__ == "__main__":
    try:
        (main_flagoff if os.environ.get("E2E_MODE") == "flagoff" else main_coldstart if os.environ.get("E2E_MODE") == "coldstart" else main)()
    except SystemExit:
        raise
    except Exception as e:      # любое исключение — это тоже результат: фиксируем и выходим с ошибкой
        import traceback
        rec("EXC", "сценарий прерван исключением", False, traceback.format_exc()[-280:])
        sys.exit(1)
