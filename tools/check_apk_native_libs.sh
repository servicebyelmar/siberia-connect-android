#!/bin/bash
# Проверка готовых APK: для каждой ЗАЯВЛЕННОЙ архитектуры (из имени файла *_<abi>.apk; у universal — все 4) обязаны быть
# libgojni.so, libhev-socks5-tunnel.so, libhevsockstun.so, libmmkv.so, libcamo.so (клиент CAMO). Любое отсутствие = код 1 (сборка должна остановиться).
# Использование: tools/check_apk_native_libs.sh <apk>...   (каталог тоже можно: все *.apk внутри)
fail=0; REQ="libgojni.so libhev-socks5-tunnel.so libhevsockstun.so libmmkv.so libcamo.so"
files=(); for a in "$@"; do if [ -d "$a" ]; then while IFS= read -r f; do files+=("$f"); done < <(find "$a" -name '*.apk' | sort); else files+=("$a"); fi; done
[ ${#files[@]} -gt 0 ] || { echo "нет APK"; exit 2; }
for f in "${files[@]}"; do
  n=$(basename "$f"); case "$n" in *_universal.apk) abis="armeabi-v7a arm64-v8a x86 x86_64";; *_armeabi-v7a.apk) abis=armeabi-v7a;; *_arm64-v8a.apk) abis=arm64-v8a;; *_x86_64.apk) abis=x86_64;; *_x86.apk) abis=x86;; *) echo "FAIL $n: архитектура не определена по имени"; fail=1; continue;; esac
  lst=$(unzip -l "$f" 2>/dev/null | awk '{print $4}'); miss=""
  for abi in $abis; do for lib in $REQ; do echo "$lst" | grep -qx "lib/$abi/$lib" || miss="$miss $abi/$lib"; done; done
  if [ -n "$miss" ]; then echo "FAIL $n: нет$miss"; fail=1; else echo "OK   $n: $abis × (5 библиотек)"; fi
done
exit $fail
