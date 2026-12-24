#!/bin/bash
# The published EMBER system image: work/out-gsi/system_a.img (built by build_system_gsi.sh with no adb key, no OTA
# certificate of ours, no dump and no product) → work/release/ember-system.img.zst + .sha256, the two assets
# image/install.sh downloads from the latest GitHub release. Refuses an image that carries anything personal.
set -euo pipefail
cd "$(dirname "$0")"
IN=work/out-gsi; R=work/release
D=$(brew --prefix e2fsprogs)/sbin/debugfs
(cd "$IN" && shasum -a 256 -c SHA256SUMS >/dev/null)
[ ! -f "$IN/product_a.img" ] && [ ! -f "$IN/logo.bin" ] || { echo "$IN has product_a.img or logo.bin: build with PRODUCT= DUMP="; exit 1; }
"$D" -R "stat /adb_keys" "$IN/system_a.img" 2>/dev/null | grep -q "Type: symlink" || { echo "the image trusts an adb key: build with ADBKEY="; exit 1; }
"$D" -R "cat /system/etc/security/otacerts.zip" "$IN/system_a.img" 2>/dev/null > "$IN/.otacerts.zip"
! unzip -l "$IN/.otacerts.zip" | grep -q "ember.x509.pem" || { rm -f "$IN/.otacerts.zip"; echo "the image has our OTA certificate: build with OTA_CERT="; exit 1; }
rm -f "$IN/.otacerts.zip"
mkdir -p "$R"
zstd -19 -T0 -f -q "$IN/system_a.img" -o "$R/ember-system.img.zst"
(cd "$R" && shasum -a 256 ember-system.img.zst > ember-system.img.zst.sha256)
cp "$IN/VERSION" "$R/VERSION"
echo "ok: EMBER $(cat "$R/VERSION") → $R"; ls -l "$R"
