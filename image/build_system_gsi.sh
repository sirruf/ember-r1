#!/bin/bash
# EMBER 0.2 system image for the Rabbit R1, built from the LineageOS 23.2 GSI (Android 16, TrebleDroid/RestlessOS
# patches; MisterZtr's VANILLA-EXT4 build). Kernel, vendor and boot stay as EMBER 0.1.11 has them; the GSI does not
# mount the product partition (/product is its own system/product), so EMBER 0.1's product (overlay, adb props) is unused.
# Only ext4 works: the vendor fstab mounts system as ext4 only.
#
# Changes to the GSI:
#   - removed: busybox_phh (a prebuilt with no source); Launcher3QuickStep and AOSP Messaging (both crash: the R1 has no app widget service), LineageOS apps
#              EMBER does itself (camera, gallery, music, recorder, clock, calendar, calculator, browser, dialer,
#              contacts, keyboard, wallpapers, theme picker, wallet), and the LineageOS setup wizard (the launcher
#              is the first screen and marks the device provisioned)
#   - added:   /system/priv-app/Ember (our launcher, release key) with its privapp allowlist and default grants,
#              seinfo=platform for its certificate, our OTA certificate, AnySoftKeyboard (third_party/)
#   - adb:     ember-usb.rc undoes Rabbit's CUA USB mode (see init/ember-usb.rc), which Android 16 no longer lets
#              product turn off; with ADBKEY set, /adb_keys (a symlink in the GSI) → that key, trusted without asking
#   - button:  key 116 → F12 WAKE, the wheel wakes the screen (Generic.kl), as in EMBER 0.1
#   - look:    EMBER boot/shutdown animations
#   - overlay: overlay/ in system/product/overlay — no lock screen, no status bar, black wallpaper, SMS and calls on;
#              overlay/names/ — EMBER's wording where About phone and Settings name LineageOS (EMBER is not LineageOS)
# Kept: Settings, SystemUI, telephony.
#
# Usage: VERSION=0.2.0 image/build_system_gsi.sh   → image/work/out-gsi/system_a.img (+ product_a.img, logo.bin), SHA256SUMS
#        then (R1 in fastbootd, slot a): OUT=work/out-gsi image/flash.sh system
# Optional parts (environment; empty = left out, as in a published image):
#   ADBKEY=~/.android/adbkey.pub   a computer adb trusts without the on-screen prompt
#   OTA_CERT=keys/ota.x509.pem     the only key system OTAs are accepted from (empty: the GSI's own otacerts stay)
#   DUMP=/path/to/partitions       your rabbit_OS dump: logo.bin with the EMBER picture over Rabbit's logo partition
#   PRODUCT=work/out/product_a.img EMBER 0.1's product partition, flashed along (the GSI does not mount it)
set -euo pipefail
cd "$(dirname "$0")"
VERSION=${VERSION:-0.2.0}
GSI_NAME=LineageOS-23.2-20260524-VANILLA-EXT4-GSI
GSI_URL="https://sourceforge.net/projects/misterztr-gsi/files/LineageOS/Android%2016/$GSI_NAME.7z/download"
GSI_7Z_SHA=4eba20225472917923c4ba6f2367ba99babcd4c847b03ddd97c315745c54c2da
GSI_IMG_SHA=7b9ba62e8b48b6e40432be949ae0858a8971175c79502550e74691222d3889ff
APK=${APK:-../launcher/app/build/outputs/apk/release/app-release.apk}
ADBKEY=${ADBKEY:-}
OTA_CERT=${OTA_CERT:-}
DUMP=${DUMP:-}
PRODUCT=${PRODUCT:-}
E=$(brew --prefix e2fsprogs)/sbin
W=work; G=$W/gsi; OUT=$W/out-gsi
mkdir -p "$G" "$OUT"; rm -f "$OUT"/*

# The GSI, checked by SHA-256 (archive and image).
if [ ! -f "$G/$GSI_NAME.img" ]; then
  [ -f "$G/$GSI_NAME.7z" ] || curl -fL -A "Wget/1.21" -o "$G/$GSI_NAME.7z" "$GSI_URL"
  echo "$GSI_7Z_SHA  $G/$GSI_NAME.7z" | shasum -a 256 -c - >/dev/null
  7z x -y -o"$G" "$G/$GSI_NAME.7z" >/dev/null
fi
echo "$GSI_IMG_SHA  $G/$GSI_NAME.img" | shasum -a 256 -c - >/dev/null || { echo "GSI image checksum mismatch"; exit 1; }
cp "$G/$GSI_NAME.img" "$OUT/system_a.img"
if [ -n "$PRODUCT" ]; then
  [ -f "$PRODUCT" ] || { echo "missing $PRODUCT: run image/build_system.sh first, or PRODUCT= to leave it out"; exit 1; }
  cp "$PRODUCT" "$OUT/product_a.img"
fi
SYS=$OUT/system_a.img

# Room for the launcher (~300 MB with its voices) and future updates.
"$E/e2fsck" -fy "$SYS" >/dev/null || true
"$E/resize2fs" "$SYS" 3200M >/dev/null

TMP=$(mktemp -d "${TMPDIR:-/tmp}/r1gsi.XXXX")
trap 'rm -rf "$TMP"' EXIT
dbg() { "$E/debugfs" "$@" "$SYS" 2>/dev/null; }

# Apps to remove (whole directories, oat/ and lib/ included).
REMOVE="/system/system_ext/priv-app/Launcher3QuickStep /system/product/app/messaging
/system/product/app/Aperture /system/product/app/ApertureLensLauncher /system/product/app/Glimpse /system/product/app/Gallery2
/system/product/app/Twelve /system/product/app/Recorder /system/product/app/DeskClock /system/product/app/Etar
/system/product/app/ExactCalculator /system/product/app/Jelly /system/product/app/LatinIME /system/product/app/Backgrounds
/system/product/app/PhotoTable /system/product/app/Camelot /system/product/app/ThemesStub
/system/product/priv-app/Dialer /system/product/priv-app/Contacts
/system/system_ext/priv-app/ThemePicker /system/system_ext/priv-app/AvatarPicker /system/system_ext/priv-app/QuickAccessWallet
/system/priv-app/LiveWallpapersPicker /system/app/BasicDreams /system/app/EasterEgg
/system/app/BookmarkProvider /system/app/PartnerBookmarksProvider
/system/system_ext/priv-app/LineageSetupWizard"
: > "$TMP/rm"
i=0
for d in $REMOVE; do
  i=$((i+1)); mkdir -p "$TMP/t$i"
  dbg -R "stat $d" | grep -q "Type: directory" || { echo "not in the GSI: $d"; exit 1; }
  dbg -R "rdump $d $TMP/t$i"
  base=$(basename "$d")
  (cd "$TMP/t$i" && find "$base" -mindepth 1 -depth) | while read -r rel; do
    if [ -d "$TMP/t$i/$rel" ] && [ ! -L "$TMP/t$i/$rel" ]; then echo "rmdir $(dirname "$d")/$rel"; else echo "rm $(dirname "$d")/$rel"; fi
  done >> "$TMP/rm"
  echo "rmdir $d" >> "$TMP/rm"
done

# Generic.kl: the side button to the launcher, the wheel wakes the screen.
dbg -R "dump /system/usr/keylayout/Generic.kl $TMP/Generic.kl"
grep -q "^key 116 *POWER$" "$TMP/Generic.kl"
sed -E 's/^key 116( +)POWER$/key 116\1F12               WAKE/' "$TMP/Generic.kl" > "$TMP/Generic.kl.new"
sed -i '' -E 's/^key (103|108)( +)(DPAD_UP|DPAD_DOWN)$/key \1\2\3               WAKE/' "$TMP/Generic.kl.new"
grep -q "^key 116 *F12 *WAKE" "$TMP/Generic.kl.new"
[ "$(grep -cE '^key (103|108) +DPAD_(UP|DOWN) +WAKE$' "$TMP/Generic.kl.new")" = 2 ]

# Branding: the boot animations are drawn from nothing; logo.bin is Rabbit's logo partition with our picture, so
# only with a dump (make_branding.py takes the logo partition as its input).
BR=$W/branding; [ -n "$DUMP" ] || BR=$W/branding-nologo
if [ ! -f "$BR/bootanimation.zip" ] || [ branding/make_branding.py -nt "$BR/bootanimation.zip" ]; then
  uv run -q --no-project --with pillow python -I branding/make_branding.py ${DUMP:+"$DUMP/logo.bin"} "$BR" >/dev/null
fi
[ -z "$DUMP" ] || cp "$BR/logo.bin" "$OUT/logo.bin"

# OTA: the launcher's certificate gets seinfo=platform (platform_app may drive update_engine); only our key signs payloads.
dbg -R "dump /system/etc/selinux/plat_mac_permissions.xml $TMP/mac.xml"
CERT_HEX=$(python3 -I tools/apk_cert.py "$APK")
[ ${#CERT_HEX} -gt 400 ] || { echo "no launcher certificate in $APK"; exit 1; }
n0=$(grep -o '<seinfo value="platform"/>' "$TMP/mac.xml" | wc -l | tr -d ' ')
sed "s|</policy>|<signer signature=\"$CERT_HEX\"><seinfo value=\"platform\"/></signer></policy>|" "$TMP/mac.xml" > "$TMP/mac.xml.new"
[ "$(grep -o '<seinfo value="platform"/>' "$TMP/mac.xml.new" | wc -l | tr -d ' ')" = $((n0+1)) ]
if [ -n "$OTA_CERT" ]; then
  [ -f "$OTA_CERT" ] || { echo "missing $OTA_CERT (the OTA signing certificate), or OTA_CERT= to keep the GSI's"; exit 1; }
  mkdir -p "$TMP/otacerts" && cp "$OTA_CERT" "$TMP/otacerts/ember.x509.pem"
  (cd "$TMP/otacerts" && zip -qX ../otacerts.zip ember.x509.pem)
fi

ASK=third_party/AnySoftKeyboard-1.12.7138.apk
(cd third_party && shasum -a 256 -c SHA256SUMS >/dev/null) || { echo "AnySoftKeyboard: checksum mismatch"; exit 1; }
[ -z "$ADBKEY" ] || cp "$ADBKEY" "$TMP/adb_keys"
dbg -R "dump /system/build.prop $TMP/system.prop"
grep -q "^ro.build.display.id=" "$TMP/system.prop"
sed -E "s/^ro.build.display.id=.*/ro.build.display.id=EMBER $VERSION/" "$TMP/system.prop" > "$TMP/system.prop.new"
printf '\n# EMBER\nro.ember.version=%s\nro.ember.base=%s\n' "$VERSION" "$GSI_NAME" >> "$TMP/system.prop.new"
# The GSI sets the display id again in system/product (loaded later; /product is that dir, not the product partition).
PP=/system/product/etc/build.prop
dbg -R "dump $PP $TMP/product.prop"
grep -q "^ro.build.display.id=" "$TMP/product.prop"
sed -E "s/^ro.build.display.id=.*/ro.build.display.id=EMBER $VERSION/" "$TMP/product.prop" > "$TMP/product.prop.new"

printf 'u:object_r:system_file:s0\0' > "$TMP/ctx_sys"
printf 'u:object_r:adb_keys_file:s0\0' > "$TMP/ctx_adb"
printf 'u:object_r:mac_perms_file:s0\0' > "$TMP/ctx_mac"
M=/system/product/media
# Framework overlay (overlay/): no lock screen, SMS and calls on, the launcher the default SMS app and dialer.
# It goes to system/product/overlay — the GSI's /product/overlay; the product partition is not mounted.
overlay/build.sh >/dev/null 2>&1
# NAMES_SKIP="Platform Parts" leaves those names overlays out (to find one that breaks boot)
for n in ${NAMES_SKIP:-}; do rm -f "overlay/out/EmberNames$n.apk"; done
OV=/system/product/overlay/EmberTelephony.apk
{
  echo "write overlay/out/EmberTelephony.apk $OV"
  for a in overlay/out/EmberNames*.apk; do [ -e "$a" ] || continue; echo "write $a /system/product/overlay/$(basename "$a")"; done
  echo "mkdir /system/priv-app/Ember"
  echo "write $APK /system/priv-app/Ember/Ember.apk"
  echo "mkdir /system/app/AnySoftKeyboard"
  echo "write $ASK /system/app/AnySoftKeyboard/AnySoftKeyboard.apk"
  echo "write privapp-permissions-ember-r1.xml /system/etc/permissions/privapp-permissions-ember-r1.xml"
  dbg -R "stat /system/etc/default-permissions" | grep -q "Type: directory" || echo "mkdir /system/etc/default-permissions"
  echo "write default-permissions-ember-r1.xml /system/etc/default-permissions/ember-r1.xml"
  echo "write init/ember-usb.rc /system/etc/init/ember-usb.rc"
  # TrebleDroid's busybox_phh is a prebuilt BusyBox 1.28.1 from TWRP with no source to offer under the GPL; on the R1
  # nothing needs it (rw-system.sh only uses it for /vendor/app/ims, which the R1 lacks; twrp.sh and ota.sh are unused)
  echo "rm /system/bin/busybox_phh"
  echo "rm /system/usr/keylayout/Generic.kl";               echo "write $TMP/Generic.kl.new /system/usr/keylayout/Generic.kl"
  [ -z "$ADBKEY" ] || { echo "rm /adb_keys";                echo "write $TMP/adb_keys /adb_keys"; }
  echo "rm $M/bootanimation.zip";                           echo "write $BR/bootanimation.zip $M/bootanimation.zip"
  echo "write $BR/shutdownanimation.zip $M/shutdownanimation.zip"
  echo "rm /system/etc/selinux/plat_mac_permissions.xml";   echo "write $TMP/mac.xml.new /system/etc/selinux/plat_mac_permissions.xml"
  [ -z "$OTA_CERT" ] || { echo "rm /system/etc/security/otacerts.zip"; echo "write $TMP/otacerts.zip /system/etc/security/otacerts.zip"; }
  echo "rm /system/build.prop";                             echo "write $TMP/system.prop.new /system/build.prop"
  echo "rm $PP";                                            echo "write $TMP/product.prop.new $PP"
} > "$TMP/add"
cat "$TMP/rm" "$TMP/add" > "$TMP/all"
"$E/debugfs" -w -f "$TMP/all" "$SYS" >/dev/null 2>"$TMP/debugfs.log"

# Owners, modes and SELinux labels for what we wrote.
own() { echo "set_inode_field $1 uid 0"; echo "set_inode_field $1 gid 0"; echo "set_inode_field $1 mode $2"; echo "ea_set -f $3 $1 security.selinux"; }
{
  own /system/priv-app/Ember 040755 "$TMP/ctx_sys"
  own /system/priv-app/Ember/Ember.apk 0100644 "$TMP/ctx_sys"
  own /system/app/AnySoftKeyboard 040755 "$TMP/ctx_sys"
  own /system/app/AnySoftKeyboard/AnySoftKeyboard.apk 0100644 "$TMP/ctx_sys"
  own /system/etc/permissions/privapp-permissions-ember-r1.xml 0100644 "$TMP/ctx_sys"
  own /system/etc/default-permissions 040755 "$TMP/ctx_sys"
  own /system/etc/default-permissions/ember-r1.xml 0100644 "$TMP/ctx_sys"
  own /system/etc/init/ember-usb.rc 0100644 "$TMP/ctx_sys"
  own /system/usr/keylayout/Generic.kl 0100644 "$TMP/ctx_sys"
  [ -z "$ADBKEY" ] || own /adb_keys 0100644 "$TMP/ctx_adb"
  own $M/bootanimation.zip 0100644 "$TMP/ctx_sys"
  own $M/shutdownanimation.zip 0100644 "$TMP/ctx_sys"
  own /system/etc/selinux/plat_mac_permissions.xml 0100644 "$TMP/ctx_mac"
  [ -z "$OTA_CERT" ] || own /system/etc/security/otacerts.zip 0100644 "$TMP/ctx_sys"
  own /system/build.prop 0100600 "$TMP/ctx_sys"
  own $PP 0100600 "$TMP/ctx_sys"
  own $OV 0100644 "$TMP/ctx_sys"
  for a in overlay/out/EmberNames*.apk; do [ -e "$a" ] || continue; own "/system/product/overlay/$(basename "$a")" 0100644 "$TMP/ctx_sys"; done
} > "$TMP/attrs"
"$E/debugfs" -w -f "$TMP/attrs" "$SYS" >/dev/null 2>>"$TMP/debugfs.log"

# Check: debugfs keeps going after an error, so look at the result.
dbg -R "stat /system/bin/busybox_phh" | grep -q "Type:" && { echo "still there: /system/bin/busybox_phh"; exit 1; }
for d in $REMOVE; do dbg -R "stat $d" | grep -q "Type:" && { echo "still there: $d"; cat "$TMP/debugfs.log"; exit 1; }; done
for f in /system/priv-app/Ember/Ember.apk /system/app/AnySoftKeyboard/AnySoftKeyboard.apk \
         /system/etc/permissions/privapp-permissions-ember-r1.xml /system/etc/default-permissions/ember-r1.xml \
         /system/etc/init/ember-usb.rc ${ADBKEY:+/adb_keys} $M/shutdownanimation.zip $OV; do
  dbg -R "stat $f" | grep -q "Type: regular" || { echo "not written: $f"; cat "$TMP/debugfs.log"; exit 1; }
done
dbg -R "cat /system/priv-app/Ember/Ember.apk" | cmp -s - "$APK" || { echo "launcher APK differs in the image"; exit 1; }
for a in overlay/out/EmberNames*.apk; do [ -e "$a" ] || continue; dbg -R "cat /system/product/overlay/$(basename "$a")" | cmp -s - "$a" || { echo "not written: $a"; exit 1; }; done
dbg -R "cat /system/build.prop" | grep -q "^ro.ember.version=$VERSION$"
dbg -R "cat $PP" | grep -q "^ro.build.display.id=EMBER $VERSION$"
[ -n "$ADBKEY" ] || dbg -R "stat /adb_keys" | grep -q "Type: symlink" || { echo "/adb_keys is not the GSI's symlink"; exit 1; }
dbg -R "cat /system/usr/keylayout/Generic.kl" | grep -q "^key 116 *F12 *WAKE"

"$E/e2fsck" -fy "$SYS" >/dev/null || true
"$E/e2fsck" -fn "$SYS" >/dev/null
(cd "$OUT" && shasum -a 256 *.img $(ls logo.bin 2>/dev/null) > SHA256SUMS)
echo "$VERSION" > "$OUT/VERSION"
echo "ok: EMBER $VERSION (base $GSI_NAME), launcher $(basename "$APK") → $OUT"
echo "    adb key: ${ADBKEY:-none, asks on screen}; OTA cert: ${OTA_CERT:-from the GSI}; product: ${PRODUCT:-none}; logo.bin: $([ -n "$DUMP" ] && echo yes || echo none)"
cat "$OUT/SHA256SUMS"
