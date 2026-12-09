#!/bin/bash
# Демонстрация «Свои»: два узла xray (разные исходящие адреса) + тестовый сервер + сценарий через интерфейс APK на эмуляторе Android TV.
set -u
OUT=demo_out; mkdir -p "$OUT"
ROOT=$(pwd)

node() { # имя порт uuid-хвост исходящий_адрес
  cat > "$OUT/$1.json" <<EOF
{"log":{"loglevel":"info","access":"$ROOT/$OUT/$1_access.log","error":"$ROOT/$OUT/$1_error.log"},
 "inbounds":[{"tag":"$1-in","listen":"0.0.0.0","port":$2,"protocol":"vless",
   "settings":{"clients":[{"id":"6f2a1c3e-0000-4000-8000-0000000000$3"}],"decryption":"none"},"streamSettings":{"network":"tcp"}}],
 "outbounds":[{"tag":"direct","protocol":"freedom","sendThrough":"$4","settings":{"redirect":"127.0.0.1:8099","finalRules":[{"action":"allow","network":"tcp","ip":["127.0.0.0/8"],"port":"8099"}]}}]}
EOF
  nohup xray/xray run -c "$OUT/$1.json" > "$OUT/$1_stdout.log" 2>&1 &
}
node nodeA 10001 01 127.0.0.2     # «Тайга»
node nodeB 10002 02 127.0.0.3     # «Лёд»
nohup python3 -u svoi-backend/svoi_server.py --host 0.0.0.0 --port 8099 --test > "$OUT/server.log" 2>&1 &
sleep 4
curl -s -X POST localhost:8099/test/metrics | head -c 200; echo
adb wait-for-device

AAPT=$(ls "$ANDROID_HOME"/build-tools/*/aapt2 2>/dev/null | tail -1)
"$AAPT" dump badging apk/tv.apk > "$OUT/badging.txt" 2>&1
PKG=$(grep -o "package: name='[^']*'" "$OUT/badging.txt" | head -1 | sed "s/.*name='//;s/'//")
grep -E "^package:" "$OUT/badging.txt" | tee "$OUT/package.txt"
sha256sum apk/tv.apk | tee "$OUT/sha256.txt"
adb install -r apk/tv.apk 2>&1 | tee "$OUT/install.txt"
export SVOI_PKG="$PKG"
python3 e2e/svoi_demo.py
RC=$?
exit $RC
