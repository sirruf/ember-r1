#!/bin/bash
# EMBER flashing for the Rabbit R1, one step per call. Run by the device's owner only; every write checks state first.
#
#   image/flash.sh check     read-only: fastboot sees the R1, bootloader unlocked, current slot = a
#   image/flash.sh vbmeta    stock vbmeta_a (from the dump) with verity/verification disabled, EMBER logo → fastbootd
#   image/flash.sh system    in fastbootd: drop *_a-cow, flash our system_a + product_a, reboot
#   image/flash.sh restore   back to stock: dump's system_a/product_a, stock vbmeta_a (verification on) and logo
#
# Before: OS3 settings → r1 → developer mode → device modification → unlock, then the Rabbit Flash Tool
# (https://rabbit-hmi-oss.github.io/flashing/) "Enter Fastboot Mode" and `fastboot flashing unlock`. That wipes user data.
set -euo pipefail
cd "$(dirname "$0")"
DUMP=${DUMP:?set DUMP to the folder with your own rabbit_OS partition dump (docs/building-the-image.md)}
OUT=${OUT:-work/out}   # OUT=work/out-gsi for EMBER 0.2 (build_system_gsi.sh)
FB=${FB:-fastboot}

var() { $FB getvar "$1" 2>&1 | awk -F': ' -v k="$1" '$1==k {print $2; exit}' | tr -d '\r '; }

need_device() {
  local n; n=$($FB devices | grep -c fastboot || true)
  [ "$n" = 1 ] || { echo "need exactly one device in fastboot, found: $n"; exit 1; }
}

case "${1:-}" in
  check)
    need_device
    echo "product:      $(var product)"
    echo "unlocked:     $(var unlocked)"
    echo "current-slot: $(var current-slot)"
    echo "is-userspace: $(var is-userspace)"
    echo "max-download: $(var max-download-size)"
    ;;
  vbmeta)
    need_device
    [ "$(var unlocked)" = yes ] || { echo "the bootloader is not unlocked"; exit 1; }
    [ "$(var current-slot)" = a ] || { echo "the active slot is not a"; exit 1; }
    [ "$(var is-userspace)" != yes ] || { echo "this is fastbootd: vbmeta is written from the bootloader (fastboot reboot bootloader)"; exit 1; }
    (cd "$OUT" && shasum -a 256 -c SHA256SUMS)
    $FB --disable-verity --disable-verification flash vbmeta_a "$DUMP/vbmeta_a.bin"
    $FB flash logo "$OUT/logo.bin"
    $FB reboot fastboot
    echo "ok: vbmeta_a written, the R1 reboots into fastbootd. Next: image/flash.sh system"
    ;;
  system)
    need_device
    [ "$(var is-userspace)" = yes ] || { echo "needs fastbootd: fastboot reboot fastboot"; exit 1; }
    [ "$(var current-slot)" = a ] || { echo "the active slot is not a"; exit 1; }
    (cd "$OUT" && shasum -a 256 -c SHA256SUMS)
    for c in system_a-cow product_a-cow vendor_a-cow; do $FB delete-logical-partition "$c" 2>/dev/null || true; done
    $FB -S 64M flash system_a "$OUT/system_a.img"   # 256 MB pieces drop the R1's USB link now and then
    [ ! -f "$OUT/product_a.img" ] || $FB flash product_a "$OUT/product_a.img"   # EMBER 0.2 published: system only
    $FB reboot
    echo "ok: the R1 reboots into EMBER. The first boot takes longer. Then: adb devices"
    ;;
  restore)
    need_device
    if [ "$(var is-userspace)" = yes ]; then
      $FB flash system_a work/system_a.img
      $FB flash product_a work/product_a.img
      $FB reboot bootloader
      echo "system and product are stock. Now once more: image/flash.sh restore (from the bootloader) to restore vbmeta"
    else
      $FB flash vbmeta_a "$DUMP/vbmeta_a.bin"
      $FB flash logo "$DUMP/logo.bin"
      echo "vbmeta_a and logo are stock. If system is still EMBER: fastboot reboot fastboot, then image/flash.sh restore"
    fi
    ;;
  *) sed -n '2,12p' "$0"; exit 1 ;;
esac
