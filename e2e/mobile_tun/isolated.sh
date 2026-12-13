#!/usr/bin/env bash
set -euo pipefail
qa=$1
folder=$2
[[ "$SC_RUNNER" == github-hosted && "$GITHUB_ACTIONS" == true && "$ANDROID_SERIAL" == emulator-5554 ]]
python3 -B "$qa/guard.py"
bash "$qa/avd.sh" verify
adb start-server
"$ANDROID_HOME/emulator/emulator" -port 5554 -avd sc-mobile-isolated -no-window -gpu swiftshader_indirect \
    -noaudio -cores 2 -memory 3072 -no-boot-anim -no-snapshot -camera-back none -camera-front none -dns-server 127.0.0.1 \
    > "$folder/avd.log" 2>&1 &
emu=$!
cleanup() {
    timeout 10 adb emu kill >/dev/null 2>&1 || true
    kill "$emu" 2>/dev/null || true
    timeout 10 adb kill-server >/dev/null 2>&1 || true
}
trap cleanup EXIT
until [[ $(timeout 10 adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true) == 1 ]]; do
    kill -0 "$emu" || { echo "QA emulator exited before boot"; exit 1; }
    (( SECONDS < 600 )) || { echo "Disposable AVD boot timeout"; exit 1; }
    sleep 3
done
python3 -B "$qa/guard.py"
python3 -B "$qa/flow.py" "$folder"
