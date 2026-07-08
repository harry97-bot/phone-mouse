#!/usr/bin/env bash
#
# Self-contained APK build for environments where Google's Maven
# (dl.google.com / maven.google.com) is unreachable, so the normal
# Gradle + Android Gradle Plugin flow cannot resolve AGP / androidx /
# material. This script builds the platform-only variant of the app
# (no androidx / no material — behaviour identical) using a hand-wired
# toolchain assembled from reachable hosts only:
#
#   android.jar (API 34)  -> raw.githubusercontent.com mirror
#   r8.jar (d8 dexer)     -> storage.googleapis.com/r8-releases
#   kotlin compiler+stdlib-> repo1.maven.org (Maven Central)
#   aapt2 / zipalign / apksigner / keytool -> system (see PREREQS)
#
# PREREQS (Debian/Ubuntu):
#   apt-get install -y android-sdk-build-tools default-jdk zip unzip curl
#   (provides aapt2, zipalign, apksigner, keytool, java)
#
# Usage:  bash manual-build/build-apk.sh
# Output: manual-build/out/app-debug.apk
set -euo pipefail
cd "$(dirname "$0")"

TC="$PWD/.toolchain"
OUT="$PWD/out"
KV=1.9.24
R8_VER=8.5.35
ANDROID_JAR="$TC/android-34/android.jar"
R8="$TC/r8.jar"
KL="$TC/kotlin"
STDLIB="$KL/kotlin-stdlib.jar"
MC=https://repo1.maven.org/maven2

mkdir -p "$TC/android-34" "$KL" "$OUT"

dl(){ local url="$1" out="$2"; [ -f "$out" ] || { echo "  fetch $(basename "$out")"; curl -fsSL -o "$out" "$url"; }; }

echo "== toolchain =="
dl "https://raw.githubusercontent.com/Sable/android-platforms/master/android-34/android.jar" "$ANDROID_JAR"
dl "https://storage.googleapis.com/r8-releases/raw/$R8_VER/r8.jar" "$R8"
dl "$MC/org/jetbrains/kotlin/kotlin-compiler-embeddable/$KV/kotlin-compiler-embeddable-$KV.jar" "$KL/kotlin-compiler-embeddable.jar"
dl "$MC/org/jetbrains/kotlin/kotlin-stdlib/$KV/kotlin-stdlib-$KV.jar" "$KL/kotlin-stdlib.jar"
dl "$MC/org/jetbrains/kotlin/kotlin-reflect/$KV/kotlin-reflect-$KV.jar" "$KL/kotlin-reflect.jar"
dl "$MC/org/jetbrains/kotlin/kotlin-script-runtime/$KV/kotlin-script-runtime-$KV.jar" "$KL/kotlin-script-runtime.jar"
dl "$MC/org/jetbrains/kotlin/kotlin-daemon-embeddable/$KV/kotlin-daemon-embeddable-$KV.jar" "$KL/kotlin-daemon-embeddable.jar"
dl "$MC/org/jetbrains/annotations/13.0/annotations-13.0.jar" "$KL/annotations.jar"
dl "$MC/org/jetbrains/intellij/deps/trove4j/1.0.20200330/trove4j-1.0.20200330.jar" "$KL/trove4j.jar"

# locate system build-tools binaries
AAPT2=$(command -v aapt2)
ZIPALIGN=$(command -v zipalign)
APKSIGNER=$(command -v apksigner)
: "${AAPT2:?aapt2 not found - install android-sdk-build-tools}"
: "${ZIPALIGN:?zipalign not found}"
: "${APKSIGNER:?apksigner not found}"

KOTLINC_CP="$KL/kotlin-compiler-embeddable.jar:$KL/kotlin-stdlib.jar:$KL/kotlin-reflect.jar:$KL/kotlin-script-runtime.jar:$KL/kotlin-daemon-embeddable.jar:$KL/annotations.jar:$KL/trove4j.jar"

rm -rf "$OUT" && mkdir -p "$OUT/classes"

echo "== [1/6] aapt2 compile resources =="
"$AAPT2" compile --dir res -o "$OUT/res.zip"

echo "== [2/6] aapt2 link =="
"$AAPT2" link -o "$OUT/base.apk" -I "$ANDROID_JAR" \
  --manifest AndroidManifest.xml "$OUT/res.zip" \
  --min-sdk-version 28 --target-sdk-version 34 --auto-add-overlay

echo "== [3/6] kotlinc =="
java -cp "$KOTLINC_CP" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -classpath "$ANDROID_JAR:$STDLIB" -no-stdlib -no-reflect \
  -jvm-target 1.8 -nowarn -d "$OUT/classes" src
( cd "$OUT/classes" && jar cf ../app-classes.jar . )

echo "== [4/6] d8 (dex) =="
java -cp "$R8" com.android.tools.r8.D8 --release --min-api 28 \
  --lib "$ANDROID_JAR" --output "$OUT" "$OUT/app-classes.jar" "$STDLIB"
( cd "$OUT" && zip -q base.apk classes.dex )

echo "== [5/6] zipalign =="
"$ZIPALIGN" -f -p 4 "$OUT/base.apk" "$OUT/aligned.apk"

if [ ! -f "$OUT/debug.keystore" ]; then
  keytool -genkeypair -keystore "$OUT/debug.keystore" -alias androiddebugkey \
    -storepass android -keypass android -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
fi

echo "== [6/6] apksigner =="
"$APKSIGNER" sign --ks "$OUT/debug.keystore" --ks-key-alias androiddebugkey \
  --ks-pass pass:android --key-pass pass:android --min-sdk-version 28 \
  --out "$OUT/app-debug.apk" "$OUT/aligned.apk"

"$APKSIGNER" verify --print-certs "$OUT/app-debug.apk" >/dev/null
echo "BUILD OK -> $OUT/app-debug.apk"
