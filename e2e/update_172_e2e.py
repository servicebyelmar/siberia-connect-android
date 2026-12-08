#!/usr/bin/env python3
"""E2E 1.7.2 (08.12.2026): обновление в эмуляторе Android 9 / 10 / 14 / 15 / 16 по БОЕВОМУ каналу.

Группа A — реальный путь пользователя: официальный 1.6.1 из публичной раздачи → его встроенный обновлятор → 1.7.2.
  установка поверх, Device ID / вход / настройки (зашифрованное хранилище и MMKV) на месте, VPN после обновления,
  повторное подключение к серверу.
Группа B — обновлятор 1.7.2 (тот же код с versionCode 800, подписан боевым ключом; канал требует min=807 → обязательный режим):
  B1 обязательный режим без «Позже»; B2 обрыв сети посреди загрузки и докачка; B3 отмена установщика → экран «Установить»,
  приложение на месте; B4 «Установить» — без повторной загрузки; B5 испорченный недокачанный файл отбрасывается, пакет
  скачивается заново и проходит проверку суммы; B6 отказ в разрешении на установку — приложение на месте и работает;
  B7 установка → 1.7.2, данные на месте, VPN.
Переменные: OLD161_APK (официальный 1.6.1), E2E_APK (код 1.7.2, versionCode 800), NEW_APK (опубликованный 1.7.2), OUT, API.
"""
import hashlib, json, os, re, subprocess, sys, time, urllib.request

for k in ("PUB143_APK", "PUB150_APK", "OLD_APK"):
    os.environ.setdefault(k, "-")
os.environ.setdefault("NEW_APK", "-")
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import update_gate_e2e as ug  # noqa: E402  (общие помощники: adb, dump, find, tap, установщик, VPN)

PKG = ug.PKG
OLD161, E2E, NEW = os.environ["OLD161_APK"], os.environ["E2E_APK"], os.environ["NEW_APK"]
OUT = ug.OUT
API = os.environ.get("API", "?")
CHANNEL = "https://sibirapp.duckdns.org/app/dl/version.json"
INSTALL_BTN = r"^(Update|Install|Обновить|Установить|UPDATE|INSTALL)$"
RES = ug.RES
sh, adb, rec, dump, find, tap, shot, log = ug.sh, ug.adb, ug.rec, ug.dump, ug.find, ug.tap, ug.shot, ug.log
DATA = "/data/data/%s" % PKG


def prefs_entries():
    """{файл: {имя ключа (зашифрованное детерминированно): запись целиком}} — значения не расшифровываем."""
    out = {}
    for f in sh("ls %s/shared_prefs 2>/dev/null" % DATA).split():
        if not f.endswith(".xml"):
            continue
        x = sh("cat %s/shared_prefs/%s" % (DATA, f))
        out[f] = {m.group(1): m.group(0) for m in re.finditer(r'<\w+ name="([^"]+)"[^>]*?(?:/>|>.*?</\w+>)', x, re.S)}
    return out


def mmkv_files():
    return sorted(x for x in sh("ls %s/files/mmkv 2>/dev/null" % DATA).split() if x)


def compare(before, after):
    lost, same, changed = [], 0, 0
    for f, kv in before.items():
        for k, v in kv.items():
            if k not in after.get(f, {}):
                lost.append("%s:%s" % (f, k[:12]))
            elif after[f][k] == v:
                same += 1
            else:
                changed += 1
    return lost, same, changed


def secure_ok(before, after):
    """sc_secure: ни один ключ не пропал; записи, которые приложение не переписывает (Device ID, секрет установки), — те же."""
    b, a = before.get("sc_secure.xml", {}), after.get("sc_secure.xml", {})
    lost = [k for k in b if k not in a]
    same = sum(1 for k in b if a.get(k) == b[k])
    return (bool(b) and not lost and same >= 1), "ключей до %d, после %d, без изменений %d, пропало %d" % (len(b), len(a), same, len(lost))


def channel():
    return json.load(urllib.request.urlopen(CHANNEL + "?t=%d" % time.time(), timeout=30))


def part_size():
    m = re.search(r"(\d+)", sh("stat -c %%s %s/cache/updates/dl.part 2>/dev/null" % DATA))
    return int(m.group(1)) if m else 0


def overlay_text():
    return " ".join(ug.labels(dump()))


def wait_text(rx, timeout=90):
    hit, nodes = ug.wait_ui(rx, timeout)
    return hit, nodes


def logcat_updater():
    return adb("logcat", "-d", "-s", "ScUpdater:I", "ScUpdater:W")


def group_a(meta, base_ip):
    want = meta["version"]
    out = ug.fresh(OLD161, allow_install=True)
    rec("A1", "Android %s: официальный 1.6.1 установлен из публичной раздачи" % API, "Success" in out and ug.version() == "1.6.1", out.strip()[-60:])
    t_first = ug.first_install()
    ug.start()
    # 1.6.1 при запуске сам видит 1.7.2 в канале: «Позже» — чтобы сначала снять состояние до обновления
    later, nodes = ug.wait_ui(r"^(Later|Позже)$", 60)
    if later:
        tap(later); time.sleep(3)
    time.sleep(25)                     # первый вход: гостевой аккаунт, Device ID, ключ
    before = prefs_entries(); mm_before = mmkv_files()
    rec("A2", "вход выполнен, Device ID и ключ сохранены приложением (sc_secure)", bool(before.get("sc_secure.xml")),
        "файлы: %s; mmkv: %d" % (", ".join(sorted(before)), len(mm_before)))
    up = ug.vpn_connect()
    nodes = dump()
    lab = " ".join(ug.labels(nodes))
    blocked = bool(re.search(r"устарела|больше не подключается", lab))
    rec("A3", "старая 1.6.1: VPN либо работает, либо сервер просит обновиться (вход при этом НЕ сбрасывается)",
        (up or blocked) and bool(prefs_entries().get("sc_secure.xml")), "tun=%s, просьба обновиться=%s" % (up, blocked))
    ug.vpn_stop(); ug.stop()
    # обновление встроенным механизмом 1.6.1 (как у пользователя)
    ug.start()
    b, nodes = ug.wait_installer(INSTALL_BTN, 420)
    shot("a_installer_api%s" % API)
    rec("A4", "1.6.1 сам скачал 1.7.2 из боевого канала и открыл установщик Android", bool(b))
    if not b:
        ug.diag("a4")
        return
    tap(b)
    ok = ug.wait_version(want, 240)
    rec("A5", "установлено поверх: версия %s, время первой установки прежнее" % want, ok and ug.first_install() == t_first,
        "версия %s; %s → %s" % (ug.version(), t_first, ug.first_install()))
    after = prefs_entries()
    ok2, det = secure_ok(before, after)
    rec("A6", "Device ID, секрет установки и вход сохранились (зашифрованные записи не пропали и не перезаписаны)", ok2, det)
    lost, same, changed = compare(before, after)
    rec("A7", "настройки и данные (все shared_prefs, MMKV) на месте", not lost and set(mm_before) <= set(mmkv_files()),
        "пропало %d, без изменений %d, изменено %d; mmkv %d → %d" % (len(lost), same, changed, len(mm_before), len(mmkv_files())))
    ug.start(); time.sleep(20)
    nodes = dump(); ug.dismiss(nodes)
    lab = " ".join(ug.labels(nodes))
    shot("a_after_api%s" % API)
    rec("A8", "1.7.2 запускается: без заставки обновления, без просьбы войти", not re.search(ug.OVERLAY + r"|Войти|Sign in", lab),
        "фокус %s" % ug.focus()[:60])
    up = ug.vpn_connect()
    ip = ug.egress_ip() if up else None
    rec("A9", "VPN после обновления: туннель поднят, трафик идёт через сервер", up and ip and ip != base_ip, "выход %s (без VPN %s)" % (ip, base_ip))
    rec("A10", "через VPN открывается сайт", up and ug.site_ok())
    ug.vpn_stop()
    up2 = ug.vpn_connect()
    rec("A11", "повторное подключение к серверу после отключения", up2 and ug.site_ok())
    ug.vpn_stop(); ug.stop()


def group_b(meta, base_ip):
    want = meta["version"]
    rec("B0", "канал требует минимум (min=%s), есть arm64-вариант" % meta.get("min"), int(meta.get("min") or 0) % 1000000 == 807 and bool(meta.get("arm64")))
    out = ug.fresh(E2E, allow_install=True)
    ov = ug.version()
    rec("B1a", "сборка обновлятора 1.7.2 (versionCode 800) установлена", "Success" in out and ov != want, "версия %s" % ov)
    t_first = ug.first_install()
    ug.start(); time.sleep(18)
    before = prefs_entries()
    hit, nodes = wait_text(r"Downloading update|Скачиваю обновление", 90)
    shot("b1_api%s" % API)
    lab = " ".join(ug.labels(nodes))
    rec("B1b", "обязательный режим: идёт загрузка, кнопки «Позже» нет", bool(hit) and not find(nodes, r"^(Later|Позже)$"), lab[:150])
    # B2: обрыв посреди загрузки
    t0 = time.time()
    while time.time() - t0 < 120 and part_size() < 8 * 1048576:
        time.sleep(1)
    p1 = part_size()
    ug.net(False); time.sleep(15)
    p2 = part_size()
    ug.net(True)
    # 1.7.2 делает до 3 попыток на каждый из двух адресов; если сеть пропала дольше — экран «Повторить» (докачка с того же места)
    retried = False
    t0 = time.time(); b = None
    while time.time() - t0 < 420:
        b, nodes = ug.wait_installer(INSTALL_BTN, 10)
        if b:
            break
        r = find(nodes, r"^(Try again|Повторить)$")
        if r and not retried:
            tap(r[0]); retried = True
    lg = logcat_updater()
    resumed = re.search(r"загрузка \S+ с (\d+): ответ 206", lg)
    rec("B2", "обрыв сети на %.1f МБ: загрузка продолжилась с места обрыва (HTTP 206), а не с нуля" % (p1 / 1048576.0),
        bool(b) and bool(resumed) and int(resumed.group(1)) >= p1 * 0.9 if resumed else False,
        "до обрыва %d, в обрыве %d, докачка с %s%s" % (p1, p2, resumed.group(1) if resumed else "—", "; понадобилось «Повторить»" if retried else ""))
    if not b:
        ug.diag("b2")
        return
    # B3: отмена установщика
    cancel = find(nodes, r"^(Cancel|Отмена|CANCEL|ОТМЕНА)$")
    if cancel:
        tap(cancel[0]); time.sleep(6)
    hit, nodes = wait_text(r"больше не поддерживается|no longer supported", 30)
    shot("b3_api%s" % API)
    rec("B3", "отмена установки: приложение на месте (прежняя версия), экран «Установить» + «Скачать в браузере»",
        bool(hit) and ug.version() == ov and bool(find(nodes, r"^(Install|Установить)$")) and bool(find(nodes, r"браузере|browser")),
        "версия %s" % ug.version())
    # B4: «Установить» без повторной загрузки
    rx1 = ug.rx_total()
    btn = find(nodes, r"^(Install|Установить)$")
    if btn:
        tap(btn[0])
    b, nodes = ug.wait_installer(INSTALL_BTN, 60)
    rx2 = ug.rx_total()
    rec("B4", "«Установить» сразу открывает установщик с уже скачанным файлом (сеть %.2f МБ)" % ((rx2 - rx1) / 1048576.0),
        bool(b) and (rx2 - rx1) < 8 * 1048576)
    if b:
        c = find(nodes, r"^(Cancel|Отмена|CANCEL|ОТМЕНА)$")
        if c:
            tap(c[0]); time.sleep(4)
    # B5: испорченный недокачанный файл
    ug.stop()
    fn = meta["file"]
    sh("rm -f %s/cache/updates/%s" % (DATA, fn))
    sh("dd if=/dev/urandom of=%s/cache/updates/dl.part bs=1048576 count=%d 2>/dev/null; truncate -s %d %s/cache/updates/dl.part"
       % (DATA, meta["size"] // 1048576 + 1, meta["size"], DATA))
    sh("printf %s > %s/cache/updates/dl.part.id" % (meta["sha256"], DATA))
    sh("chown -R $(stat -c %%u %s) %s/cache/updates; restorecon -R %s/cache/updates" % (DATA, DATA, DATA))
    adb("logcat", "-c")
    ug.start()
    b, nodes = ug.wait_installer(INSTALL_BTN, 420)
    got = sh("sha256sum %s/cache/updates/%s 2>/dev/null" % (DATA, fn)).split()
    rec("B5", "испорченный файл с подменённой отметкой отброшен: пакет скачан заново и совпал с суммой канала",
        bool(b) and bool(got) and got[0] == meta["sha256"], "sha %s" % (got[0][:16] if got else "—"))
    if b:
        c = find(nodes, r"^(Cancel|Отмена|CANCEL|ОТМЕНА)$")
        if c:
            tap(c[0]); time.sleep(4)
    # B6: отказ в разрешении на установку
    ug.stop()
    sh("cmd appops set %s REQUEST_INSTALL_PACKAGES deny" % PKG)
    ug.start()
    hit, nodes = wait_text(r"Allow installing from Siberia|Разрешите установку", 120)
    time.sleep(3)
    sh("input keyevent KEYCODE_BACK"); time.sleep(4)     # из настроек — назад, не разрешая
    hit2, nodes = wait_text(r"больше не поддерживается|no longer supported", 30)
    shot("b6_api%s" % API)
    rec("B6", "отказ в установке: приложение не удалено, версия прежняя, экран «Установить»/«Скачать в браузере»",
        bool(hit) and bool(hit2) and ug.version() == ov and PKG in ug.focus(), "версия %s" % ug.version())
    sh("cmd appops set %s REQUEST_INSTALL_PACKAGES allow" % PKG)
    # B7: установка
    btn = find(nodes, r"^(Install|Установить)$")
    if btn:
        tap(btn[0])
    b, nodes = ug.wait_installer(INSTALL_BTN, 120)
    if b:
        tap(b)
    ok = ug.wait_version(want, 240)
    after = prefs_entries()
    ok2, det = secure_ok(before, after)
    rec("B7a", "установлено поверх: %s, время первой установки прежнее" % want, ok and ug.first_install() == t_first, "версия %s" % ug.version())
    rec("B7b", "Device ID, вход и настройки сохранились", ok2, det)
    ug.start(); time.sleep(15)
    up = ug.vpn_connect()
    ip = ug.egress_ip() if up else None
    rec("B7c", "VPN после обновления работает", up and ip and ip != base_ip and ug.site_ok(), "выход %s" % ip)
    ug.vpn_stop(); ug.stop()


def main():
    meta = channel()
    log("канал: %s" % json.dumps({k: meta.get(k) for k in ("version", "versionCode", "min", "file", "size")}, ensure_ascii=False))
    adb("root"); time.sleep(3)
    for k in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"):
        sh("settings put global %s 0" % k)
    ug.net(True)
    base_ip = ug.egress_ip()
    rec("E0", "эмулятор Android API %s: интернет есть" % API, bool(base_ip), "адрес без VPN %s" % base_ip)
    try:
        group_a(meta, base_ip)
    except Exception as e:  # noqa: BLE001
        rec("A-EXC", "сбой группы A", False, repr(e)[:300]); ug.diag("a_exc")
    try:
        group_b(meta, base_ip)
    except Exception as e:  # noqa: BLE001
        rec("B-EXC", "сбой группы B", False, repr(e)[:300]); ug.diag("b_exc")
    finally:
        ug.net(True)
        open(os.path.join(OUT, "logcat_updater.txt"), "w", encoding="utf-8").write(logcat_updater())
        json.dump({"api": API, "results": RES}, open(os.path.join(OUT, "results.json"), "w"), ensure_ascii=False, indent=1)
        with open(os.path.join(OUT, "results.txt"), "w", encoding="utf-8") as f:
            for r in RES:
                f.write("%s\t%s\t%s\t%s\n" % ("OK" if r["ok"] else "FAIL", r["id"], r["title"], r["detail"]))
        bad = [r for r in RES if not r["ok"]]
        log("ИТОГ API %s: %d проверок, не прошли: %d" % (API, len(RES), len(bad)))
        sys.exit(1 if bad else 0)


if __name__ == "__main__":
    main()
