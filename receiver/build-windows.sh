#!/usr/bin/env bash
set -eu
cd "$(dirname "$0")"
output="${1:-BarcodeBridge.exe}"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"; rm -f icon_windows_amd64.syso' EXIT
GOBIN="$tmp" go install github.com/akavel/rsrc@v0.10.2
"$tmp/rsrc" -arch amd64 -ico assets/BarcodeBridge.ico -o icon_windows_amd64.syso
GOOS=windows GOARCH=amd64 CGO_ENABLED=0 go build -buildvcs=false -trimpath -ldflags='-s -w' -o "$output" .
