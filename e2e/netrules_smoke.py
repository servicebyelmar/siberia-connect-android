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


def rec(sid, title, ok, detail=""):
    RES.append((sid, bool(ok)))
    with open(os.path.join(OUT, "results.txt"), "a", encoding="utf-8") as f:
        f.write("%s\t%s\t%s\t%s\n" % ("OK" if ok else "FAIL", sid, title, scrub(detail)[:300].replace("\n", " ")))
    log("[%s] %s — %s %s" % ("OK" if ok else "FAIL", sid, title, ("| " + detail) if detail else ""))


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
                out.append({"t": n.get("text", ""), "d": n.get("content-desc", ""), "b": tuple(map(int, m.groups()))})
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
        if m:
            out[k] = m.group(2)
        elif re.search(r'<set\s+name="%s"' % re.escape(k), txt):
            out[k] = "<set>"
    return out


def mmkv_has(needle):
    data = subprocess.run(["adb", "exec-out", "sh", "-c", "cat /data/data/%s/files/mmkv/* 2>/dev/null" % PKG], capture_output=True, timeout=120).stdout
    return needle.encode() in data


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
    for _ in range(40):
        if "1 received" in sh("ping -c1 -W3 8.8.8.8"):
            break
        time.sleep(3)
    rec("E0", "эмулятор готов, сеть есть", "1 received" in sh("ping -c1 -W3 8.8.8.8"), "android %s" % sh("getprop ro.build.version.release").strip())

    # 1. прежняя версия 1.5.2
    rec("E1", "установка 1.5.2", "Success" in adb("install", "-r", OLD, timeout=300), pkg_info())
    sh("appops set %s ACTIVATE_VPN allow" % PKG)
    sh("pm grant %s android.permission.POST_NOTIFICATIONS" % PKG)
    sh("am start -n %s/%s" % (PKG, ACT)); time.sleep(45)
    png = shot("01_old_152"); ok, d = screen_alive(png)
    rec("E2", "1.5.2 запускается и показывает интерфейс (эталон)", alive() and ok, d)

    # 2. обновление поверх
    sh("am force-stop %s" % PKG); time.sleep(2)
    txt = sh("cat /data/data/%s/shared_prefs/sc_app.xml 2>/dev/null" % PKG)
    if "</map>" in txt:
        sh("sed -i 's#</map>#<string name=\"e2e_marker\" value=\"kept\" />\\n</map>#' /data/data/%s/shared_prefs/sc_app.xml" % PKG)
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

    # 4. подключение через интерфейс (запускает connectFlow → замер узлов → замеры и совет)
    L = labels(nodes)
    log("метки интерфейса: " + ", ".join(L[:25]))
    btn = find(nodes, r"^(Подключиться|Подключить VPN|Подключить)$")
    if not btn:
        rec("E9", "кнопка подключения найдена в интерфейсе", False, "метки: " + ", ".join(L[:25]))
    else:
        adb("logcat", "-c")
        tap(btn[0]); time.sleep(8)
        n2 = dump(); okb = [n for n in find(n2, r"^(OK|ОК|Ok)$")]
        if okb:
            tap(okb[0])
        t0 = time.time() - 8
        while time.time() - t0 < 100 and not tun_up():
            time.sleep(3)
        time.sleep(15)
        shot("03_connected")
        up = tun_up()
        rec("E9", "VPN поднимается после нажатия «Подключиться», без зависаний (до 100 с)", up, "tun=%s, ждали %.0f с (с учётом 15 с паузы)" % (up, time.time() - t0))
        lc2 = logcat(); open(os.path.join(OUT, "logcat_connect.txt"), "w", encoding="utf-8").write(scrub(lc2))
        nr2 = logcat(r"ScNetRules")
        rec("E10", "замеры узлов отправлены на сервер и принят ответ", re.search(r"probe: sent \d+, accepted -?\d+", nr2) is not None, scrub(nr2)[-300:].replace("\n", " | "))
        rec("E11", "запрос совета выполнен", re.search(r"advice: best=", nr2) is not None, "")
        rec("E12", "после подключения нет падений", alive() and not crashes(lc2))
        # отключение
        sh("am start -n %s/com.v2ray.ang.ui.shortcut.ScStopActivity" % PKG); time.sleep(10)
        rec("E13", "VPN отключается, приложение живо", alive() and not tun_up(), "tun=%s" % tun_up())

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
    for _ in range(40):
        if "1 received" in sh("ping -c1 -W3 8.8.8.8"):
            break
        time.sleep(3)


def main_flagoff():
    """Сборка с выключенным флагом: поведение 1.5.2 — ни строки в журнале функции, ни кэша, ни применения правил сервера."""
    prepare()
    rec("F0", "эмулятор готов, сеть есть", "1 received" in sh("ping -c1 -W3 8.8.8.8"))
    rec("F1", "установка 1.5.2", "Success" in adb("install", "-r", OLD, timeout=300), pkg_info())
    sh("appops set %s ACTIVATE_VPN allow" % PKG); sh("pm grant %s android.permission.POST_NOTIFICATIONS" % PKG)
    sh("am start -n %s/%s" % (PKG, ACT)); time.sleep(45)
    ok, d = screen_alive(shot("01_old_152"))
    rec("F2", "1.5.2 запускается (эталон)", alive() and ok, d)
    sh("am force-stop %s" % PKG); time.sleep(2)
    txt = sh("cat /data/data/%s/shared_prefs/sc_app.xml 2>/dev/null" % PKG)
    if "</map>" in txt:
        sh("sed -i 's#</map>#<string name=\"e2e_marker\" value=\"kept\" />\\n</map>#' /data/data/%s/shared_prefs/sc_app.xml" % PKG)
    KEYS = ["defaults_v6", "split_mode", "auto", "rules_kind", "direct_removed", "e2e_marker", "ru_direct"]
    snap_before = prefs_keys(KEYS)
    out = adb("install", "-r", NEW, timeout=300); info = pkg_info()
    rec("F3", "обновление поверх 1.5.2 сборкой с выключенным флагом", "Success" in out and "1.6.0-test1-off" in info, info)
    adb("logcat", "-c")
    sh("am start -n %s/%s" % (PKG, ACT)); time.sleep(50)
    ok, d = screen_alive(shot("02_flagoff_launch")); nodes = dump()
    lc = logcat()
    rec("F4", "запускается, экран не пустой, без падений и ANR", alive() and ok and not crashes(lc), d)
    snap_after = prefs_keys(KEYS)
    rec("F5", "настройки пользователя не изменились", all(snap_after.get(k) == v for k, v in snap_before.items()) and snap_after.get("e2e_marker") == "kept", "до=%s после=%s" % (snap_before, snap_after))
    nr = logcat(r"ScNetRules")
    rec("F6", "функция выключена: в журнале нет ни одной строки ScNetRules", nr.strip() == "", scrub(nr)[-200:])
    rec("F7", "функция выключена: кэш правил не создаётся", "rules_json" not in sh("cat /data/data/%s/shared_prefs/sc_netrules.xml 2>/dev/null" % PKG))
    rec("F8", "функция выключена: серверные правила (тестовый домен) НЕ применены к маршрутизации", not mmkv_has("domain:e2e-test.example"))
    L = labels(nodes); btn = find(nodes, r"^(Подключиться|Подключить VPN|Подключить)$")
    if not btn:
        rec("F9", "кнопка подключения найдена", False, "метки: " + ", ".join(L[:25]))
    else:
        adb("logcat", "-c"); tap(btn[0]); time.sleep(8)
        okb = find(dump(), r"^(OK|ОК|Ok)$")
        if okb:
            tap(okb[0])
        t0 = time.time() - 8
        while time.time() - t0 < 100 and not tun_up():
            time.sleep(3)
        time.sleep(15); shot("03_connected")
        rec("F9", "VPN поднимается как в 1.5.2, без зависаний", tun_up(), "ждали %.0f с" % (time.time() - t0))
        lc2 = logcat()
        rec("F10", "при подключении функция молчит (нет замеров и советов)", logcat(r"ScNetRules").strip() == "" and not crashes(lc2) and alive())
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


if __name__ == "__main__":
    try:
        main_flagoff() if os.environ.get("E2E_MODE") == "flagoff" else main()
    except SystemExit:
        raise
    except Exception as e:      # любое исключение — это тоже результат: фиксируем и выходим с ошибкой
        import traceback
        rec("EXC", "сценарий прерван исключением", False, traceback.format_exc()[-280:])
        sys.exit(1)
