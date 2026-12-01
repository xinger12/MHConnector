#!/bin/bash
# MHConnector LSPosed 模块构建脚本（无 Gradle）
set -u
BASE=/root/mhconnector
SDK=/usr/lib/android-sdk
BT=$SDK/build-tools/29.0.3
ANDROID_JAR=$SDK/platforms/android-23/android.jar
API_JAR=$BASE/libs/api-82.jar
BUILD=$BASE/build
OUT=$BASE/out
rm -rf "$BUILD" "$OUT"
mkdir -p "$BUILD/compiled" "$BUILD/gen" "$BUILD/classes" "$BUILD/dex" "$OUT" "$BUILD/apk"

echo "=== [1/6] aapt2 compile ==="
"$BT/aapt2" compile --dir "$BASE/res" -o "$BUILD/compiled/res.zip" || exit 1

echo "=== [2/6] aapt2 link ==="
"$BT/aapt2" link \
  -o "$BUILD/apk/base.apk" \
  -I "$ANDROID_JAR" \
  --manifest "$BASE/AndroidManifest.xml" \
  --java "$BUILD/gen" \
  -R "$BUILD/compiled/res.zip" \
  --min-sdk-version 21 \
  --target-sdk-version 26 \
  --version-code 1 \
  --version-name 1.0.0 \
  --auto-add-overlay || exit 1

echo "=== [3/6] javac ==="
find "$BASE/src" "$BUILD/gen" -name '*.java' > "$BUILD/sources.txt"
javac -source 8 -target 8 -nowarn -encoding UTF-8 \
  -bootclasspath "$ANDROID_JAR" \
  -classpath "$API_JAR" \
  -d "$BUILD/classes" \
  @"$BUILD/sources.txt" 2>&1 | grep -v 'bootstrap class path' || true
test -f "$BUILD/classes/com/operit/mhconnector/MainHook.class" || { echo "javac 失败，无 MainHook.class"; exit 1; }

echo "=== [4/6] d8 ==="
java -cp "$BASE/libs/r8.jar" com.android.tools.r8.D8 \
  --min-api 21 --release \
  --lib "$ANDROID_JAR" \
  --output "$BUILD/dex" \
  $(find "$BUILD/classes" -name '*.class') || exit 1

echo "=== [5/6] 打包并插入 assets ==="
cp "$BUILD/apk/base.apk" "$BUILD/apk/unsigned.apk"
(cd "$BUILD/dex" && zip -q -X -u "$BUILD/apk/unsigned.apk" classes.dex)
(cd "$BASE" && zip -q -X -u "$BUILD/apk/unsigned.apk" assets/xposed_init)
"$BT/zipalign" -f -p 4 "$BUILD/apk/unsigned.apk" "$BUILD/apk/aligned.apk" || exit 1

echo "=== [6/6] 签名 ==="
if [ ! -f "$BASE/debug.keystore" ]; then
  keytool -genkeypair -v -keystore "$BASE/debug.keystore" \
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass android -keypass android \
    -dname "CN=Android Debug,O=Android,C=US" || exit 1
fi
"$BT/apksigner" sign \
  --ks "$BASE/debug.keystore" \
  --ks-pass pass:android \
  --key-pass pass:android \
  --ks-key-alias androiddebugkey \
  --min-sdk-version 21 \
  --out "$OUT/MHConnector-1.2.2.apk" \
  "$BUILD/apk/aligned.apk" || exit 1

"$BT/apksigner" verify --print-certs "$OUT/MHConnector-1.2.2.apk" | head -3
echo "=== OK -> $OUT/MHConnector-1.2.2.apk ==="
ls -la "$OUT/"