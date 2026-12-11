#!/usr/bin/env bash
set -eu
cd "$(dirname "$0")"
sdk="${SDK_DIR:-/tmp/barcode-sdk}"
bt="$sdk/android-15"
jar="$sdk/android-35/android.jar"
key="${SIGNING_KEY:?Set SIGNING_KEY to the path of your keystore}"
mkdir -p build/classes build/dex
"$bt/aapt2" compile --dir res -o build/resources.zip
"$bt/aapt2" link -I "$jar" --manifest AndroidManifest.xml -o build/base.apk build/resources.zip
java -jar "$sdk/ecj.jar" -nowarn -proc:none -source 8 -target 8 -cp "$jar:$sdk/zxing.jar" -d build/classes MainActivity.java BatchScan.java BatchPlan.java AngleScan.java
"$bt/d8" --release --min-api 24 --lib "$jar" --output build/dex $(find build/classes -name '*.class') "$sdk/zxing.jar"
cd build
zip -q -j base.apk dex/classes.dex
"$bt/zipalign" -f 4 base.apk aligned.apk
"$bt/apksigner" sign --ks "$key" --ks-pass "file:${SIGNING_PASS_FILE:?Set SIGNING_PASS_FILE}" --out Barcode-Bridge.apk aligned.apk
"$bt/apksigner" verify --verbose Barcode-Bridge.apk
