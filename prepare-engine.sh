#!/usr/bin/env bash
set -eu
mkdir -p lib
apk=$(mktemp)
trap 'rm -f "$apk"' EXIT
curl -fLsS --retry 3 https://github.com/schwabe/ics-openvpn/releases/download/v0.7.69/ics-openvpn-0.7.69.apk -o "$apk"
echo "883b90c4640c94ed3fc1fb6e078341d85276fb66cecb277cb8cd4c3ba4426efb  $apk" | sha256sum -c -
unzip -jo "$apk" lib/arm64-v8a/libopenvpn.so lib/arm64-v8a/libovpnexec.so -d lib
sha256sum -c engine.sha256
