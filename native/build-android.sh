#!/bin/sh
set -eu
cd "$(dirname "$0")"
ndk=$1
output=$2
export GOWORK=off
command -v go >/dev/null || { echo "Go 1.27+ is required on PATH" >&2; exit 1; }
for prebuilt in "$ndk"/toolchains/llvm/prebuilt/*; do
    test -d "$prebuilt/bin" && break
done
test -d "$prebuilt/bin" || { echo "Missing Android NDK toolchain in $ndk" >&2; exit 1; }
for abi in arm64-v8a armeabi-v7a x86_64 x86; do
    case $abi in
        arm64-v8a) arch=arm64; compiler=aarch64-linux-android ;;
        armeabi-v7a) arch=arm; compiler=armv7a-linux-androideabi ;;
        x86_64) arch=amd64; compiler=x86_64-linux-android ;;
        x86) arch=386; compiler=i686-linux-android ;;
    esac
    mkdir -p "$output/$abi"
    CGO_ENABLED=1 CC="$prebuilt/bin/${compiler}26-clang" GOOS=android GOARCH=$arch \
        go build -mod=readonly -buildvcs=false -trimpath -ldflags="-s -w -extldflags=-Wl,-z,max-page-size=16384" -o "$output/$abi/libconeproxy.so" ./cmd/phoneproxy
done
