#!/usr/bin/env bash
# ZLibClone 构建脚本：aapt2 -> javac -> d8 -> zip -> zipalign -> apksigner
# 用法: bash tools/build.sh
# 可选环境变量覆盖: ANDROID_HOME / AAPT2_BIN / D8_BIN / ZIPALIGN_BIN / APKSIGNER_BIN / VERSION_CODE / VERSION_NAME / KEYSTORE_PATH / KEYSTORE_PASS / KEY_PASS / KEY_ALIAS
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SDK="${ANDROID_HOME:-/opt/android-sdk}"
BT="$SDK/build-tools/33.0.2"
D8="${D8_BIN:-$BT/d8}"
AAPT2="${AAPT2_BIN:-/usr/bin/aapt2}"
ZIPALIGN="${ZIPALIGN_BIN:-/usr/bin/zipalign}"
APKSIGNER="${APKSIGNER_BIN:-/usr/bin/apksigner}"
PLATFORM="$SDK/platforms/android-33/android.jar"
APP="$ROOT/app/src/main"
OUT="$ROOT/build"
APK_NAME="ZLibClone.apk"
VERSION_CODE="${VERSION_CODE:-11}"
VERSION_NAME="${VERSION_NAME:-1.4.0}"
KS="${KEYSTORE_PATH:-$ROOT/tools/zlibclone.jks}"
KS_PASS="${KEYSTORE_PASS:-zlibclone}"
K_PASS="${KEY_PASS:-$KS_PASS}"
K_ALIAS="${KEY_ALIAS:-zlibclone}"

for f in "$AAPT2" "$D8" "$ZIPALIGN" "$APKSIGNER" "$PLATFORM"; do
  [ -e "$f" ] || { echo "缺少构建工具: $f"; exit 1; }
done

rm -rf "$OUT"
mkdir -p "$OUT/res" "$OUT/gen" "$OUT/classes" "$OUT/dex"

echo "[1/6] aapt2 compile"
"$AAPT2" compile --dir "$APP/res" -o "$OUT/res.zip"

echo "[2/6] aapt2 link"
"$AAPT2" link \
  -o "$OUT/base.apk" \
  -I "$PLATFORM" \
  --manifest "$APP/AndroidManifest.xml" \
  -R "$OUT/res.zip" \
  --java "$OUT/gen" \
  --min-sdk-version 21 --target-sdk-version 33 \
  --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
  --auto-add-overlay

echo "[3/6] javac"
find "$APP/java" "$OUT/gen" -name '*.java' | sort > "$OUT/sources.txt"
if ! javac -source 8 -target 8 -encoding UTF-8 \
  -bootclasspath "$PLATFORM" -classpath "$PLATFORM" \
  -d "$OUT/classes" @"$OUT/sources.txt" 2> "$OUT/javac.log"; then
  echo "javac 失败："; tail -60 "$OUT/javac.log"; exit 1
fi
grep -v "bootstrap class path" "$OUT/javac.log" || true

echo "[4/6] d8 dex"
find "$OUT/classes" -name '*.class' | sort > "$OUT/classes.txt"
"$D8" --lib "$PLATFORM" --min-api 21 --output "$OUT/dex" @"$OUT/classes.txt"

echo "[5/6] package"
cp "$OUT/base.apk" "$OUT/unsigned.apk"
( cd "$OUT" && zip -q -0 -j unsigned.apk dex/classes*.dex )
"$ZIPALIGN" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

echo "[6/6] sign"
if [ ! -f "$KS" ]; then
  keytool -genkeypair -v -keystore "$KS" -alias "$K_ALIAS" \
    -keyalg RSA -keysize 2048 -validity 10950 \
    -storepass "$KS_PASS" -keypass "$K_PASS" \
    -dname "CN=ZLibClone, OU=Clone, O=ZLibClone, L=CN, C=CN" >/dev/null 2>&1
fi
"$APKSIGNER" sign --ks "$KS" --ks-key-alias "$K_ALIAS" \
  --ks-pass "pass:$KS_PASS" --key-pass "pass:$K_PASS" \
  --out "$OUT/$APK_NAME" "$OUT/aligned.apk"
"$APKSIGNER" verify --verbose "$OUT/$APK_NAME" | head -8

echo "OK -> $OUT/$APK_NAME  ($(stat -c%s "$OUT/$APK_NAME") bytes)"
