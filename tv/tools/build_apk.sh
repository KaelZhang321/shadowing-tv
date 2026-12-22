#!/bin/bash
# 鹦鹉跟读 TV 原生客户端构建链（零 Gradle）：
# aapt2 compile -> aapt2 link(含 assets) -> javac(core+android) -> d8 -> 追加 classes.dex -> zipalign -> apksigner
set -e
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SDK=/opt/homebrew/share/android-commandlinetools
BT="$SDK/build-tools/35.0.0"
AJAR="$SDK/platforms/android-35/android.jar"
APP="$ROOT/app"
BUILD="$ROOT/build/android"
cd "$ROOT"

if [ -d "$BUILD" ]; then mv "$BUILD" "/tmp/shadow_build_$(date +%s)_$$" 2>/dev/null || true; fi
mkdir -p "$BUILD/compiled" "$BUILD/gen" "$BUILD/classes" "$BUILD/dex" "$ROOT/dist"

echo "[1/7] aapt2 compile 资源"
"$BT/aapt2" compile --dir "$APP/res" -o "$BUILD/compiled/"

echo "[2/7] aapt2 link 生成资源包（含 assets/anki_deck.json）与 R.java"
"$BT/aapt2" link -o "$BUILD/base.apk" -I "$AJAR" \
  --manifest "$APP/AndroidManifest.xml" -A "$APP/assets" \
  -R "$BUILD/compiled/"*.flat \
  --java "$BUILD/gen" --min-sdk-version 21 --target-sdk-version 35 \
  --version-code 5 --version-name 1.4.0

echo "[3/7] javac 编译 core + android（--source/--target 8，android.jar 为 bootclasspath）"
javac -encoding UTF-8 -source 8 -target 8 -Xlint:none -bootclasspath "$AJAR" -cp "$AJAR" \
  -d "$BUILD/classes" \
  $(find "$APP/src/core" "$APP/src/android" -name '*.java') \
  $(find "$BUILD/gen" -name 'R.java')

echo "[4/7] d8 生成 classes.dex（min-api 21）"
"$BT/d8" --lib "$AJAR" --min-api 21 --output "$BUILD/dex" $(find "$BUILD/classes" -name '*.class')

echo "[5/7] 打包 dex 到 APK"
python3 - "$BUILD" <<'PY'
import sys, zipfile, shutil
b = sys.argv[1]
shutil.copy(b + '/base.apk', b + '/unsigned.apk')
with zipfile.ZipFile(b + '/unsigned.apk', 'a', zipfile.ZIP_DEFLATED) as z:
    z.write(b + '/dex/classes.dex', 'classes.dex')
print('  classes.dex 已加入 unsigned.apk')
PY

echo "[6/7] zipalign"
"$BT/zipalign" -f 4 "$BUILD/unsigned.apk" "$BUILD/aligned.apk"

echo "[7/7] 签名（自签名 keystore，口令 fubao2026）"
if [ ! -f "$ROOT/shadow.jks" ]; then
  keytool -genkeypair -keystore "$ROOT/shadow.jks" -alias shadow -keyalg RSA -keysize 2048 \
    -validity 10000 -storepass fubao2026 -keypass fubao2026 \
    -dname "CN=Parrot Shadowing TV, OU=Home, O=Fubao, C=CN" >/dev/null 2>&1
  echo "  已生成自签名密钥 shadow.jks"
fi
"$BT/apksigner" sign --ks "$ROOT/shadow.jks" --ks-pass pass:fubao2026 --key-pass pass:fubao2026 \
  --out "$ROOT/dist/shadowing-tv.apk" "$BUILD/aligned.apk"
"$BT/apksigner" verify "$ROOT/dist/shadowing-tv.apk"
echo "完成: $ROOT/dist/shadowing-tv.apk ($(du -h "$ROOT/dist/shadowing-tv.apk" | cut -f1))"
