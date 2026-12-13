#!/bin/bash
# Only for a disposable GitHub-hosted AVD. The stock guest, adb, local API and both nodes share one isolated network.
set -euo pipefail
mkdir -p demo_out
python3 -B e2e/svoi_net.py | tee demo_out/isolation.txt
export ANDROID_SERIAL=emulator-5554
adb start-server
"$ANDROID_HOME/emulator/emulator" -port 5554 -avd svoi -no-window -gpu swiftshader_indirect \
    -noaudio -no-boot-anim -no-snapshot > demo_out/avd.log 2>&1 &
avd=$!
cleanup() {
    timeout 10 adb emu kill >/dev/null 2>&1 || true
    kill "$avd" 2>/dev/null || true
    timeout 10 adb kill-server >/dev/null 2>&1 || true
}
trap cleanup EXIT
until [[ $(timeout 10 adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true) == 1 ]]; do
    kill -0 "$avd" || { echo "Android TV emulator exited before boot"; exit 1; }
    (( SECONDS < 600 )) || { echo "Android TV boot timed out"; exit 1; }
    sleep 3
done
echo "Disposable Android TV emulator booted"
python3 -B e2e/svoi_net.py | tee -a demo_out/isolation.txt
bash e2e/svoi_demo.sh
