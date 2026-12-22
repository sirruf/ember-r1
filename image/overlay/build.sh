#!/bin/bash
# The EMBER framework overlay: overlay/out/EmberTelephony.apk, signed with keys/overlay.pk8 (made once, kept out of git).
set -euo pipefail
cd "$(dirname "$0")"
SDK=${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}
BT=$(ls -d "$SDK"/build-tools/*/ | sort -V | tail -1)
JAR=$SDK/platforms/android-33/android.jar; [ -f "$JAR" ] || JAR=$(ls "$SDK"/platforms/*/android.jar | sort -V | tail -1)
export JAVA_HOME=${JAVA_HOME:-"$HOME/Applications/Android Studio.app/Contents/jbr/Contents/Home"}
K=../keys/overlay
if [ ! -f "$K.pk8" ]; then
  openssl req -x509 -newkey rsa:2048 -nodes -days 10000 -subj "/CN=EMBER overlay" -keyout "$K.pem" -out "$K.x509.pem" 2>/dev/null
  openssl pkcs8 -topk8 -nocrypt -inform PEM -outform DER -in "$K.pem" -out "$K.pk8"; rm "$K.pem"
fi
rm -rf out; mkdir -p out
"$BT/aapt2" compile --dir res -o out/res.zip
"$BT/aapt2" link -I "$JAR" --manifest AndroidManifest.xml --min-sdk-version 33 --target-sdk-version 33 -o out/unsigned.apk out/res.zip
"$BT/zipalign" -f -p 4 out/unsigned.apk out/aligned.apk
"$BT/apksigner" sign --key "$K.pk8" --cert "$K.x509.pem" --out out/EmberTelephony.apk out/aligned.apk
rm out/res.zip out/unsigned.apk out/aligned.apk out/*.idsig 2>/dev/null || true
"$BT/aapt2" dump resources out/EmberTelephony.apk | grep -q "config_sms_capable"
