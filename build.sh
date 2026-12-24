#!/bin/bash
set -e

# JDK：优先使用环境变量 JAVA_HOME，保证 javac/keytool 可用
# Windows/MSYS 下 JAVA_HOME 可能是 D:/... 形式（含冒号），需转成 POSIX 路径再放进 PATH
if [ -n "${JAVA_HOME:-}" ]; then
  JH=$JAVA_HOME
  if command -v cygpath >/dev/null 2>&1; then
    JH=$(cygpath -u "$JAVA_HOME")
  fi
  if [ -x "$JH/bin/javac" ] || [ -x "$JH/bin/javac.exe" ]; then
    export PATH="$JH/bin:$PATH"
  fi
fi

# 安卓 SDK 路径：优先环境变量，其次本机默认目录，最后兼容云端沙箱
SDK=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
if [ -z "$SDK" ]; then
  if [ -d /root/android-sdk ]; then
    SDK=/root/android-sdk
  else
    SDK="$HOME/Android/Sdk"
  fi
fi
BT=$SDK/build-tools/34.0.0
ANDROID_JAR=$SDK/platforms/android-34/android.jar
SRC=$(cd "$(dirname "$0")" && pwd)
OUT=$SRC/build
APK_OUT=${1:-$SRC/水印相机_v12.1.apk}

# Windows Git Bash 下的原生 javac 不认 /d/... 路径，统一转成 Windows 路径
if command -v cygpath >/dev/null 2>&1; then
  WIN_JAR=$(cygpath -w "$ANDROID_JAR")
  WIN_OUT=$(cygpath -w "$OUT/classes")
  WIN_APK_OUT=$(cygpath -w "$APK_OUT")
  WIN_KEY=$(cygpath -w "$SRC/wmkey.jks")
  D8="$BT/d8.bat"
  APKSIGNER="$BT/apksigner.bat"
  ZIPALIGN="$BT/zipalign.exe"
  AAPT2="$BT/aapt2.exe"
else
  WIN_JAR=$ANDROID_JAR
  WIN_OUT=$OUT/classes
  WIN_APK_OUT=$APK_OUT
  WIN_KEY=$SRC/wmkey.jks
  D8="$BT/d8"
  APKSIGNER="$BT/apksigner"
  ZIPALIGN="$BT/zipalign"
  AAPT2="$BT/aapt2"
fi

rm -rf "$OUT"
mkdir -p "$OUT/compiled" "$OUT/gen" "$OUT/classes" "$OUT/dex"

echo "[1/6] 编译资源"
"$AAPT2" compile --dir "$SRC/res" -o "$OUT/compiled/res.zip"

echo "[2/6] 链接资源与清单"
"$AAPT2" link \
  -o "$OUT/base.apk" \
  -I "$ANDROID_JAR" \
  --manifest "$SRC/AndroidManifest.xml" \
  --java "$OUT/gen" \
  --min-sdk-version 24 \
  --target-sdk-version 34 \
  --version-code 121 \
  --version-name 12.1 \
  "$OUT/compiled/res.zip"

echo "[3/6] 编译 Java"
find "$SRC/java" "$OUT/gen" -name "*.java" | while IFS= read -r f; do
  if command -v cygpath >/dev/null 2>&1; then cygpath -w "$f"; else echo "$f"; fi
done > "$OUT/sources.txt"
javac -encoding UTF-8 -source 8 -target 8 -nowarn \
  -bootclasspath "$WIN_JAR" \
  -classpath "$WIN_JAR" \
  -d "$WIN_OUT" \
  @"$OUT/sources.txt"

echo "[4/6] 转 dex"
find "$OUT/classes" -name "*.class" | while IFS= read -r f; do
  if command -v cygpath >/dev/null 2>&1; then cygpath -w "$f"; else echo "$f"; fi
done > "$OUT/classes.txt"
"$D8" --lib "$WIN_JAR" --min-api 24 --output "$WIN_OUT/../dex" \
  $(cat "$OUT/classes.txt")

echo "[5/6] 打包"
if command -v zip >/dev/null 2>&1; then
  (cd "$OUT/dex" && zip -q "$OUT/base.apk" classes.dex)
else
  python -c "import sys,zipfile; z=zipfile.ZipFile(sys.argv[1],'a',zipfile.ZIP_DEFLATED); z.write(sys.argv[2],'classes.dex'); z.close()" "$OUT/base.apk" "$OUT/dex/classes.dex"
fi
"$ZIPALIGN" -f -p 4 "$OUT/base.apk" "$OUT/aligned.apk"

echo "[6/6] 签名"
if [ ! -f "$SRC/wmkey.jks" ]; then
  keytool -genkeypair -v -keystore "$SRC/wmkey.jks" -alias wmcam \
    -keyalg RSA -keysize 2048 -validity 10950 \
    -storepass wmcam123 -keypass wmcam123 \
    -dname "CN=Watermark Camera, OU=Boss, O=Store, L=Jizhou, ST=Hebei, C=CN" >/dev/null 2>&1
fi
"$APKSIGNER" sign \
  --ks "$WIN_KEY" --ks-pass pass:wmcam123 --key-pass pass:wmcam123 \
  --ks-key-alias wmcam \
  --out "$WIN_APK_OUT" "$OUT/aligned.apk"

"$APKSIGNER" verify --print-certs "$WIN_APK_OUT" | head -5
ls -lh "$APK_OUT"
echo "构建完成: $APK_OUT"
