#!/bin/bash
# Builds "Recent Files" for Android without Gradle, straight from the SDK tools
# (same recipe as MDReader/android/build.sh).
#   ./build.sh               build build/RecentFiles.apk, install it, grant "All files access"
#   ./build.sh --no-install
# Needs: Android SDK (build-tools 35, platform android-35), JDK 17, adb.
set -euo pipefail
cd "$(dirname "$0")"

PKG=com.binhphuongab.recentfiles
SDK="${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}"
BT="$SDK/build-tools/35.0.0"
PLATFORM="$SDK/platforms/android-35/android.jar"
export JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@17}"
export PATH="$JAVA_HOME/bin:$PATH"
KEYSTORE="$HOME/.android/debug.keystore"
OUT=build

rm -rf "$OUT" && mkdir -p "$OUT"/{res-gen,compiled,classes,dex,gen}

echo "==> icon"
swift tools/make-icon.swift "$OUT/res-gen" 2>&1 | grep -v "search path" || true

echo "==> resources"
"$BT/aapt2" compile --dir res -o "$OUT/compiled/res.zip"
"$BT/aapt2" compile --dir "$OUT/res-gen" -o "$OUT/compiled/gen.zip"
"$BT/aapt2" link -o "$OUT/unsigned.apk" -I "$PLATFORM" --manifest AndroidManifest.xml \
    --java "$OUT/gen" --auto-add-overlay "$OUT/compiled/res.zip" "$OUT/compiled/gen.zip"

echo "==> java → dex"
javac -source 8 -target 8 -bootclasspath "$PLATFORM" -classpath "$BT/core-lambda-stubs.jar" -Xlint:-options -encoding UTF-8 \
    -d "$OUT/classes" $(find src "$OUT/gen" -name '*.java')
"$BT/d8" --release --min-api 30 --lib "$PLATFORM" --output "$OUT/dex" $(find "$OUT/classes" -name '*.class')
(cd "$OUT/dex" && zip -q -u ../unsigned.apk classes.dex)

echo "==> align + sign"
if [ ! -f "$KEYSTORE" ]; then
    mkdir -p "$(dirname "$KEYSTORE")"
    keytool -genkeypair -keystore "$KEYSTORE" -storepass android -keypass android -alias androiddebugkey \
        -dname "CN=Android Debug,O=Android,C=US" -keyalg RSA -keysize 2048 -validity 10000
fi
"$BT/zipalign" -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass pass:android --key-pass pass:android \
    --ks-key-alias androiddebugkey --out "$OUT/RecentFiles.apk" "$OUT/aligned.apk"
echo "==> built $OUT/RecentFiles.apk ($(du -h "$OUT/RecentFiles.apk" | cut -f1))"

if [[ "${1:-}" != "--no-install" ]]; then
    adb install -r "$OUT/RecentFiles.apk"
    adb shell appops set "$PKG" MANAGE_EXTERNAL_STORAGE allow
    echo "==> installed on $(adb shell getprop ro.product.model | tr -d '\r'), all-files access granted"
fi
