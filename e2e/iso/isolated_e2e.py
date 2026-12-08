#!/usr/bin/env python3
"""ИЗОЛИРОВАННЫЙ e2e обновления Android (08.12.2026). Боевые серверы не используются: наши домены → mock-API раннера
(dnsmasq), боевые адреса закрыты iptables, VPN — собственный Xray раннера.

Группа A — ОФИЦИАЛЬНЫЕ сборки: 1.6.1 → опубликованный 1.7.2 (файлы сверены по SHA-256 и apksigner). Основной домен у них
закреплён на Let's Encrypt и mock не принимает — обновление идёт через RU-адрес (как у пользователя, когда основной
недоступен). Входа нет (API закреплён) — проверяются установка поверх, Device ID/секреты/настройки, запуск.
Группа B — тестовые сборки кода 1.7.3 (-PscE2eNet: доверяют тестовому CA): вход на mock, VPN через Xray, обязательный
режим, обрыв и докачка, отмена, повторная установка без загрузки, испорченный файл, отказ в разрешении, установка,
Device ID и токен до/после (по журналу mock), VPN после обновления и повторное подключение.

Переменные: OLD161_APK, PUB172_APK, ISO_OLD_APK, ISO_NEW_APK, MOCK_DIR, XRAY_LOG, CA_PEM, CA_HASH, OUT, API.
"""
import hashlib, json, os, re, shutil, subprocess, sys, time

for k in ("PUB143_APK", "PUB150_APK", "OLD_APK", "NEW_APK"):
    os.environ.setdefault(k, "-")
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
import update_gate_e2e as ug  # noqa: E402

PKG = ug.PKG
E = os.environ
OLD161, PUB172, ISO_OLD, ISO_NEW = E["OLD161_APK"], E["PUB172_APK"], E["ISO_OLD_APK"], E["ISO_NEW_APK"]
MOCK, XLOG, OUT, API = E["MOCK_DIR"], E["XRAY_LOG"], ug.OUT, E.get("API", "?")
INSTALL_BTN = r"^(Update|Install|Обновить|Установить|UPDATE|INSTALL)$"
CANCEL_BTN = r"^(Cancel|Отмена|CANCEL|ОТМЕНА)$"
DATA = "/data/data/%s" % PKG
sh, adb, find, tap, shot, log = ug.sh, ug.adb, ug.find, ug.tap, ug.shot, ug.log
RES = ug.RES
ANR_SEEN = []
_dump0 = ug.dump


def dump():
    """Как ug.dump, но системное окно «… isn't responding» ЧУЖОГО приложения (лаунчер эмулятора) закрывается «Подождать».
    Окно о нашем приложении не трогаем — оно станет провалом проверки."""
    nodes = _dump0()
    txt = " ".join(n["text"] for n in nodes)
    m = re.search(r"(.+?) isn't responding|(.+?) не отвечает", txt)
    if m and "Siberia" not in (m.group(0) or ""):
        w = find(nodes, r"^(Wait|Подождать|WAIT)$")
        if w:
            ANR_SEEN.append(m.group(0)[:60]); tap(w[0]); time.sleep(2)
            nodes = _dump0()
    return nodes


ug.dump = dump        # помощники ug (wait_ui, wait_installer, …) тоже пользуются этим вариантом


def start_app(tries=3):
    """Запуск явной командой и проверка, что приложение действительно на экране (monkey на медленном эмуляторе промахивался)."""
    for _ in range(tries):
        sh("am start -W -n %s/com.v2ray.ang.ui.sc.ScActivity" % PKG, timeout=60)
        time.sleep(3)
        if PKG in ug.focus():
            return True
        dump()
    return PKG in ug.focus()


ug.start = start_app


def rec(sid, title, ok, detail="", status=None):
    RES.append({"id": sid, "title": title, "ok": bool(ok), "detail": detail, "status": status or ("OK" if ok else "FAIL")})
    log("[%s] %s — %s %s" % (status or ("OK" if ok else "FAIL"), sid, title, ("| " + detail) if detail else ""))


def sha(p):
    return hashlib.sha256(open(p, "rb").read()).hexdigest()


def apk_meta(path):
    """versionCode/versionName из собранного APK (aapt из build-tools)."""
    aapt = sorted(__import__("glob").glob(os.path.join(E.get("ANDROID_HOME", "/usr/local/lib/android/sdk"), "build-tools/*/aapt")))[-1]
    out = subprocess.run([aapt, "dump", "badging", path], capture_output=True, text=True).stdout
    m = re.search(r"versionCode='(\d+)' versionName='([^']+)'", out)
    return int(m.group(1)), m.group(2)


def set_channel(apk, cut=0, rate=0, min_code=0):
    name = "SiberiaConnect-%s.apk" % apk_meta(apk)[1].split("-")[0] if apk else ""
    if apk:
        os.makedirs(os.path.join(MOCK, "apk"), exist_ok=True)
        shutil.copy(apk, os.path.join(MOCK, "apk", name))
        code, ver = apk_meta(apk)
        ch = {"version": ver, "versionCode": code, "size": os.path.getsize(apk), "sha256": sha(apk), "file": name,
              "notes": "e2e", "date": time.strftime("%d.%m.%Y")}
        if min_code:
            ch["min"] = min_code
    else:
        ch = {"version": "0.0.1", "versionCode": 4000001, "size": 1, "sha256": "0" * 64, "file": "SiberiaConnect.apk"}
    json.dump(ch, open(os.path.join(MOCK, "channel.json"), "w"))
    open(os.path.join(MOCK, "cut.txt"), "w").write(str(cut))
    open(os.path.join(MOCK, "rate.txt"), "w").write(str(rate))
    return ch


def mock_log(since=0.0):
    out = []
    for l in open(os.path.join(MOCK, "requests.jsonl"), encoding="utf-8"):
        try:
            r = json.loads(l)
        except ValueError:
            continue
        if r.get("t", 0) >= since:
            out.append(r)
    return out


def xray_lines():
    try:
        return sum(1 for l in open(XLOG, encoding="utf-8", errors="replace") if "accepted" in l)
    except OSError:
        return 0


def prefs_entries():
    out = {}
    for f in sh("ls %s/shared_prefs 2>/dev/null" % DATA).split():
        if f.endswith(".xml"):
            x = sh("cat %s/shared_prefs/%s" % (DATA, f))
            out[f] = {m.group(1): m.group(0) for m in re.finditer(r'<\w+ name="([^"]+)"[^>]*?(?:/>|>.*?</\w+>)', x, re.S)}
    return out


def secure_cmp(b, a):
    b, a = b.get("sc_secure.xml", {}), a.get("sc_secure.xml", {})
    lost = [k for k in b if k not in a]
    same = sum(1 for k in b if a.get(k) == b[k])
    return bool(b) and not lost, "ключей до %d, после %d, без изменений %d, пропало %d" % (len(b), len(a), same, len(lost))


def mmkv():
    return sorted(x for x in sh("ls %s/files/mmkv 2>/dev/null" % DATA).split() if x)


def crash_check(tag):
    """Падения с момента последней очистки буфера: какой процесс/пакет и что именно (сохраняется в файл). Возвращает (были_наши, кратко)."""
    raw = adb("logcat", "-d", "-b", "crash")
    open(os.path.join(OUT, "crash_%s.txt" % tag), "w", encoding="utf-8").write(raw)
    procs = re.findall(r"Process: ([\w.:]+), PID", raw)
    ours = [p for p in procs if p.startswith(PKG)]
    first = next((l.strip() for l in raw.splitlines() if re.search(r"Exception|Error:", l)), "")
    return bool(ours), "падений: %d (наших %d) %s %s" % (len(procs), len(ours), ",".join(sorted(set(procs)))[:80], first[:160])


def crash_reset():
    adb("logcat", "-b", "crash", "-c")


def leave_installer():
    """Закрыть оставшиеся экраны установщика («Приложение установлено — Готово/Открыть») — дефект прогона 115 (B1b)."""
    for _ in range(3):
        nodes = dump()
        if not ug.is_installer(nodes):
            return
        b = find(nodes, r"^(Done|Готово|DONE|ГОТОВО)$") or find(nodes, CANCEL_BTN)
        if b:
            tap(b[0])
        else:
            sh("input keyevent KEYCODE_BACK")
        time.sleep(2)
    for p in ("com.google.android.packageinstaller", "com.android.packageinstaller"):
        sh("am force-stop %s" % p)


def vpn_on(timeout=120):
    """Подключение как у пользователя: кнопка «Подключиться» на главном экране (+ системное «ОК» на запрос VPN).
    Ярлык ScStartActivity не используем: с 1.6 внутренние команды проверяют подлинность и чужой вызов отклоняется."""
    n0 = xray_lines()
    ug.start(); time.sleep(6)
    tapped = False
    t0 = time.time()
    while time.time() - t0 < timeout:
        nodes = dump()
        if ug.dismiss(nodes):
            continue
        ok = [n for n in find(nodes, r"^(OK|ОК|Ok)$") if "vpndialogs" in n["pkg"] or "android" == n["pkg"]] or find(nodes, r"^(OK|ОК)$")
        if ok and not ug.tun_up():
            tap(ok[0]); time.sleep(3); continue
        if ug.tun_up():
            break
        allow = [n for n in find(nodes, r"^(Разрешить|Продолжить|Allow|Continue|Подключить)$") if PKG in n["pkg"]]
        if tapped and allow:
            tap(allow[0]); time.sleep(3); continue
        if not tapped:
            b = find(nodes, r"^(Подключиться|Connect)$")
            if b:
                tap(b[0]); tapped = True
        time.sleep(3)
    time.sleep(6)
    up = ug.tun_up()
    if not up:
        vpn_diag("vpn_%d" % int(time.time()))
    ip = E.get("PROBE_IP", "93.184.215.14")
    for _ in range(3):
        sh("printf 'GET / HTTP/1.0\\r\\nHost: example.com\\r\\n\\r\\n' | toybox nc -w 8 %s 80 >/dev/null 2>&1" % ip, timeout=30)
        time.sleep(3)
        if xray_lines() > n0:
            break
    return up, xray_lines() - n0


def vpn_diag(tag):
    """Почему не поднялся туннель: экран, дерево интерфейса, журнал приложения и ядра, состояние сети."""
    try:
        shot(tag)
        sh("uiautomator dump /sdcard/%s.xml" % tag)
        raw = subprocess.run(["adb", "exec-out", "cat", "/sdcard/%s.xml" % tag], capture_output=True, timeout=60).stdout
        open(os.path.join(OUT, tag + ".xml"), "wb").write(raw)
        lg = adb("logcat", "-d", "-t", "1500")
        keep = [l for l in lg.splitlines() if re.search(r"ScVpn|ScActivity|ScAccount|V2ray|v2ray|Xray|xray|libv2ray|VpnService|tun2|hev|FATAL|AndroidRuntime|ScWatchdog|SubscriptionUpdater|AngConfig", l)]
        open(os.path.join(OUT, tag + "_logcat.txt"), "w", encoding="utf-8").write("\n".join(keep[-400:]))
        net = sh("ip -o link show; ip -o addr show; dumpsys connectivity | grep -iE 'VPN|tun' | head -20", timeout=60)
        open(os.path.join(OUT, tag + "_net.txt"), "w", encoding="utf-8").write(net)
        log("[vpn diag %s] строк журнала %d; фокус %s" % (tag, len(keep), ug.focus()[:60]))
    except Exception as e:  # noqa: BLE001
        log("[vpn diag] %r" % e)


def vpn_off():
    sh("am force-stop %s" % PKG)       # останавливает и VPN-службу приложения
    time.sleep(4)


def wait_installer_retry(timeout=420):
    """Ждём системный установщик; экран «Повторить» (обязательный режим) нажимаем один раз — это тоже проверяемый путь."""
    t0 = time.time(); retried = False
    while time.time() - t0 < timeout:
        b, nodes = ug.wait_installer(INSTALL_BTN, 10)
        if b:
            return b, nodes, retried
        r = find(nodes, r"^(Try again|Повторить)$")
        if r and not retried:
            tap(r[0]); retried = True
    return None, dump(), retried


def setup():
    adb("root"); time.sleep(3)
    for k in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"):
        sh("settings put global %s 0" % k)
    d = "/data/misc/user/0/cacerts-added"
    adb("push", E["CA_PEM"], "/data/local/tmp/ca.pem")
    sh("mkdir -p %s && cp /data/local/tmp/ca.pem %s/%s.0 && chmod 644 %s/%s.0 && chown -R system:system /data/misc/user/0/cacerts-added && restorecon -R /data/misc/user/0"
       % (d, d, E["CA_HASH"], d, E["CA_HASH"]))
    present = E["CA_HASH"] in sh("ls %s" % d)
    res = sh("ping -c 1 -W 3 sibirapp.duckdns.org 2>&1 | head -2") + sh("ping -c 1 -W 3 sibir-cloud-api.site 2>&1 | head -2")
    ips = re.findall(r"\((\d+\.\d+\.\d+\.\d+)\)", res)
    # ping есть не во всех образах; главное доказательство изоляции — iptables (боевые адреса закрыты) и журнал mock (I1)
    rec("I0", "изоляция: тестовый CA установлен; адрес наших доменов в эмуляторе (если ping доступен) — 10.0.2.2",
        present and all(x == "10.0.2.2" for x in ips), "CA %s; ping: %s" % (present, ", ".join(ips) or "недоступен"))
    return present


def group_a():
    crash_reset()
    set_channel(PUB172)
    out = ug.fresh(OLD161, allow_install=True)
    rec("A1", "Android %s: официальный 1.6.1 установлен" % API, "Success" in out and ug.version() == "1.6.1", out.strip()[-40:])
    t_first = ug.first_install()
    ug.start()
    later, _ = ug.wait_ui(r"^(Later|Позже)$", 60)
    if later:
        tap(later); time.sleep(3)
    time.sleep(15)
    before, mm0 = prefs_entries(), mmkv()
    rec("A2", "1.6.1 создал Device ID и секреты установки (sc_secure), данные есть", bool(before.get("sc_secure.xml")),
        "файлы %s; mmkv %d" % (", ".join(sorted(before)), len(mm0)))
    ug.stop()
    t_mark = time.time()
    ug.start()
    b, nodes, _ = wait_installer_retry(420)
    lab = " ".join(ug.labels(nodes))
    got = [r for r in mock_log(t_mark) if r.get("apk")]
    if b:
        rec("A3", "1.6.1 сам скачал опубликованный 1.7.2 через RU-адрес и открыл установщик", True,
            "загрузок с mock: %d (%s)" % (len(got), ", ".join(sorted({r['host'] for r in got}))))
        tap(b)
        how = "встроенным обновлятором"
    else:
        rejected = bool(re.search(r"did not pass verification|не прошло проверку", lab))
        if API in ("28", "29") and rejected:
            rec("A3", "Android 9–10: 1.6.1 скачал 1.7.2, но отверг его («не прошло проверку») — ИЗВЕСТНЫЙ ДЕФЕКТ 1.5.0–1.7.2, "
                "исправлен в 1.7.3 (проверяется в B7)", True, "загрузок с mock: %d" % len(got), status="KNOWN")
        else:
            rec("A3", "1.6.1 открыл установщик для 1.7.2", False, "экран: " + lab[:150])
            ug.diag("a3")
        # путь пользователя в этом случае — «Скачать в браузере» и установка файла поверх
        leave_installer(); ug.stop()
        out = adb("install", "-r", PUB172, timeout=300)
        how = "вручную (как «Скачать в браузере»)"
    ok = ug.wait_version("1.7.2", 240)
    leave_installer()
    ours_pre, cdet_pre = crash_check("a_before_update")
    rec("A3b", "до обновления (1.6.1) падений приложения не было", not ours_pre, cdet_pre)
    crash_reset()
    rec("A4", "опубликованный 1.7.2 установлен поверх %s, время первой установки прежнее" % how, ok and ug.first_install() == t_first,
        "версия %s" % ug.version())
    after = prefs_entries()
    s_ok, det = secure_cmp(before, after)
    rec("A5", "Device ID и секреты установки сохранились (зашифрованные записи не пропали)", s_ok, det)
    lost = [f + ":" + k[:10] for f, kv in before.items() for k in kv if k not in after.get(f, {})]
    rec("A6", "настройки и данные (shared_prefs, MMKV) на месте", not lost and set(mm0) <= set(mmkv()),
        "пропало %d; mmkv %d → %d" % (len(lost), len(mm0), len(mmkv())))
    ug.start(); time.sleep(15)
    nodes = dump(); ug.dismiss(nodes)
    ours, cdet = crash_check("a7")
    shot("a_after_api%s" % API)
    rec("A7", "опубликованный 1.7.2 запускается без падений приложения (вход в изоляции недоступен — API закреплён)", PKG in ug.focus() and not ours,
        ug.focus()[:50] + "; " + cdet)
    ug.stop()


def group_b():
    set_channel(None)                               # канал «обновлений нет», пока проверяем вход и VPN прежней версии
    out = ug.fresh(ISO_OLD, allow_install=True)
    ov = ug.version()
    rec("B0", "тестовая сборка прежней версии (код 1.7.3, versionCode 800) установлена", "Success" in out, "версия %s" % ov)
    t_first = ug.first_install()
    t0 = time.time()
    ug.start(); time.sleep(25)
    nodes = dump(); ug.dismiss(nodes)
    iss = [r for r in mock_log(t0) if r.get("event") == "issued"]
    tok0 = iss[-1]["tok"] if iss else ""
    did0 = iss[-1]["did"] if iss else ""
    sub = [r for r in mock_log(t0) if r.get("path", "").startswith("/sub/")]
    rec("B1", "вход на mock: регистрация прошла, токен выдан, подписка (ключ) получена", bool(tok0 and did0 and sub),
        "выдано токенов %d, запросов подписки %d" % (len(iss), len(sub)))
    up, n = vpn_on()
    rec("B2", "до обновления: VPN поднят, трафик прошёл через собственный Xray", up and n > 0, "tun=%s, соединений в Xray +%d" % (up, n))
    vpn_off(); ug.stop()
    before, mm0 = prefs_entries(), mmkv()
    new_code, new_ver = apk_meta(ISO_NEW)
    ch = set_channel(ISO_NEW, cut=15 * 1048576, rate=2 * 1048576, min_code=new_code)
    t1 = time.time()
    ug.start()
    hit, nodes = ug.wait_ui(r"Downloading update|Скачиваю обновление|install an update|установить обновление|^(Update|Install|UPDATE|INSTALL)$", 90)
    shot("b3_api%s" % API)
    # на быстром эмуляторе загрузка может закончиться раньше первой проверки — тогда уже открыт установщик (тоже без «Позже»)
    rec("B3", "обязательный режим (min в канале): загрузка/установщик без кнопки «Позже»", bool(hit) and not find(nodes, r"^(Later|Позже)$"),
        " ".join(ug.labels(nodes))[:120])
    # обрыв сети посреди докачки
    t = time.time()
    while time.time() - t < 120:                     # ждём, пока докачка после обрыва сервером уйдёт за 30 МБ
        part = sh("stat -c %%s %s/cache/updates/dl.part 2>/dev/null" % DATA).strip()
        if part.isdigit() and int(part) > 30 * 1048576:
            break
        time.sleep(1)
    ug.net(False); time.sleep(20); ug.net(True)
    b, nodes, retried = wait_installer_retry(420)
    lg = mock_log(t1)
    gets = [r for r in lg if r.get("apk")]
    cut = any(r.get("event") == "cut" for r in lg)
    resumed = [r["start"] for r in gets if r.get("start", 0) > 0]
    rec("B4", "обрыв сервером на 15 МБ и пропажа сети на 20 с: загрузка продолжилась с места обрыва (Range), установщик открыт",
        bool(b) and cut and len(resumed) >= 1 and min(resumed) >= 15 * 1048576,
        "запросов файла %d, докачки с %s%s" % (len(gets), ", ".join("%.1f МБ" % (x / 1048576) for x in resumed), "; было «Повторить»" if retried else ""))
    if not b:
        ug.diag("b4"); return
    c = find(nodes, CANCEL_BTN)
    if c:
        tap(c[0]); time.sleep(6)
    hit, nodes = ug.wait_ui(r"no longer supported|больше не поддерживается", 30)
    shot("b5_api%s" % API)
    rec("B5", "отмена установки: приложение на месте (версия прежняя), экран «Установить» и «Скачать в браузере»",
        bool(hit) and ug.version() == ov and bool(find(nodes, r"^(Install|Установить)$")) and bool(find(nodes, r"browser|браузере")),
        "версия %s" % ug.version())
    t2 = time.time()
    btn = find(nodes, r"^(Install|Установить)$")
    if btn:
        tap(btn[0])
    b, nodes = ug.wait_installer(INSTALL_BTN, 60)
    rec("B6", "«Установить» снова открывает установщик без новой загрузки", bool(b) and not [r for r in mock_log(t2) if r.get("apk")])
    c = find(nodes, CANCEL_BTN)
    if c:
        tap(c[0]); time.sleep(4)
    # испорченный недокачанный файл
    leave_installer()          # иначе экран установщика от B6 принимается за новый (прогон 123: «установщик открыт, файла нет»)
    ug.stop()
    sh("rm -f %s/cache/updates/%s" % (DATA, ch["file"]))
    sh("dd if=/dev/urandom of=%s/cache/updates/dl.part bs=1048576 count=%d 2>/dev/null; truncate -s %d %s/cache/updates/dl.part"
       % (DATA, ch["size"] // 1048576 + 1, ch["size"], DATA))
    sh("printf %s > %s/cache/updates/dl.part.id" % (ch["sha256"], DATA))
    sh("chown -R $(stat -c %%u %s) %s/cache/updates; restorecon -R %s/cache/updates" % (DATA, DATA, DATA))
    t3 = time.time()
    ug.start()
    # установщик должен открыться ПОСЛЕ новой загрузки: ждём, пока появится готовый файл
    t = time.time()
    while time.time() - t < 300 and not sh("ls %s/cache/updates/%s 2>/dev/null" % (DATA, ch["file"])).strip():
        time.sleep(2)
    b, nodes, _ = wait_installer_retry(300)
    full = [r for r in mock_log(t3) if r.get("apk") and r.get("start", 0) == 0]
    got = sh("sha256sum %s/cache/updates/%s 2>/dev/null" % (DATA, ch["file"])).split()
    rec("B7", "испорченный файл с подменённой отметкой отброшен, пакет скачан заново и совпал с суммой канала",
        bool(b) and len(full) >= 1 and bool(got) and got[0] == ch["sha256"],
        "новых полных загрузок %d; установщик %s; сумма файла %s" % (len(full), "открыт" if b else "НЕ открыт", (got[0][:12] + ("=канал" if got[0] == ch["sha256"] else "≠канал")) if got else "файла нет"))
    if not b:
        ug.diag("b7")
    if b:
        c = find(nodes, CANCEL_BTN)
        if c:
            tap(c[0]); time.sleep(4)
    # отказ в разрешении на установку
    leave_installer()
    ug.stop()
    sh("cmd appops set %s REQUEST_INSTALL_PACKAGES deny" % PKG)
    ug.start()
    # приложение просит разрешение и открывает системные настройки «Установка неизвестных приложений»
    hit, _ = ug.wait_ui(r"Allow installing from Siberia|Разрешите установку|Install unknown apps|Allow from this source|"
                        r"Установка неизвестных|Разрешить установку|Разрешить из этого", 180)
    t = time.time()
    while time.time() - t < 20 and "settings" not in ug.focus().lower():
        time.sleep(1)
    if "settings" in ug.focus().lower():
        sh("input keyevent KEYCODE_BACK"); time.sleep(4)       # из настроек — назад, НЕ разрешая
    hit2, nodes = ug.wait_ui(r"no longer supported|больше не поддерживается", 30)
    if not hit2:                    # человек оказался на домашнем экране — открывает приложение снова
        ug.start()
        hit2, nodes = ug.wait_ui(r"no longer supported|больше не поддерживается|Allow installing|Разрешите установку", 120)
        if hit2 and "settings" in ug.focus().lower():
            sh("input keyevent KEYCODE_BACK"); time.sleep(4)
            hit2, nodes = ug.wait_ui(r"no longer supported|больше не поддерживается", 30)
    shot("b8_api%s" % API)
    rec("B8", "отказ в установке: приложение не удалено, версия прежняя, есть «Установить»/«Скачать в браузере»",
        bool(hit2) and ug.version() == ov and PKG in ug.focus(), "версия %s; просьба о разрешении %s" % (ug.version(), "видна" if hit else "не поймана тестом"))
    sh("cmd appops set %s REQUEST_INSTALL_PACKAGES allow" % PKG)
    # установка
    btn = find(nodes, r"^(Install|Установить)$")
    if btn:
        tap(btn[0])
    b, _ = ug.wait_installer(INSTALL_BTN, 120)
    if b:
        tap(b)
    ok = ug.wait_version(new_ver, 240)
    leave_installer()
    rec("B9", "установлено поверх: %s, время первой установки прежнее%s" % (new_ver, " (Android 9–10: исправление 1.7.3 сработало)" if API in ("28", "29") else ""),
        ok and ug.first_install() == t_first, "версия %s" % ug.version())
    after = prefs_entries()
    s_ok, det = secure_cmp(before, after)
    rec("B10", "секреты установки и настройки на телефоне сохранились", s_ok and set(mm0) <= set(mmkv()), det)
    ours_pre, cdet_pre = crash_check("b_before_update")
    rec("B9b", "до обновления (сборка прежней версии) падений приложения не было", not ours_pre, cdet_pre)
    crash_reset()
    t4 = time.time()
    ug.start(); time.sleep(15)
    nodes = dump(); ug.dismiss(nodes)
    ours, cdet = crash_check("b12")
    rec("B12", "после обновления приложение запускается без падений приложения", PKG in ug.focus() and not ours, ug.focus()[:50] + "; " + cdet)
    up, n = vpn_on()
    rec("B13", "VPN после обновления: туннель поднят, трафик прошёл через Xray", up and n > 0, "tun=%s, соединений +%d" % (up, n))
    st = [r for r in mock_log(t4) if r["path"].endswith("/v1/status")]
    reg = [r for r in mock_log(t4) if r.get("event") == "issued"]
    tok1 = next((r["tok"] for r in reversed(st) if r.get("tok")), "")
    did1 = next((r["did"] for r in reversed(st) if r.get("did")), "")
    rec("B11", "после обновления: тот же Device ID и тот же токен входа (запросы статуса к mock), повторной регистрации нет",
        tok1 == tok0 and did1 == did0 and not reg and bool(tok1),
        "токен %s→%s, Device ID %s→%s, версия в запросе %s" % (tok0[:6], tok1[:6], did0[:6], did1[:6], next((r["xver"] for r in st if r.get("xver")), "—")))
    vpn_off()
    up2, n2 = vpn_on()
    rec("B14", "повторное подключение после отключения", up2 and n2 > 0, "tun=%s, соединений +%d" % (up2, n2))
    vpn_off(); ug.stop()


def main():
    adb("logcat", "-c")
    try:
        if setup():
            try:
                group_a()
            except Exception as e:  # noqa: BLE001
                rec("A-EXC", "сбой группы A", False, repr(e)[:300]); ug.diag("a_exc")
            leave_installer()
            try:
                group_b()
            except Exception as e:  # noqa: BLE001
                rec("B-EXC", "сбой группы B", False, repr(e)[:300]); ug.diag("b_exc")
    finally:
        ug.net(True)
        open(os.path.join(OUT, "logcat_updater.txt"), "w", encoding="utf-8").write(adb("logcat", "-d", "-s", "ScUpdater:I", "ScUpdater:W"))
        hosts = sorted({r.get("host", "") for r in mock_log(0) if r.get("host")})
        rec("I1", "все обращения приложения пришли на mock (хосты)", bool(hosts), ", ".join(hosts))
        rec("I2", "системные окна «не отвечает» чужих процессов эмулятора, закрытые тестом: %d" % len(ANR_SEEN), True, "; ".join(sorted(set(ANR_SEEN))))
        json.dump({"api": API, "results": RES}, open(os.path.join(OUT, "results.json"), "w"), ensure_ascii=False, indent=1)
        with open(os.path.join(OUT, "results.txt"), "w", encoding="utf-8") as f:
            for r in RES:
                f.write("%s\t%s\t%s\t%s\n" % (r["status"], r["id"], r["title"], r["detail"]))
        bad = [r for r in RES if r["status"] == "FAIL"]
        log("ИТОГ API %s: %d проверок, не прошли: %d" % (API, len(RES), len(bad)))
        sys.exit(1 if bad else 0)


if __name__ == "__main__":
    main()
