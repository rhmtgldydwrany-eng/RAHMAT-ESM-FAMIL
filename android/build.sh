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
# کلید امضا: کلید ثابت از GitHub Secrets (KEYSTORE_B64 و KEYSTORE_PASS)، وگرنه کلید موقت
B64="$(printf '%s' "${KEYSTORE_B64:-}" | tr -d '[:space:]')"
PASS="$(printf '%s' "${KEYSTORE_PASS:-}" | tr -d '[:space:]')"
if [ -n "$B64" ] && [ -n "$PASS" ]; then
  export KS_PASS="$PASS"
  printf '%s' "$B64" | base64 -d > out/key.jks
  GOT="$(keytool -exportcert -keystore out/key.jks -storepass:env KS_PASS -alias key | sha256sum | cut -d' ' -f1)"
  if [ "$GOT" != "$(cat cert.sha256)" ]; then
    echo "::error::کلید داده‌شده با cert.sha256 یکی نیست"; exit 1
  fi
  SIGNING=permanent
elif [ -z "$B64" ] && [ -z "$PASS" ]; then
  echo "::warning::کلید ثابت تنظیم نشده؛ با کلید موقت امضا می‌شود"
  export KS_PASS=android
  keytool -genkeypair -keystore out/key.jks -storepass:env KS_PASS -keypass:env KS_PASS -alias key \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=RAHMAT ESM FAMIL"
  SIGNING=temporary
else
  echo "::error::فقط یکی از KEYSTORE_B64 و KEYSTORE_PASS تنظیم شده است"; exit 1
fi
"$BT/apksigner" sign --ks out/key.jks --ks-key-alias key --ks-pass env:KS_PASS --key-pass env:KS_PASS \
  --out out/rahmat-esm-famil.apk out/app.aligned.apk
rm -f out/key.jks
echo "$SIGNING" > out/signing.txt
"$BT/apksigner" verify out/rahmat-esm-famil.apk
