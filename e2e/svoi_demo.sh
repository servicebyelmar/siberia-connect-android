#!/bin/bash
# Демонстрация «Свои»: два узла xray (разные исходящие адреса) + тестовый сервер + сценарий через интерфейс APK на эмуляторе Android TV.
set -euo pipefail
fail() { echo "Svoi preflight: $*" >&2; exit 1; }
# Не затрагиваем телефон, ТВ или сохранённый локальный AVD. Нужен свежий эмулятор в одноразовой CI-машине.
[[ ${GITHUB_ACTIONS:-} == true && ${SVOI_DISPOSABLE:-} == github-hosted ]] || fail "ephemeral CI only"
OUT=demo_out; mkdir -p "$OUT"
ROOT=$(pwd)
PKG=com.siberiaconnect.vpn.tv.svoitest
AAPT="$ANDROID_HOME/build-tools/37.0.0/aapt2"
"$AAPT" dump badging apk/tv.apk > "$OUT/badging.txt"
grep -Fq "package: name='$PKG' " "$OUT/badging.txt" || fail "not the isolated TV APK"
grep -q '^application-debuggable' "$OUT/badging.txt" || fail "not a debug APK"
python3 - <<'PY'
import zipfile
with zipfile.ZipFile("apk/tv.apk") as apk:
    if not any(b"http://10.0.2.2:8099" in apk.read(f) for f in apk.namelist()
               if f.startswith("classes") and f.endswith(".dex")):
        raise SystemExit("Missing local TV fixture")
PY
grep -E "^package:" "$OUT/badging.txt" | tee "$OUT/package.txt"
sha256sum apk/tv.apk | tee "$OUT/sha256.txt"
ANDROID_SERIAL=$(adb get-serialno)
[[ $ANDROID_SERIAL =~ ^emulator-[0-9]+$ ]] || fail "not an emulator"
export ANDROID_SERIAL
[[ $(adb shell getprop ro.kernel.qemu) == 1 || $(adb shell getprop ro.boot.qemu) == 1 ]] || fail "not QEMU"
[[ $(adb shell getprop ro.build.version.sdk) == 34 ]] || fail "unexpected API"
packages=$(adb shell pm list packages)
[[ $packages == *package:android* && $packages != *package:com.siberiaconnect.vpn* ]] || fail "expected a clean AVD"

# Защита действует внутри одноразового AVD, даже если в приложение вернётся внешний запрос.
# Сеть хоста не меняем. Без обеих таблиц не устанавливаем и не запускаем приложение.
adb root
adb wait-for-device
[[ $(adb shell id -u) == 0 ]] || fail "cannot isolate this image"
adb shell 'set -e
for fw in iptables ip6tables; do
    "$fw" -w -N SVOI_TEST
    "$fw" -w -A SVOI_TEST -o lo -j RETURN
    if [ "$fw" = iptables ]; then
        for port in 8099 10001 10002; do
            "$fw" -w -A SVOI_TEST -d 10.0.2.2 -p tcp --dport "$port" -j RETURN
        done
    fi
    "$fw" -w -A SVOI_TEST -j DROP
    "$fw" -w -I OUTPUT 1 -j SVOI_TEST
done'
verify_isolation() {
  adb shell 'set -e
  for fw in iptables ip6tables; do
      "$fw" -w -C OUTPUT -j SVOI_TEST
      "$fw" -w -C SVOI_TEST -j DROP
      "$fw" -w -S SVOI_TEST
  done' | tee -a "$OUT/isolation.txt"
}
verify_isolation
unset SVOI_BOT_TOKEN SVOI_BOT_SECRET SVOI_BILLING_SECRET
pids=()
cleanup() { for pid in "${pids[@]}"; do kill "$pid" 2>/dev/null || true; done; }
trap cleanup EXIT

node() { # имя порт uuid-хвост исходящий_адрес
  cat > "$OUT/$1.json" <<EOF
{"log":{"loglevel":"info","access":"$ROOT/$OUT/$1_access.log","error":"$ROOT/$OUT/$1_error.log"},
 "inbounds":[{"tag":"$1-in","listen":"127.0.0.1","port":$2,"protocol":"vless",
   "settings":{"clients":[{"id":"6f2a1c3e-0000-4000-8000-0000000000$3"}],"decryption":"none"},"streamSettings":{"network":"tcp"}}],
 "outbounds":[{"tag":"direct","protocol":"freedom","sendThrough":"$4","settings":{"redirect":"127.0.0.1:8099","finalRules":[{"action":"allow","network":"tcp","ip":["127.0.0.0/8"],"port":"8099"}]}}]}
EOF
  xray/xray run -c "$OUT/$1.json" > "$OUT/$1_stdout.log" 2>&1 &
  pids+=("$!")
}
node nodeA 10001 01 127.0.0.2     # «Тайга»
node nodeB 10002 02 127.0.0.3     # «Лёд»
python3 -u svoi-backend/svoi_server.py --host 127.0.0.1 --port 8099 --test > "$OUT/server.log" 2>&1 &
pids+=("$!")
sleep 4
for pid in "${pids[@]}"; do kill -0 "$pid"; done
curl -fsS --noproxy '*' --max-time 5 -X POST http://127.0.0.1:8099/test/metrics > /dev/null
adb install apk/tv.apk 2>&1 | tee "$OUT/install.txt"
grep -q '^Success' "$OUT/install.txt" || fail "could not install debug TV APK"
export SVOI_PKG="$PKG"
verify_isolation
python3 e2e/svoi_demo.py
verify_isolation
