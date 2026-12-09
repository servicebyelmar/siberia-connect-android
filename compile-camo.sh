#!/bin/bash
# Siberia Connect CAMO: builds the Go client in camo/ as a standalone executable per ABI,
# packaged as V2rayNG/app/libs/<abi>/libcamo.so (lib*.so so that the installer extracts it into
# nativeLibraryDir, like libhevsockstun.so; useLegacyPackaging = true keeps it on disk). The app runs it as a
# child process (core/CamoSidecar.kt): local SOCKS5 for the CAMO profile, see camo/main.go.
# Needs: Go (version from camo/go.mod) and $NDK_HOME (cgo + NDK clang: Go cannot link android/arm, 386, amd64
# without an external linker). Runs the Go unit tests first.
set -o errexit
set -o pipefail
set -o nounset
__dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
if [[ ! -d ${NDK_HOME:-} ]]; then
  echo "Android NDK: NDK_HOME not found. please set env \$NDK_HOME"
  exit 1
fi
API=24   # minSdk in V2rayNG/app/build.gradle.kts
TC="$NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin"
OUT="$__dir/V2rayNG/app/libs"

cd "$__dir/camo"
go test -count=1 ./...

build() {  # abi goarch goarm clang-target
  mkdir -p "$OUT/$1"
  GOOS=android GOARCH="$2" GOARM="$3" CGO_ENABLED=1 CC="$TC/$4$API-clang" \
    go build -trimpath -ldflags "-s -w -buildid=" -o "$OUT/$1/libcamo.so" .
  echo "libcamo.so $1: $(stat -c %s "$OUT/$1/libcamo.so") bytes"
}
build arm64-v8a   arm64 "" aarch64-linux-android
build armeabi-v7a arm   7  armv7a-linux-androideabi
build x86_64      amd64 "" x86_64-linux-android
build x86         386   "" i686-linux-android
