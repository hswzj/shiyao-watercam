#!/bin/bash
# 本机构建脚本：与原始 build.sh 流程一致，仅调整 SDK 路径与 build-tools/platform 版本
set -e

# JDK：优先用当前 JAVA_HOME（CI 里由 setup-java 提供），否则回退到本机 JDK 11
if [ ! -x "${JAVA_HOME:-}/bin/javac" ]; then
  export JAVA_HOME=$HOME/jdk-11.0.24+8
fi
export PATH=$JAVA_HOME/bin:$PATH

# SDK：优先用环境变量，便于 CI 与本地共用同一脚本
SDK=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/android-sdk}}
BT=${BUILD_TOOLS_DIR:-$SDK/build-tools/34.0.0}
PLATFORM_DIR=${PLATFORM_DIR:-$SDK/platforms/android-34}
ANDROID_JAR=$PLATFORM_DIR/android.jar
SRC=$(cd "$(dirname "$0")" && pwd)
OUT=$SRC/build
APK_OUT=${1:-$SRC/世耀工程相机-v12.2.apk}
# 输出路径统一转成绝对路径：脚本中途会 cd 到 build/ 目录
case "$APK_OUT" in
  /*) ;;
  *) APK_OUT="$SRC/$APK_OUT" ;;
esac

# 签名：密钥缺失时输出未签名包（CI 未配置 secrets 时走这条）
KS=${KS_PATH:-$SRC/wmkey.jks}
KS_PASS=${KS_PASS:-wmcam123}
KEY_PASS=${KEY_PASS:-$KS_PASS}
KEY_ALIAS=${KEY_ALIAS:-wmcam}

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
  --target-sdk-version 34 \
  --version-code 122 \
  --version-name 12.2 \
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
if [ -f "$KS" ]; then
  "$BT/apksigner" sign \
    --ks "$KS" --ks-pass pass:"$KS_PASS" --key-pass pass:"$KEY_PASS" \
    --ks-key-alias "$KEY_ALIAS" \
    --out "$APK_OUT" "$OUT/aligned.apk"
  "$BT/apksigner" verify --print-certs "$APK_OUT" | head -5
else
  cp "$OUT/aligned.apk" "$APK_OUT"
  echo "未找到签名密钥 $KS，输出未签名 APK（只能用于校验产物，不能安装）"
fi
ls -lh "$APK_OUT"
echo "构建完成: $APK_OUT"
