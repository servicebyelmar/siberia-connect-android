#!/usr/bin/env python3
"""E2E в эмуляторе: обновление при запуске (заставка → загрузка → проверка пакета → системный установщик).

Берётся «прежняя» сборка того же кода с меньшей версией (OLD_APK, собрана CI с -PscVersionCode/-PscVersionName, подписана тем же
ключом) и ПУБЛИЧНЫЙ канал обновлений: version.json и APK скачивает само приложение с боевого адреса. Сценарии:
  S1  установка прежней сборки;  S2  при запуске на заставке виден статус и загрузка («Позже» доступно);
  S3  штатный установщик Android → версия стала опубликованной, данные на месте (время первой установки то же, хранилище есть);
  S4  повторный запуск: обновление не предлагается, интерфейс открывается сразу;
  S5  запуск без интернета: приложение открывается за секунды, заставка не зависает;
  S6  «Позже»: интерфейс открывается, в том же сеансе обновление не предлагается снова;
  S7  отмена установки в окне Android: открывается действующая версия, установщик повторно не запускается.
Переменные: OLD_APK, OUT. Версия канала читается из version.json по публичному адресу."""
import json, os, re, subprocess, sys, time, urllib.request
import xml.etree.ElementTree as ET

PKG = "com.siberiaconnect.vpn"
OLD = os.environ["OLD_APK"]
OUT = os.environ.get("OUT", "e2e_out")
CHANNEL = os.environ.get("CHANNEL", "https://sibir-cloud-api.site/dl/version.json")
os.makedirs(OUT, exist_ok=True)
RES = []


def adb(*a, timeout=120):
    p = subprocess.run(["adb"] + list(a), capture_output=True, text=True, timeout=timeout, errors="replace")
    return (p.stdout or "") + (p.stderr or "")


def sh(cmd, timeout=120):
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


def wait_ui(rx, timeout=60, pkg=None):
    t0 = time.time()
    while time.time() - t0 < timeout:
        nodes = dump()
        hit = [n for n in find(nodes, rx) if not pkg or pkg in n["pkg"]]
        if hit:
            return hit[0], nodes
        time.sleep(1.5)
    return None, dump()


def focus():
    return sh("dumpsys window | grep -E 'mCurrentFocus|mFocusedApp' | head -2")


def version():
    out = sh("dumpsys package %s | grep -E 'versionName|versionCode' | head -3" % PKG)
    m = re.search(r"versionName=(\S+)", out)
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
        adb("shell", "settings", "put", "global", "airplane_mode_on", "0")
    else:
        sh("svc wifi disable; svc data disable")
        adb("shell", "settings", "put", "global", "airplane_mode_on", "1")
    time.sleep(3)


def fresh_old():
    """Прежняя сборка с нуля; установка из неизвестных источников разрешена приложению."""
    adb("uninstall", PKG)
    out = adb("install", "-r", OLD, timeout=240)
    sh("appops set %s REQUEST_INSTALL_PACKAGES allow" % PKG)
    sh("cmd appops set %s REQUEST_INSTALL_PACKAGES allow" % PKG)
    return out


def installer_visible(nodes):
    return any("packageinstaller" in n["pkg"] or "permissioncontroller" in n["pkg"] for n in nodes)


def main():
    meta = json.load(urllib.request.urlopen(CHANNEL, timeout=30))
    want = meta["version"]
    log("канал: %s (versionCode %s)" % (want, meta["versionCode"]))
    adb("root")
    time.sleep(2)
    for k in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"):
        sh("settings put global %s 0" % k)
    net(True)

    try:
        # S1–S3: обновление с заставки
        out = fresh_old()
        old_v = version()
        rec("S1", "прежняя сборка установлена", "Success" in out and old_v != "" and old_v != want, "версия %s, канал %s" % (old_v, want))
        t0 = first_install()
        start()
        hit, nodes = wait_ui(r"Downloading update|Скачиваю обновление", 60)
        shot("s2_gate")
        rec("S2", "при запуске на заставке виден статус загрузки обновления", bool(hit), "метки: " + ", ".join(labels(nodes)[:8]))
        later = find(nodes, r"^(Later|Позже)$")
        rec("S2b", "на заставке есть кнопка «Позже»", bool(later))
        t_inst = time.time()
        btn, nodes = None, []
        while time.time() - t_inst < 240:
            nodes = dump()
            if installer_visible(nodes):
                btn = (find(nodes, r"^(Update|Install|Обновить|Установить)$") or [None])[0]
                if btn:
                    break
            time.sleep(2)
        shot("s3_installer")
        rec("S3a", "загрузка завершилась, открылся штатный установщик Android", bool(btn), "метки: " + ", ".join(labels(nodes)[:8]))
        if btn:
            tap(btn)
            ok = False
            for _ in range(60):
                time.sleep(3)
                if version() == want:
                    ok = True
                    break
            rec("S3b", "после установки версия = опубликованной", ok, "версия %s" % version())
            rec("S3c", "это обновление, а не переустановка: время первой установки прежнее", first_install() == t0, "%s → %s" % (t0, first_install()))
            files = sh("ls /data/data/%s/shared_prefs 2>/dev/null; ls /data/data/%s/files 2>/dev/null" % (PKG, PKG))
            rec("S3d", "данные приложения на месте (хранилище создано прежней версией)", "sc_secure" in files or "sc_app" in files, scrub_files(files))

        # S4: повторный запуск новой версии — без предложений
        stop(); start()
        time.sleep(12)
        nodes = dump()
        shot("s4_second_launch")
        lab = " ".join(labels(nodes))
        rec("S4", "повторный запуск: заставка обновления не показывается, версия не предлагается снова",
            not re.search(r"Checking for updates|Downloading update|Проверяю обновления|Скачиваю обновление", lab) and version() == want, "версия %s" % version())

        # S5: без интернета
        net(False)
        stop(); start()
        t0 = time.time()
        gone = False
        while time.time() - t0 < 15:
            lab = " ".join(labels(dump()))
            if not re.search(r"Checking for updates|Проверяю обновления", lab):
                gone = True
                break
            time.sleep(1)
        took = time.time() - t0
        shot("s5_offline")
        alive = PKG in focus()
        rec("S5", "запуск без интернета: заставка не зависает, приложение открыто", gone and alive, "%.1f с, фокус: %s" % (took, focus().strip()[:80]))
        net(True)

        # S6: «Позже»
        fresh_old()
        start()
        hit, nodes = wait_ui(r"^(Later|Позже)$", 60)
        shot("s6_later_btn")
        if hit:
            tap(hit)
            time.sleep(4)
            lab = " ".join(labels(dump()))
            rec("S6a", "«Позже»: заставка закрылась, приложение открыто",
                not re.search(r"Downloading update|Скачиваю обновление", lab) and PKG in focus(), focus().strip()[:80])
            sh("input keyevent KEYCODE_HOME")
            time.sleep(2)
            start()
            time.sleep(12)
            lab = " ".join(labels(dump()))
            rec("S6b", "после «Позже» в том же сеансе обновление не предлагается снова",
                not re.search(r"Downloading update|Скачиваю обновление|Confirm the installation", lab) and version() == old_v, "версия %s" % version())
        else:
            rec("S6a", "«Позже»: кнопка не найдена", False, ", ".join(labels(nodes)[:8]))

        # S7: отмена установки в окне Android
        fresh_old()
        start()
        t_inst = time.time()
        cancel = None
        while time.time() - t_inst < 240:
            nodes = dump()
            if installer_visible(nodes):
                cancel = (find(nodes, r"^(Cancel|Отмена)$") or [None])[0]
                if cancel:
                    break
            time.sleep(2)
        rec("S7a", "установщик Android открыт, есть «Отмена»", bool(cancel))
        if cancel:
            tap(cancel)
            time.sleep(6)
            shot("s7_cancelled")
            nodes = dump()
            rec("S7b", "после отмены открыта действующая версия (установщик закрыт)", PKG in focus() and not installer_visible(nodes), focus().strip()[:80])
            time.sleep(20)
            rec("S7c", "установщик повторно не запускается", not installer_visible(dump()) and version() == old_v, "версия %s" % version())
    except Exception as e:  # noqa: BLE001
        rec("EXC", "сбой сценария", False, repr(e)[:300])
    finally:
        net(True)
        json.dump(RES, open(os.path.join(OUT, "results.json"), "w"), ensure_ascii=False, indent=1)
        bad = [r for r in RES if not r["ok"]]
        log("ИТОГ: %d проверок, не прошли: %d" % (len(RES), len(bad)))
        sys.exit(1 if bad else 0)


def scrub_files(s):
    return ", ".join(sorted(set(re.findall(r"[\w.-]+\.xml|sc_\w+", s)))[:8])


if __name__ == "__main__":
    main()
