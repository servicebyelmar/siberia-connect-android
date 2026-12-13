#!/usr/bin/env bash
# Called with the same fresh HOME and SDK location before Gradle and inside the isolated namespace.
set -euo pipefail
[[ "$SC_RUNNER" == github-hosted && "$GITHUB_ACTIONS" == true && $(id -u) != 0 ]]
[[ -d "$HOME" && "$HOME" == "$(realpath "$HOME")" && "$HOME" == */sc-mobile-gate.????????/home ]]
[[ "$XDG_CONFIG_HOME" == "$HOME/.config" && "$ANDROID_USER_HOME" == "$HOME/.android" ]]
[[ "$ANDROID_EMULATOR_HOME" == "$ANDROID_USER_HOME" && "$ANDROID_AVD_HOME" == "$ANDROID_USER_HOME/avd" ]]
name=sc-mobile-isolated
avd="$ANDROID_AVD_HOME/$name.avd"
ini="$ANDROID_AVD_HOME/$name.ini"
if [[ "$1" == create ]]; then
    [[ ! -e "$ANDROID_AVD_HOME" && ! -L "$ANDROID_AVD_HOME" ]]
    mkdir -p "$ANDROID_AVD_HOME" "$XDG_CONFIG_HOME"
    [[ "$(realpath "$ANDROID_AVD_HOME")" == "$ANDROID_AVD_HOME" ]]
    avdmanager create avd -n "$name" -k 'system-images;android-34;default;x86_64' --device pixel_6 -p "$avd" <<< no
else
    [[ "$1" == verify ]]
fi
[[ -s "$ini" && -s "$avd/config.ini" && "$ini" == "$(realpath "$ini")" ]]
[[ "$avd/config.ini" == "$(realpath "$avd/config.ini")" ]]
[[ $(grep -c '^path=' "$ini") == 1 ]]
grep -Fxq "path=$avd" "$ini"
grep -Eq '^image[.]sysdir[.]1[[:space:]]*=[[:space:]]*system-images/android-34/default/x86_64/?[[:space:]]*$' "$avd/config.ini"
[[ "$("$ANDROID_HOME/emulator/emulator" -list-avds)" == "$name" ]]
echo "PASS fresh AVD: one API 34 x86_64 device at the expected temporary path."
