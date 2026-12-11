#!/usr/bin/env bash
set -eu
cd "$(dirname "$0")"
sdk="${SDK_DIR:-/tmp/barcode-sdk}"
out="$(mktemp -d)"
trap 'rm -rf "$out"' EXIT
java -jar "$sdk/ecj.jar" -nowarn -proc:none -cp "$sdk/zxing.jar" -d "$out" BatchScan.java BatchPlan.java AngleScan.java BatchCheck.java DecodeCheck.java
java -cp "$sdk/zxing.jar:$out" DecodeCheck
java -cp "$sdk/zxing.jar:$out" app.barcodebridge.local.BatchCheck
