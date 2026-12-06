#!/usr/bin/env bash
# Reproducible clean build for SSHKU MVP (id.sshku.app) without Gradle.
# Pipeline: aapt2 compile/link -> kotlinc -> javac (R.java) -> d8 -> zipalign -> apksigner
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
APP_DIR="$ROOT_DIR/app"
SRC_DIR="$APP_DIR/src/main"
LIBS_DIR="$APP_DIR/libs"
BUILD_DIR="$APP_DIR/build"
OUT_APK="$ROOT_DIR/sshku-debug.apk"

SDK="$HOME/workspace/android-sdk"
BT="$SDK/build-tools/35.0.0"
ANDROID_JAR="$SDK/platforms/android-35/android.jar"
KOTLIN_HOME="$HOME/workspace/tools/kotlin-1.9.24/kotlinc"
KOTLIN_STDLIB="$KOTLIN_HOME/lib/kotlin-stdlib.jar"
JSCH_VERSION="0.2.26"
JSCH_JAR="$LIBS_DIR/jsch-${JSCH_VERSION}.jar"
JSCH_URL="https://repo1.maven.org/maven2/com/github/mwiede/jsch/${JSCH_VERSION}/jsch-${JSCH_VERSION}.jar"
KEYSTORE="$APP_DIR/debug.keystore"

export JAVA_HOME="$HOME/workspace/jdk21"
export PATH="$JAVA_HOME/bin:$BT:$PATH"

VERSION_CODE=5
VERSION_NAME="2.0.0-wave5"

echo "== 0. Check toolchain & dependencies =="
for required in "$JAVA_HOME/bin/java" "$JAVA_HOME/bin/javac" "$ANDROID_JAR" "$BT/aapt2" "$BT/d8" "$BT/zipalign" "$BT/apksigner" "$KOTLIN_HOME/bin/kotlinc" "$KOTLIN_STDLIB"; do
  if [ ! -e "$required" ]; then
    echo "ERROR: Missing required tool/file: $required" >&2
    exit 1
  fi
done

mkdir -p "$LIBS_DIR"
if [ ! -f "$JSCH_JAR" ]; then
  echo "Downloading com.github.mwiede:jsch:${JSCH_VERSION}..."
  curl -fsSL -o "$JSCH_JAR" "$JSCH_URL"
fi
echo "JSch JAR: $JSCH_JAR ($(du -h "$JSCH_JAR" | awk '{print $1}'))"

echo "== 1. Clean build directory =="
rm -rf "$BUILD_DIR" "$OUT_APK" "${OUT_APK}.idsig"
mkdir -p "$BUILD_DIR/gen" "$BUILD_DIR/classes" "$BUILD_DIR/dex"

echo "== 2. aapt2 compile resources =="
"$BT/aapt2" compile --dir "$SRC_DIR/res" -o "$BUILD_DIR/app-res.zip"

echo "== 3. aapt2 link resources & manifest =="
"$BT/aapt2" link \
  -o "$BUILD_DIR/app-unsigned.apk" \
  --manifest "$SRC_DIR/AndroidManifest.xml" \
  -I "$ANDROID_JAR" \
  "$BUILD_DIR/app-res.zip" \
  --java "$BUILD_DIR/gen" \
  --min-sdk-version 26 \
  --target-sdk-version 35 \
  --version-code "$VERSION_CODE" \
  --version-name "$VERSION_NAME"

echo "== 4. kotlinc compile Kotlin sources =="
mapfile -t KT_SOURCES < <(find "$SRC_DIR/java" -name '*.kt' | sort)
mapfile -t R_JAVA < <(find "$BUILD_DIR/gen" -name 'R.java' | sort)
echo "Kotlin source files: ${#KT_SOURCES[@]}"
echo "Generated R.java files: ${#R_JAVA[@]}"

"$KOTLIN_HOME/bin/kotlinc" -J-Xmx768m \
  "${KT_SOURCES[@]}" "${R_JAVA[@]}" \
  -cp "$ANDROID_JAR:$JSCH_JAR" \
  -d "$BUILD_DIR/classes" \
  -jvm-target 1.8

echo "== 5. javac compile R.java =="
if [ "${#R_JAVA[@]}" -gt 0 ]; then
  "$JAVA_HOME/bin/javac" -J-Xmx512m -Xlint:-options --release 8 \
    -cp "$ANDROID_JAR" \
    -d "$BUILD_DIR/classes" \
    "${R_JAVA[@]}"
fi

echo "== 6. Package app classes & run d8 =="
(cd "$BUILD_DIR/classes" && "$JAVA_HOME/bin/jar" cf "$BUILD_DIR/app-classes.jar" .)
"$BT/d8" \
  --min-api 26 \
  --lib "$ANDROID_JAR" \
  --output "$BUILD_DIR/dex" \
  "$BUILD_DIR/app-classes.jar" \
  "$JSCH_JAR" \
  "$KOTLIN_STDLIB"

ls -lh "$BUILD_DIR/dex/"

echo "== 7. Package classes*.dex into APK =="
python3 - "$BUILD_DIR/app-unsigned.apk" "$BUILD_DIR/dex" <<'PY'
import glob, os, sys, zipfile
apk_path, dex_dir = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(apk_path, "a", zipfile.ZIP_DEFLATED) as zf:
    for dex in sorted(glob.glob(os.path.join(dex_dir, "classes*.dex"))):
        name = os.path.basename(dex)
        zf.write(dex, name)
        print(f"Added {name} ({os.path.getsize(dex)} bytes)")
PY

echo "== 8. zipalign =="
"$BT/zipalign" -f -p 4 "$BUILD_DIR/app-unsigned.apk" "$BUILD_DIR/app-aligned.apk"

echo "== 9. Ensure debug keystore & sign APK =="
if [ ! -f "$KEYSTORE" ]; then
  "$JAVA_HOME/bin/keytool" -genkeypair \
    -keystore "$KEYSTORE" \
    -alias androiddebugkey \
    -storepass android \
    -keypass android \
    -keyalg RSA \
    -keysize 2048 \
    -validity 10000 \
    -dname "CN=Android Debug,O=SSHKU,C=ID" \
    -noprompt
fi

"$BT/apksigner" sign \
  --ks "$KEYSTORE" \
  --ks-pass pass:android \
  --key-pass pass:android \
  --out "$OUT_APK" \
  "$BUILD_DIR/app-aligned.apk"

echo "== 10. Verify APK =="
"$BT/apksigner" verify --verbose "$OUT_APK"
"$BT/aapt2" dump badging "$OUT_APK"
sha256sum "$OUT_APK"
ls -lh "$OUT_APK"
echo "BUILD SUCCESS: $OUT_APK"
