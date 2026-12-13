#!/usr/bin/env bash
# Execute ONLY on a fresh hosted QA runner with normal checked-out dependencies already built.
# This is not a release workflow. The calling workflow must have read-only checkout,
# no cache, no secrets, never upload any APK/key/log and pin both source and QA code.
set -euo pipefail
umask 077
[[ "$SC_RUNNER" == github-hosted && "$GITHUB_ACTIONS" == true && $(id -u) != 0 ]]
src=$(realpath "$1")
qa=$(cd "$(dirname "$0")" && pwd)
[[ -c /dev/kvm && -d "$RUNNER_TEMP" ]]
[[ "$(git -C "$src" rev-parse HEAD)" == 9706e8fd843211db7c12b7523631e07ed669af59 ]]
[[ "$(git -C "$src" rev-parse 'HEAD^{tree}')" == 5bb0d749d80badd7e882c982152ad44729de979d ]]
base=$(mktemp -d "$RUNNER_TEMP/sc-mobile-gate.XXXXXXXX")
folder="$base/run"
mkdir "$base/home"
sdkmanager --install 'emulator' 'system-images;android-34;default;x86_64' --channel=0 </dev/null
(
    export HOME="$base/home"
    export JAVA_TOOL_OPTIONS="-Duser.home=$HOME"
    export XDG_CONFIG_HOME="$HOME/.config"
    export ANDROID_USER_HOME="$HOME/.android" ANDROID_EMULATOR_HOME="$HOME/.android" ANDROID_AVD_HOME="$HOME/.android/avd"
    bash "$qa/avd.sh" create
)
python3 -B "$qa/stage.py" "$src" "$folder"
cd "$folder"
sdk="$ANDROID_HOME/build-tools/37.0.0"
jar="$ANDROID_HOME/platforms/android-37.0/android.jar"
test -f "$jar"
cp -r "$src/V2rayNG/app/libs" V2rayNG/app/
echo '2efdf731b1ed624eb1cb0d5a4d0aa95c0672e89f9702226d1ba2dc90308630b6  V2rayNG/app/libs/libv2ray.aar' | sha256sum --check
(
    cd V2rayNG
    printf 'sdk.dir=%s\n' "$ANDROID_HOME" > local.properties
    bash gradlew --no-daemon :app:lintVitalPlaystoreMobileRelease :app:assemblePlaystoreMobileDebug -PABI_FILTERS=x86_64 \
        -PscNetRules=false -PscE2eNet=false -PscE2eHooks=false
)
shopt -s globstar nullglob
apks=(V2rayNG/app/build/outputs/apk/**/debug/SiberiaConnect_*_x86_64.apk)
[[ "${#apks[@]}" -eq 1 ]]
cp "${apks[0]}" mobile-input.apk
echo "2defad215d7ff52968a409cde528cdaef7918b115e276b8e3378ca7a178e4180  $sdk/lib/apksigner.jar" | sha256sum --check
mkdir classes observer cert-classes
javac -proc:none --release 8 -cp "$sdk/lib/apksigner.jar" -d cert-classes "$qa/CertProof.java"
javac --release 8 -cp "$jar" -d classes "$qa/Probe.java"
"$sdk/d8" --min-api 34 --lib "$jar" --output observer classes/org/example/scqatun/observer/Probe.class
"$sdk/aapt2" link -I "$jar" --manifest "$qa/AndroidManifest.xml" -o probe-input.apk
(cd observer && zip -q -0 ../probe-input.apk classes.dex)
for name in mobile probe; do
    if "$sdk/apksigner" verify "$name-input.apk" > "$base/$name-preflight.log" 2>&1; then
        echo 'Unexpectedly signed input. Refusing to proceed.'
        exit 1
    fi
    grep -Fq 'DOES NOT VERIFY' "$base/$name-preflight.log"
    "$sdk/zipalign" -f -P 16 4 "$name-input.apk" "$name-aligned.apk"
    keytool -genkeypair -alias androiddebugkey -keystore "$base/$name-debug.jks" -storetype JKS \
        -storepass android -keypass android -dname "CN=Android Debug,O=Android,C=US" \
        -keyalg RSA -keysize 2048 -validity 2 >/dev/null 2>&1
    keytool -exportcert -alias androiddebugkey -keystore "$base/$name-debug.jks" \
        -storepass android -file "$name.der" >/dev/null 2>&1
    "$sdk/apksigner" sign --ks "$base/$name-debug.jks" --ks-pass pass:android --key-pass pass:android \
        --out "$name.apk" "$name-aligned.apk"
done
python3 -B "$qa/inspect_apks.py" "$folder"
sha256sum mobile.apk probe.apk > checked-apks.sha256
sudo -n chgrp "$(id -gn)" /dev/kvm
sudo -n chmod 0660 /dev/kvm
# No network changes to the host. Only loopback is raised in this private, otherwise empty namespace.
sudo -n unshare --net -- /bin/bash -euc '
    ip link set dev lo up
    exec setpriv --reuid "$1" --regid "$2" --clear-groups --no-new-privs \
        env -i HOME="$3" USER="$4" LOGNAME="$4" LANG=C.UTF-8 ANDROID_HOME="$5" ANDROID_SDK_ROOT="$5" \
        XDG_CONFIG_HOME="$3/.config" ANDROID_USER_HOME="$3/.android" ANDROID_EMULATOR_HOME="$3/.android" \
        ANDROID_AVD_HOME="$3/.android/avd" PATH="$5/platform-tools:$5/emulator:/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin" \
        SC_HOST_NS="$6" SC_RUNNER="$7" GITHUB_ACTIONS="$8" ANDROID_SERIAL=emulator-5554 \
        /bin/bash "$9/isolated.sh" "$9" "${10}"
' run "$(id -u)" "$(id -g)" "$base/home" "$USER" "$ANDROID_HOME" "$(readlink /proc/self/ns/net)" \
    "$SC_RUNNER" "$GITHUB_ACTIONS" "$qa" "$folder"
