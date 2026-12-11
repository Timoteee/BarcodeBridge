#!/usr/bin/env bash
set -eu
sdk="${SDK_DIR:-/tmp/barcode-sdk}"
mkdir -p "$sdk"
cd "$sdk"
fetch() {
  curl --fail --location --silent --show-error --retry 2 "$2" -o "$1"
  echo "$3  $1" | sha256sum -c -
}
fetch platform-35_r02.zip https://dl.google.com/android/repository/platform-35_r02.zip 0988cacad01b38a18a47bac14a0695f246bc76c1b06c0eeb8eb0dc825ab0c8e0
fetch build-tools_r35_linux.zip https://dl.google.com/android/repository/build-tools_r35_linux.zip bd3a4966912eb8b30ed0d00b0cda6b6543b949d5ffe00bea54c04c81e1561d88
fetch ecj.jar https://repo.maven.apache.org/maven2/org/eclipse/jdt/ecj/3.39.0/ecj-3.39.0.jar 01f5a92ac19bb2b3bf85e295a68f2c73c264369109158b566ce9b490af982948
fetch zxing.jar https://repo.maven.apache.org/maven2/com/google/zxing/core/3.5.3/core-3.5.3.jar 8d8064c1636fdaef7189dd9055c7d59950a8940a12f2293956446ec3c109fd82
unzip -oq platform-35_r02.zip
unzip -oq build-tools_r35_linux.zip
