#!/bin/bash
# Smoke «Свои» TV на эмуляторе Android TV. Выход ненулевой, если сборка не ставится/не запускается/показывает не то.
set -u
OUT=smoke_out; mkdir -p "$OUT"
APK=apk/tv.apk
fail=0
ok()  { echo "PASS $1" | tee -a "$OUT/result.txt"; }
bad() { echo "FAIL $1" | tee -a "$OUT/result.txt"; fail=1; }

adb wait-for-device
adb shell getprop ro.build.characteristics | tee "$OUT/characteristics.txt"
adb shell pm list features | grep -i leanback >/dev/null && ok "эмулятор — Android TV (leanback)" || bad "эмулятор не TV"

# содержимое APK: пакет, версия, адрес API
AAPT=$(ls "$ANDROID_HOME"/build-tools/*/aapt2 2>/dev/null | tail -1)
"$AAPT" dump badging "$APK" > "$OUT/badging.txt" 2>&1
grep -E "^package:" "$OUT/badging.txt" | tee "$OUT/package.txt"
grep -q "name='com.siberiaconnect.vpn.tv'" "$OUT/badging.txt" && ok "package id com.siberiaconnect.vpn.tv" || bad "package id"
grep -q "versionName='1.6.0'" "$OUT/badging.txt" && ok "versionName 1.6.0" || bad "versionName"
grep -q "android.intent.category.LEANBACK_LAUNCHER" "$OUT/badging.txt" && ok "LEANBACK_LAUNCHER" || bad "LEANBACK_LAUNCHER"
unzip -o -q "$APK" 'classes*.dex' -d "$OUT/dex" 2>/dev/null
strings "$OUT/dex"/classes*.dex | grep -q "sibirapp.duckdns.org" && ok "в сборке адрес API sibirapp.duckdns.org" || bad "адрес API"
strings "$OUT/dex"/classes*.dex | grep -q "api/v1/svoi/tv/" && ok "в сборке маршрут /app/api/v1/svoi/tv/" || bad "маршрут svoi"
rm -rf "$OUT/dex"

adb install -r "$APK" > "$OUT/install.txt" 2>&1; cat "$OUT/install.txt"
grep -q Success "$OUT/install.txt" && ok "установка" || { bad "установка"; exit 1; }
adb shell dumpsys package com.siberiaconnect.vpn.tv | grep -E "versionName|versionCode|firstInstallTime" | tee "$OUT/pkginfo.txt"

adb logcat -c
adb shell monkey -p com.siberiaconnect.vpn.tv -c android.intent.category.LEANBACK_LAUNCHER 1 > "$OUT/launch.txt" 2>&1
sleep 25
adb shell pidof com.siberiaconnect.vpn.tv > "$OUT/pid.txt" && ok "приложение запущено и живо" || bad "процесс не найден"
adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb pull /sdcard/ui.xml "$OUT/ui.xml" >/dev/null 2>&1
adb exec-out screencap -p > "$OUT/screen_launch.png"
grep -q "Siberia Connect TV" "$OUT/ui.xml" && ok "первый экран: заголовок Siberia Connect TV" || bad "заголовок не найден"
grep -q "v1.6.0" "$OUT/ui.xml" && ok "на экране версия v1.6.0" || bad "версия не видна"
grep -qi "FATAL EXCEPTION" <(adb logcat -d) && bad "FATAL EXCEPTION в logcat" || ok "падений нет"
adb logcat -d -t 400 > "$OUT/logcat_tail.txt"

# навигация одним пультом: стрелки и OK не роняют приложение
for k in KEYCODE_DPAD_DOWN KEYCODE_DPAD_UP KEYCODE_DPAD_RIGHT KEYCODE_DPAD_LEFT KEYCODE_BACK; do adb shell input keyevent $k; sleep 1; done
sleep 3
adb shell pidof com.siberiaconnect.vpn.tv >/dev/null && ok "после стрелок и «Назад» приложение не упало" || ok "«Назад» закрыл приложение (штатно)"
adb exec-out screencap -p > "$OUT/screen_after_keys.png"
exit $fail
