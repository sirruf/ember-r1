#!/bin/bash
# Build a signed EMBER OTA payload (full, every slot-B partition) from work/out and the OS3 dump.
#   image/ota_build.sh   → releases/os/ember-<version>/payload.bin + payload_properties.txt
# Then publish it on your server: docs/building-the-image.md, step 6
#
# The generator (AOSP delta_generator, Android 13) runs in the ember-otagen Linux container (ota/Dockerfile).
# The private key stays on this Mac: the container gives out two SHA-256 digests, openssl signs them here,
# the container puts the signatures in, checks them with update_engine's own verifier and the public cert,
# then rebuilds every partition from the payload and compares it byte for byte with the staged image.
set -euo pipefail
cd "$(dirname "$0")"
ROOT=$(cd .. && pwd)
IMG=ember-otagen:1
KEY=keys/ota.key
CERT=keys/ota.x509.pem
OSSL=/opt/homebrew/opt/openssl@3/bin/openssl
[ -x "$OSSL" ] || OSSL=openssl
"$OSSL" version | grep -q '^OpenSSL 3' || { echo "needs OpenSSL 3 (brew install openssl@3)"; exit 1; }
[ -r "$KEY" ] || { echo "missing $KEY"; exit 1; }

VER=$(cat work/out/VERSION)
JOB=$PWD/work/ota
DEST=$ROOT/releases/os/ember-$VER
[ ! -e "$DEST/payload.bin" ] || { echo "$DEST already exists"; exit 1; }
RUN=(container run --rm --platform linux/amd64 -c "$(sysctl -n hw.ncpu)" -m 12g
     -v "$JOB/stage:/work/stage:ro" -v "$JOB/out:/work/out" -v "$PWD/$CERT:/work/ota.x509.pem:ro" "$IMG")

container image inspect "$IMG" >/dev/null 2>&1 \
  || container build --platform linux/amd64 -t "$IMG" "$ROOT/ota"

clean() {  # only what this script writes into the job folder
  rm -f "$JOB"/stage/*.img "$JOB"/stage/stage.json "$JOB"/stage/dynamic_partitions_info.txt \
        "$JOB"/out/* "$JOB"/*.log
  rmdir "$JOB/stage" "$JOB/out" "$JOB" 2>/dev/null || true
}

echo "1/5 slot B images"
clean; mkdir -p "$JOB/out"
python3 -I ota_stage.py "$JOB/stage"

echo "2/5 payload (a few minutes)"
"${RUN[@]}" generate > "$JOB/generate.log" 2>&1 || { tail -20 "$JOB/generate.log"; exit 1; }
grep -q "Target build supports VABC" "$JOB/generate.log" || { echo "the generator did not enable VABC"; exit 1; }

echo "3/5 signing"
for f in payload metadata; do
  "$OSSL" pkeyutl -sign -inkey "$KEY" -pkeyopt digest:sha256 -in "$JOB/out/$f.hash" -out "$JOB/out/$f.sig"
done

echo "4/5 signatures into the payload, checked with the certificate"
"${RUN[@]}" insert > "$JOB/insert.log" 2>&1 || { tail -20 "$JOB/insert.log"; exit 1; }
[ "$(grep -c 'Verified correct signature 1 out of 1' "$JOB/insert.log")" = 2 ] \
  || { echo "the signatures did not verify"; tail -20 "$JOB/insert.log"; exit 1; }

echo "5/5 payload back into partitions, compared with the images"
"${RUN[@]}" verify > "$JOB/verify.log" 2>&1 || { tail -5 "$JOB/verify.log"; exit 1; }
grep -q "^verify: ok" "$JOB/verify.log"

mkdir -p "$DEST"
mv "$JOB/out/payload.bin" "$JOB/out/payload_properties.txt" "$DEST/"
cp "$JOB/stage/stage.json" "$DEST/"
chmod 644 "$DEST"/*   # the container writes 600; the server reads the payload as another user
(cd "$DEST" && shasum -a 256 payload.bin payload_properties.txt > SHA256SUMS)
clean
echo "ok: EMBER $VER → $DEST ($(du -h "$DEST/payload.bin" | cut -f1))"
echo "next: publish $DEST on your server (r1-server os publish)"
