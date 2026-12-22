#!/bin/bash
# EMBER system image for the Rabbit R1, built from the stock rabbit_OS v2.3.1 dump. Kernel, vendor, boot stay stock.
#
# Changes to system_a:
#   - removed: RabbitLauncher, R1Browser, Judy (turns adb off), R1SystemUpdater (OTA would overwrite us)
#   - added:   /system/priv-app/Ember/Ember.apk (our launcher, release key), the only HOME,
#              /system/etc/permissions/privapp-permissions-ember-r1.xml (REBOOT, SHUTDOWN; privapp enforce is on)
#   - adb:     ro.adb.secure stays 1; /adb_keys holds only this Mac's key; product prop turns adb on at boot
#   - button:  key 116 → F12 WAKE in Generic.kl (the launcher owns the side button; was POWER)
#   - look:    EMBER boot/shutdown animations (branding/make_branding.py; logo partition comes from there too)
#   - phone:   overlay/ (product) turns SMS and calls on; the launcher is the default SMS app and dialer
#   - keyboard: RabbitIme (Rabbit's cut-down AnySoftKeyboard: no language key, no settings) → stock AnySoftKeyboard
#              from F-Droid (third_party/), same package; the launcher adds the Russian layout (keyboard-ru)
# Kept: all MediaTek/telephony parts.
#
# Usage: image/build_system.sh   → image/work/out/{system_a,product_a}.img + SHA256SUMS
set -euo pipefail
cd "$(dirname "$0")"
VERSION=${VERSION:-0.1.0}
DUMP=${DUMP:?set DUMP to the folder with your own rabbit_OS partition dump (docs/building-the-image.md)}
APK=${APK:-../launcher/app/build/outputs/apk/release/app-release.apk}
ADBKEY=${ADBKEY:-$HOME/.android/adbkey.pub}
E=$(brew --prefix e2fsprogs)/sbin
W=work; OUT=$W/out
mkdir -p "$W" "$OUT"

[ -f "$W/system_a.img" ] || python3 -I tools/lpdump.py "$DUMP/super.bin" system_a "$W/system_a.img"
[ -f "$W/product_a.img" ] || python3 -I tools/lpdump.py "$DUMP/super.bin" product_a "$W/product_a.img"
cp "$W/system_a.img" "$OUT/system_a.img"
cp "$W/product_a.img" "$OUT/product_a.img"
SYS=$OUT/system_a.img; PROD=$OUT/product_a.img

# Room for the launcher (~150 MB, mostly speech models) and future updates.
"$E/e2fsck" -fy "$SYS" >/dev/null
"$E/resize2fs" "$SYS" 1900M >/dev/null

TMP=$(mktemp -d "${TMPDIR:-/tmp}/r1img.XXXX")
trap 'rm -rf "$TMP"' EXIT

# Generic.kl with the side button handed to the launcher, and the wheel waking the screen.
"$E/debugfs" -R "dump /system/usr/keylayout/Generic.kl $TMP/Generic.kl" "$SYS" 2>/dev/null
grep -q "^key 116 *POWER" "$TMP/Generic.kl"
sed -E 's/^key 116( +)POWER$/key 116\1F12               WAKE/' "$TMP/Generic.kl" > "$TMP/Generic.kl.new"
grep -q "^key 116 *F12 *WAKE" "$TMP/Generic.kl.new"
# The wheel (och1970 hall keys → DPAD_UP/DOWN, through the keypad controller, a wakeup IRQ) wakes the screen too.
sed -i '' -E 's/^key (103|108)( +)(DPAD_UP|DPAD_DOWN)$/key \1\2\3               WAKE/' "$TMP/Generic.kl.new"
[ "$(grep -cE '^key (103|108) +DPAD_(UP|DOWN) +WAKE$' "$TMP/Generic.kl.new")" = 2 ]

# Branding: logo.bin for the logo partition + boot/shutdown animations for system.
BR=$W/branding
if [ ! -f "$BR/bootanimation.zip" ] || [ branding/make_branding.py -nt "$BR/bootanimation.zip" ]; then
  uv run -q --no-project --with pillow python -I branding/make_branding.py "$DUMP/logo.bin" "$BR" >/dev/null
fi
cp "$BR/logo.bin" "$OUT/logo.bin"

# System updates over the air (A/B, update_engine):
#  - the launcher's signing certificate gets seinfo=platform → SELinux domain platform_app, which may call
#    update_engine and write /data/ota_package (priv_app may not);
#  - update_engine accepts only payloads signed by keys/ota.key (otacerts.zip), never Rabbit's.
"$E/debugfs" -R "dump /system/etc/selinux/plat_mac_permissions.xml $TMP/mac.xml" "$SYS" 2>/dev/null
# The launcher is signed with scheme v2/v3 only (keytool sees v1 only): read the certificate from the signing block.
CERT_HEX=$(python3 -I tools/apk_cert.py "$APK")
[ ${#CERT_HEX} -gt 400 ] || { echo "no launcher certificate in $APK"; exit 1; }
grep -q "$CERT_HEX" "$TMP/mac.xml" || \
  sed "s|</policy>|<signer signature=\"$CERT_HEX\"><seinfo value=\"platform\"/></signer></policy>|" "$TMP/mac.xml" > "$TMP/mac.xml.new"
[ "$(grep -o "<seinfo value=\"platform\"/>" "$TMP/mac.xml.new" | wc -l | tr -d ' ')" = 2 ]
[ -f keys/ota.x509.pem ] || { echo "missing keys/ota.x509.pem (the OTA signing certificate)"; exit 1; }
rm -rf "$TMP/otacerts" && mkdir -p "$TMP/otacerts" && cp keys/ota.x509.pem "$TMP/otacerts/ember.x509.pem"
(cd "$TMP/otacerts" && rm -f ../otacerts.zip && zip -qX ../otacerts.zip ember.x509.pem)
printf 'u:object_r:mac_perms_file:s0\0' > "$TMP/ctx_mac"

cp "$ADBKEY" "$TMP/adb_keys"
cp "$APK" "$TMP/Ember.apk"
ASK=third_party/AnySoftKeyboard-1.12.7138.apk
(cd third_party && shasum -a 256 -c SHA256SUMS >/dev/null) || { echo "AnySoftKeyboard: checksum mismatch"; exit 1; }
cp privapp-permissions-ember-r1.xml "$TMP/privapp.xml"
cp default-permissions-ember-r1.xml "$TMP/defperm.xml"
# SELinux labels as stock images store them: NUL-terminated.
printf 'u:object_r:system_file:s0\0' > "$TMP/ctx_sys"
printf 'u:object_r:adb_keys_file:s0\0' > "$TMP/ctx_adb"

CTX_SYS='u:object_r:system_file:s0'
CTX_ADB='u:object_r:adb_keys_file:s0'
{
  for d in /system/app/RabbitLauncher:RabbitLauncher.apk /system/app/R1Browser:R1Browser.apk \
           /system/app/RabbitIme:RabbitIme.apk \
           /system/priv-app/Judy:Judy.apk /system/priv-app/R1SystemUpdater:R1SystemUpdater.apk; do
    dir=${d%%:*}; apk=${d#*:}
    echo "rm $dir/$apk"
    # oat/ dirs, if any, are removed by the cleanup pass below
    echo "rmdir $dir"
  done
  echo "mkdir /system/priv-app/Ember"
  echo "write $TMP/Ember.apk /system/priv-app/Ember/Ember.apk"
  echo "mkdir /system/app/AnySoftKeyboard"
  echo "write $ASK /system/app/AnySoftKeyboard/AnySoftKeyboard.apk"
  echo "rm /system/usr/keylayout/Generic.kl"
  echo "write $TMP/Generic.kl.new /system/usr/keylayout/Generic.kl"
  echo "write $TMP/adb_keys /adb_keys"
  echo "write $TMP/privapp.xml /system/etc/permissions/privapp-permissions-ember-r1.xml"
  echo "mkdir /system/etc/default-permissions"
  echo "write $TMP/defperm.xml /system/etc/default-permissions/ember-r1.xml"
  echo "rm /system/media/bootanimation.zip"
  echo "write $BR/bootanimation.zip /system/media/bootanimation.zip"
  echo "rm /system/media/shutdownanimation.zip"
  echo "write $BR/shutdownanimation.zip /system/media/shutdownanimation.zip"
  echo "rm /system/etc/selinux/plat_mac_permissions.xml"
  echo "write $TMP/mac.xml.new /system/etc/selinux/plat_mac_permissions.xml"
  echo "rm /system/etc/security/otacerts.zip"
  echo "write $TMP/otacerts.zip /system/etc/security/otacerts.zip"
} > "$TMP/cmds"

# Some app dirs carry oat/ subfolders: list and remove them first.
for d in /system/app/RabbitLauncher /system/app/R1Browser /system/app/RabbitIme /system/priv-app/Judy /system/priv-app/R1SystemUpdater; do
  "$E/debugfs" -R "rdump $d $TMP" "$SYS" 2>/dev/null || true
done
pre="$TMP/pre"; : > "$pre"
for top in RabbitLauncher R1Browser RabbitIme Judy R1SystemUpdater; do
  base=$( [ -d "$TMP/$top" ] && echo "$top" )
  [ -z "$base" ] && continue
  case $top in RabbitLauncher|R1Browser|RabbitIme) root=/system/app ;; *) root=/system/priv-app ;; esac
  (cd "$TMP" && find "$top" -mindepth 1 -depth) | while read -r rel; do
    [ "$(basename "$rel")" = "$top.apk" ] && [ "$(dirname "$rel")" = "$top" ] && continue
    if [ -d "$TMP/$rel" ]; then echo "rmdir $root/$rel"; else echo "rm $root/$rel"; fi
  done >> "$pre"
done
cat "$pre" "$TMP/cmds" > "$TMP/all"
"$E/debugfs" -w -f "$TMP/all" "$SYS" >/dev/null 2>"$TMP/debugfs.log" || { cat "$TMP/debugfs.log"; exit 1; }

# Owners, modes and SELinux labels for what we wrote.
{
  P=/system/etc/permissions/privapp-permissions-ember-r1.xml
  DP=/system/etc/default-permissions
  echo "set_inode_field $DP mode 040755"
  echo "set_inode_field $DP/ember-r1.xml mode 0100644"
  for p in $DP $DP/ember-r1.xml; do
    echo "set_inode_field $p uid 0"; echo "set_inode_field $p gid 0"; echo "ea_set -f $TMP/ctx_sys $p security.selinux"
  done
  for p in /system/priv-app/Ember /system/priv-app/Ember/Ember.apk /system/usr/keylayout/Generic.kl /adb_keys $P \
           /system/media/bootanimation.zip /system/media/shutdownanimation.zip; do
    echo "set_inode_field $p uid 0"; echo "set_inode_field $p gid 0"
  done
  echo "set_inode_field /system/priv-app/Ember mode 040755"
  for p in /system/app/AnySoftKeyboard /system/app/AnySoftKeyboard/AnySoftKeyboard.apk; do
    echo "set_inode_field $p uid 0"; echo "set_inode_field $p gid 0"; echo "ea_set -f $TMP/ctx_sys $p security.selinux"
  done
  echo "set_inode_field /system/app/AnySoftKeyboard mode 040755"
  echo "set_inode_field /system/app/AnySoftKeyboard/AnySoftKeyboard.apk mode 0100644"
  echo "set_inode_field /system/priv-app/Ember/Ember.apk mode 0100644"
  echo "set_inode_field /system/usr/keylayout/Generic.kl mode 0100644"
  echo "set_inode_field /adb_keys mode 0100644"
  echo "set_inode_field $P mode 0100644"
  echo "set_inode_field /system/media/bootanimation.zip mode 0100644"
  echo "set_inode_field /system/media/shutdownanimation.zip mode 0100644"
  for p in /system/priv-app/Ember /system/priv-app/Ember/Ember.apk /system/usr/keylayout/Generic.kl $P \
           /system/media/bootanimation.zip /system/media/shutdownanimation.zip; do
    echo "ea_set -f $TMP/ctx_sys $p security.selinux"
  done
  echo "ea_set -f $TMP/ctx_adb /adb_keys security.selinux"
  for p in /system/etc/selinux/plat_mac_permissions.xml /system/etc/security/otacerts.zip; do
    echo "set_inode_field $p uid 0"; echo "set_inode_field $p gid 0"; echo "set_inode_field $p mode 0100644"
  done
  echo "ea_set -f $TMP/ctx_mac /system/etc/selinux/plat_mac_permissions.xml security.selinux"
  echo "ea_set -f $TMP/ctx_sys /system/etc/security/otacerts.zip security.selinux"
} > "$TMP/attrs"
"$E/debugfs" -w -f "$TMP/attrs" "$SYS" >/dev/null 2>>"$TMP/debugfs.log"

# Name and version: ro.build.display.id is what Build.DISPLAY shows. The fingerprint stays stock
# (keystore and attestation key off it).
"$E/debugfs" -R "dump /system/build.prop $TMP/system.prop" "$SYS" 2>/dev/null
grep -q "^ro.build.display.id=rabbit_OS_v2.3.1" "$TMP/system.prop"
sed -E "s/^ro.build.display.id=.*/ro.build.display.id=EMBER $VERSION (rabbit_OS v2.3.1)/" "$TMP/system.prop" > "$TMP/system.prop.new"
printf '\n# EMBER\nro.ember.version=%s\nro.ember.base=rabbit_OS_v2.3.1_20260910192308\n' "$VERSION" >> "$TMP/system.prop.new"
printf 'rm /system/build.prop\nwrite %s /system/build.prop\nset_inode_field /system/build.prop mode 0100600\nset_inode_field /system/build.prop uid 0\nset_inode_field /system/build.prop gid 0\nea_set -f %s /system/build.prop security.selinux\n' \
  "$TMP/system.prop.new" "$TMP/ctx_sys" > "$TMP/sysprop"
"$E/debugfs" -w -f "$TMP/sysprop" "$SYS" >/dev/null 2>>"$TMP/debugfs.log"

# Telephony overlay (overlay/): SMS and calls on (Rabbit's own overlay turns both off), the launcher the default
# SMS app and dialer. Static, priority 10 over Rabbit's 1; framework-res declares no overlayables, so any
# preinstalled overlay may set these.
overlay/build.sh >/dev/null 2>&1
printf 'write %s /overlay/EmberTelephony.apk\nset_inode_field /overlay/EmberTelephony.apk mode 0100644\nset_inode_field /overlay/EmberTelephony.apk uid 0\nset_inode_field /overlay/EmberTelephony.apk gid 0\nea_set -f %s /overlay/EmberTelephony.apk security.selinux\n' \
  overlay/out/EmberTelephony.apk "$TMP/ctx_sys" > "$TMP/overlay"
"$E/debugfs" -w -f "$TMP/overlay" "$PROD" >/dev/null 2>>"$TMP/debugfs.log"

# adb on at boot (vendor sets persist.sys.usb.config=none; product props load after vendor).
"$E/debugfs" -R "dump /etc/build.prop $TMP/product.prop" "$PROD" 2>/dev/null
# Rabbit's "CUA" USB mode (HID keyboard/mouse + WebUSB, no adb) hijacks sys.usb.state=none during the
# boot-time USB reconfiguration (vendor init.mt6765.usb.rc) — so turn CUA off; product props override vendor.
grep -vE "^(persist.sys.usb.config|ro.vendor.cua.enable)=" "$TMP/product.prop" > "$TMP/product.prop.new"
printf '\n# EMBER: adb with the key in /adb_keys only (ro.adb.secure=1 in system)\npersist.sys.usb.config=mtp,adb\nro.vendor.cua.enable=0\n' >> "$TMP/product.prop.new"
printf 'rm /etc/build.prop\nwrite %s /etc/build.prop\nset_inode_field /etc/build.prop mode 0100644\nset_inode_field /etc/build.prop uid 0\nset_inode_field /etc/build.prop gid 0\nea_set -f %s /etc/build.prop security.selinux\n' \
  "$TMP/product.prop.new" "$TMP/ctx_sys" > "$TMP/prod"
"$E/debugfs" -w -f "$TMP/prod" "$PROD" >/dev/null 2>>"$TMP/debugfs.log"

"$E/e2fsck" -fy "$SYS" >/dev/null || true
"$E/e2fsck" -fn "$SYS" >/dev/null
"$E/e2fsck" -fn "$PROD" >/dev/null
(cd "$OUT" && shasum -a 256 system_a.img product_a.img logo.bin > SHA256SUMS)
echo "$VERSION" > "$OUT/VERSION"
echo "ok: EMBER $VERSION → $OUT"; cat "$OUT/SHA256SUMS"
