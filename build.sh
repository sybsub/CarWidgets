#!/bin/bash
# 用 Android SDK 工具链直接构建（无 Gradle），依次：
# aapt2 compile -> aapt2 link(+R.java) -> javac -> d8 -> 打包 dex -> zipalign -> apksigner
#
# 环境要求（任选其一）：
#   1) 设置 ANDROID_SDK_ROOT（或 ANDROID_HOME）指向 Android SDK，并让 java/javac 在 PATH 中；
#   2) 不设置环境变量时，自动探测常见安装路径（Windows + MSYS / Linux / macOS）。
set -e

ROOT="$(cd "$(dirname "$0")" && pwd)"

# Windows(MSYS) 下工具带 .exe/.bat，Linux/macOS 无后缀；统一解析
tool() {
  if [ -x "$1" ]; then echo "$1"
  elif [ -x "$1.exe" ]; then echo "$1.exe"
  elif [ -f "$1.bat" ]; then echo "$1.bat"
  else echo "$1"; fi
}

# ---------- 探测 Android SDK ----------
if [ -n "$ANDROID_SDK_ROOT" ]; then
  SDK="$ANDROID_SDK_ROOT"
elif [ -n "$ANDROID_HOME" ]; then
  SDK="$ANDROID_HOME"
else
  for c in \
    "$HOME/AppData/Local/Android/Sdk" \
    "$HOME/Android/Sdk" \
    "$HOME/Android/sdk" \
    "/opt/android-sdk" \
    "/usr/local/lib/android/sdk"; do
    [ -d "$c" ] && { SDK="$c"; break; }
  done
fi
if [ -z "$SDK" ] || [ ! -d "$SDK" ]; then
  echo "错误：找不到 Android SDK，请设置 ANDROID_SDK_ROOT 环境变量" >&2
  exit 1
fi
SDK="$(cd "$SDK" && pwd)"

# ---------- 探测 build-tools（取最高版本） ----------
BT_BASE="$SDK/build-tools"
if [ ! -d "$BT_BASE" ]; then
  echo "错误：SDK 下没有 build-tools 目录：$BT_BASE" >&2
  exit 1
fi
# 优先用带完整工具链的 35.0.0（原项目验证版本），否则取含 d8 的最高版本
if [ -d "$BT_BASE/35.0.0" ] && [ -f "$BT_BASE/35.0.0/d8" -o -f "$BT_BASE/35.0.0/d8.bat" ]; then
  BT="$BT_BASE/35.0.0"
else
  BT="$(find "$BT_BASE" -mindepth 1 -maxdepth 1 -type d | while read -r d; do
          [ -f "$d/d8" -o -f "$d/d8.bat" ] && echo "$d"
        done | sort -V | tail -1)"
fi
if [ -z "$BT" ]; then
  echo "错误：build-tools 里找不到 d8" >&2
  exit 1
fi
BT="$(cd "$BT" && pwd)"

# ---------- 探测 android.jar（优先 API 22，否则取最高） ----------
PLATFORM="$SDK/platforms/android-22/android.jar"
if [ ! -f "$PLATFORM" ]; then
  HIGHEST="$(find "$SDK/platforms" -mindepth 1 -maxdepth 1 -type d 2>/dev/null | sort -V | tail -1)"
  PLATFORM="$HIGHEST/android.jar"
fi
if [ ! -f "$PLATFORM" ]; then
  echo "错误：找不到 android.jar，请安装至少一个 Android platform" >&2
  exit 1
fi

# ---------- 探测 JDK ----------
JDK=""
if [ -n "$JAVA_HOME" ] && { [ -x "$JAVA_HOME/bin/javac" ] || [ -f "$JAVA_HOME/bin/javac.exe" ]; }; then
  JDK="$JAVA_HOME/bin"
else
  JAVAC_PATH="$(command -v javac || true)"
  if [ -n "$JAVAC_PATH" ]; then
    JDK="$(dirname "$JAVAC_PATH")"
    JAVA_HOME="$(cd "$JDK/.." && pwd)"
  else
    for c in "$HOME"/.jdks/jdk*/bin "$HOME"/.jdks/*/bin; do
      { [ -f "$c/javac.exe" ] || [ -x "$c/javac" ]; } && { JDK="$c"; JAVA_HOME="$(cd "$c/.." && pwd)"; break; }
    done
  fi
fi
if [ -z "$JDK" ]; then
  echo "错误：找不到 JDK，请设置 JAVA_HOME 或把 javac 加入 PATH" >&2
  exit 1
fi
export JAVA_HOME
export PATH="$JDK:$PATH"

OUT="$ROOT/build"
WORK="$OUT/work"
rm -rf "$OUT"
mkdir -p "$WORK/classes" "$WORK/dex" "$WORK/java" "$WORK/res"

AAPT2="$(tool "$BT/aapt2")"
D8="$(tool "$BT/d8")"
ZIPALIGN="$(tool "$BT/zipalign")"
APKSIGNER="$(tool "$BT/apksigner")"
JAVAC="$(tool "$JDK/javac")"
KEYTOOL="$(tool "$JDK/keytool")"

echo "SDK=$SDK"
echo "build-tools=$(basename "$BT")"
echo "android.jar=$PLATFORM"
echo "JAVA_HOME=$JAVA_HOME"

echo "[1/7] aapt2 compile resources"
"$AAPT2" compile --dir "$ROOT/src/main/res" -o "$WORK/compiled.flata"

echo "[2/7] aapt2 link (manifest + R.java)"
"$AAPT2" link \
  -o "$WORK/base.apk" \
  -I "$PLATFORM" \
  --manifest "$ROOT/AndroidManifest.xml" \
  --java "$WORK/java" \
  --min-sdk-version 22 \
  --target-sdk-version 22 \
  "$WORK/compiled.flata"

echo "[3/7] javac"
if command -v cygpath >/dev/null 2>&1; then
  find "$ROOT/src/main/java" "$WORK/java" -name "*.java" | while read -r f; do cygpath -w "$f"; done > "$WORK/sources.txt"
  CP_WIN="$(cygpath -w "$PLATFORM")"
  OUT_WIN="$(cygpath -w "$WORK/classes")"
else
  find "$ROOT/src/main/java" "$WORK/java" -name "*.java" > "$WORK/sources.txt"
  CP_WIN="$PLATFORM"
  OUT_WIN="$WORK/classes"
fi
"$JAVAC" -encoding UTF-8 -source 8 -target 8 -nowarn \
  -classpath "$CP_WIN" -d "$OUT_WIN" @"$WORK/sources.txt"

echo "[4/7] d8 (dex)"
if command -v cygpath >/dev/null 2>&1; then
  find "$WORK/classes" -name "*.class" | while read -r f; do cygpath -w "$f"; done > "$WORK/classlist.txt"
  D8_LIB="$(cygpath -w "$PLATFORM")"
  D8_OUT="$(cygpath -w "$WORK/dex")"
else
  find "$WORK/classes" -name "*.class" > "$WORK/classlist.txt"
  D8_LIB="$PLATFORM"
  D8_OUT="$WORK/dex"
fi
"$D8" --lib "$D8_LIB" --min-api 22 --output "$D8_OUT" @"$WORK/classlist.txt"

echo "[5/7] add dex into apk"
cp "$WORK/base.apk" "$WORK/unsigned.apk"
python3 - "$WORK/unsigned.apk" "$WORK/dex/classes.dex" <<'PY'
import sys, zipfile
apk, dex = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(apk, 'a', zipfile.ZIP_STORED) as z:
    z.write(dex, 'classes.dex')
print('added classes.dex')
PY

echo "[6/7] zipalign"
"$ZIPALIGN" -f -p 4 "$WORK/unsigned.apk" "$WORK/aligned.apk"

echo "[7/7] sign"
if [ ! -f "$ROOT/debug.keystore" ]; then
  "$KEYTOOL" -genkeypair -v -keystore "$ROOT/debug.keystore" \
    -alias carwidgets -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass android -keypass android \
    -dname "CN=CarWidgets, OU=Dev, O=Dev, L=NA, ST=NA, C=CN" >/dev/null 2>&1
fi
"$APKSIGNER" sign --ks "$ROOT/debug.keystore" \
  --ks-pass pass:android --key-pass pass:android \
  --out "$OUT/CarWidgets.apk" "$WORK/aligned.apk"

echo "=== output ==="
ls -lh "$OUT/CarWidgets.apk"
echo "=== verify ==="
"$APKSIGNER" verify --print-certs "$OUT/CarWidgets.apk" | head -5
