#!/bin/bash
# 本机构建脚本：与原始 build.sh 流程一致，仅调整 SDK 路径与 build-tools/platform 版本
set -e

export JAVA_HOME=$HOME/jdk-11.0.24+8
export PATH=$JAVA_HOME/bin:$PATH
SDK=$HOME/android-sdk
BT=$SDK/build-tools/33.0.2
ANDROID_JAR=$SDK/platforms/android-33/android.jar
SRC=$(cd "$(dirname "$0")" && pwd)
OUT=$SRC/build
APK_OUT=${1:-$SRC/世耀工程相机-v10.7.apk}

rm -rf "$OUT"
mkdir -p "$OUT/compiled" "$OUT/gen" "$OUT/classes" "$OUT/dex"

echo "[1/6] 编译资源"
"$BT/aapt2" compile --dir "$SRC/res" -o "$OUT/compiled/res.zip"

echo "[2/6] 链接资源与清单"
"$BT/aapt2" link \
  -o "$OUT/base.apk" \
  -I "$ANDROID_JAR" \
  --manifest "$SRC/AndroidManifest.xml" \
  --java "$OUT/gen" \
  --min-sdk-version 24 \
  --target-sdk-version 33 \
  --version-code 71 \
  --version-name 10.7 \
  "$OUT/compiled/res.zip"

echo "[3/6] 编译 Java"
find "$SRC/java" "$OUT/gen" -name "*.java" > "$OUT/sources.txt"
javac -encoding UTF-8 -source 8 -target 8 -nowarn \
  -bootclasspath "$ANDROID_JAR" \
  -classpath "$ANDROID_JAR" \
  -d "$OUT/classes" \
  @"$OUT/sources.txt"

echo "[4/6] 转 dex"
find "$OUT/classes" -name "*.class" > "$OUT/classes.txt"
"$BT/d8" --lib "$ANDROID_JAR" --min-api 24 --output "$OUT/dex" \
  $(cat "$OUT/classes.txt")

echo "[5/6] 打包"
cd "$OUT/dex" && zip -q "$OUT/base.apk" classes.dex && cd "$OUT"
"$BT/zipalign" -f -p 4 "$OUT/base.apk" "$OUT/aligned.apk"

echo "[6/6] 签名"
"$BT/apksigner" sign \
  --ks "$SRC/wmkey.jks" --ks-pass pass:wmcam123 --key-pass pass:wmcam123 \
  --ks-key-alias wmcam \
  --out "$APK_OUT" "$OUT/aligned.apk"

"$BT/apksigner" verify --print-certs "$APK_OUT" | head -5
ls -lh "$APK_OUT"
echo "构建完成: $APK_OUT"