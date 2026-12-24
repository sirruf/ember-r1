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
  mkdir -p "$(dirname "$K")"
  openssl req -x509 -newkey rsa:2048 -nodes -days 10000 -subj "/CN=EMBER overlay" -keyout "$K.pem" -out "$K.x509.pem" 2>/dev/null
  openssl pkcs8 -topk8 -nocrypt -inform PEM -outform DER -in "$K.pem" -out "$K.pk8"; rm "$K.pem"
fi
rm -rf out; mkdir -p out
"$BT/aapt2" compile --dir res -o out/res.zip
"$BT/aapt2" link -I "$JAR" --manifest AndroidManifest.xml --min-sdk-version 33 --target-sdk-version 33 -o out/unsigned.apk out/res.zip
"$BT/zipalign" -f -p 4 out/unsigned.apk out/aligned.apk
"$BT/apksigner" sign --key "$K.pk8" --cert "$K.x509.pem" --out out/EmberTelephony.apk out/aligned.apk
rm out/res.zip out/unsigned.apk out/aligned.apk out/*.idsig 2>/dev/null || true

# names/<app>: EMBER's wording over the LineageOS names in About phone and Settings → out/EmberNames<app>.apk
for d in names/*/; do
  n=$(basename "$d"); a=out/EmberNames$(printf '%s' "${n:0:1}" | tr a-z A-Z)${n:1}.apk
  "$BT/aapt2" compile --dir "$d/res" -o out/n.zip
  "$BT/aapt2" link -I "$JAR" --manifest "$d/AndroidManifest.xml" --min-sdk-version 33 --target-sdk-version 33 -o out/n-unsigned.apk out/n.zip
  "$BT/zipalign" -f -p 4 out/n-unsigned.apk out/n-aligned.apk
  "$BT/apksigner" sign --key "$K.pk8" --cert "$K.x509.pem" --out "$a" out/n-aligned.apk
  rm -f out/n.zip out/n-unsigned.apk out/n-aligned.apk "$a.idsig"
done
"$BT/aapt2" dump resources out/EmberTelephony.apk | grep -q "config_sms_capable"
"$BT/aapt2" dump resources out/EmberTelephony.apk | grep -q "config_disableLockscreenByDefault"
"$BT/aapt2" dump resources out/EmberTelephony.apk | grep -q "drawable/default_wallpaper"
"$BT/aapt2" dump resources out/EmberTelephony.apk | grep -q "dimen/status_bar_height_portrait"
[ "$(ls out/EmberNames*.apk | wc -l | tr -d " ")" = "$(ls -d names/*/ | wc -l | tr -d " ")" ]
"$BT/aapt2" dump resources out/EmberNamesPlatform.apk | grep "string/lineage_version" >/dev/null   # not -q: aapt2 would get SIGPIPE
