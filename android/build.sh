#!/usr/bin/env bash
# ساختن فایل APK با ابزارهای Android SDK (بدون Gradle)
set -euo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-$ANDROID_SDK_ROOT}"
BT="$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)"
JAR="$SDK/platforms/android-34/android.jar"
[ -f "$JAR" ] || JAR="$(ls "$SDK"/platforms/android-*/android.jar | sort -V | tail -1)"
rm -rf out assets
mkdir -p out/classes out/dex assets
cp ../index.html assets/index.html
"$BT/aapt2" compile --dir res -o out/res.zip
"$BT/aapt2" link -o out/app.unsigned.apk -I "$JAR" --manifest AndroidManifest.xml -A assets out/res.zip
javac -encoding utf-8 -source 8 -target 8 -classpath "$JAR" -d out/classes src/com/rahmat/esmfamil/*.java
"$BT/d8" --release --min-api 24 --lib "$JAR" --output out/dex $(find out/classes -name '*.class')
(cd out/dex && zip -q ../app.unsigned.apk classes.dex)
"$BT/zipalign" -f -p 4 out/app.unsigned.apk out/app.aligned.apk
keytool -genkeypair -keystore out/key.jks -storepass android -keypass android -alias key \
  -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=RAHMAT ESM FAMIL"
"$BT/apksigner" sign --ks out/key.jks --ks-pass pass:android --key-pass pass:android \
  --out out/rahmat-esm-famil.apk out/app.aligned.apk
"$BT/apksigner" verify out/rahmat-esm-famil.apk
