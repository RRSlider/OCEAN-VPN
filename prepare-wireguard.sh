#!/usr/bin/env bash
set -eu
mkdir -p lib
cd wire
CGO_ENABLED=0 GOOS=android GOARCH=arm64 go build -mod=readonly -trimpath -buildvcs=false -ldflags="-s -w -buildid=" -o ../lib/liboceanwg.so .
