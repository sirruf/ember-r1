#!/bin/bash
# EMBER OTA generator, runs inside the otagen container. /work is the mounted job folder:
#   /work/stage    images from image/ota_stage.py (<partition>.img, stage.json, dynamic_partitions_info.txt)
#   /work/out      payload files
# The private key never enters the container: `hash` writes the two digests,
# the Mac signs them, `insert` puts the signatures in and checks them with the public cert.
#
#   otagen generate   full payload (unsigned) + payload.hash, metadata.hash
#   otagen insert     payload.sig + metadata.sig -> payload.bin, checked against /work/ota.x509.pem
#   otagen verify     paycheck: structure, signatures, and every partition rebuilt from the payload
#                     must equal the staged image byte for byte
set -euo pipefail

STAGE=/work/stage
OUT=/work/out
SIG_SIZE=512   # RSA-4096
cd /work
mkdir -p "$OUT"

parts() { python3 -c 'import json; print(" ".join(json.load(open("/work/stage/stage.json"))["partitions"]))'; }

generate() {
  local names="" images="" p
  for p in $(parts); do
    names+="${names:+:}$p"
    images+="${images:+:}$STAGE/$p.img"
  done
  # must be newer than ro.build.date.utc of the running build, or update_engine refuses (error 51)
  local ts=${MAX_TIMESTAMP:-$(date +%s)}
  rm -f "$OUT"/payload*.bin "$OUT"/*.hash "$OUT"/*.sig "$OUT"/payload_properties.txt
  delta_generator \
    --out_file="$OUT/payload.unsigned.bin" \
    --partition_names="$names" \
    --new_partitions="$images" \
    --dynamic_partition_info_file="$STAGE/dynamic_partitions_info.txt" \
    --major_version=2 \
    --max_timestamp="$ts"
  delta_generator \
    --in_file="$OUT/payload.unsigned.bin" \
    --signature_size="$SIG_SIZE" \
    --out_hash_file="$OUT/payload.hash" \
    --out_metadata_hash_file="$OUT/metadata.hash"
  echo "$ts" > "$OUT/max_timestamp"
  ls -l "$OUT"
}

insert() {
  for f in payload.sig metadata.sig; do
    [ "$(stat -c %s "$OUT/$f")" = "$SIG_SIZE" ] || { echo "$f: must be $SIG_SIZE bytes"; exit 1; }
  done
  delta_generator \
    --in_file="$OUT/payload.unsigned.bin" \
    --signature_size="$SIG_SIZE" \
    --payload_signature_file="$OUT/payload.sig" \
    --metadata_signature_file="$OUT/metadata.sig" \
    --out_file="$OUT/payload.bin"
  openssl x509 -in /work/ota.x509.pem -pubkey -noout > "$OUT/ota.pub.pem"
  # update_engine checks with the cert from otacerts.zip; this is the same check, off the device
  delta_generator --in_file="$OUT/payload.bin" --public_key="$OUT/ota.pub.pem" --public_key_version=2
  delta_generator --in_file="$OUT/payload.bin" --properties_file="$OUT/payload_properties.txt"
  cat "$OUT/payload_properties.txt"
}

verify() {
  local names="" dsts="" p
  for p in $(parts); do
    names+="${names:+ }$p"
    dsts+="${dsts:+ }$STAGE/$p.img"
  done
  python3 /opt/aosp/payload_info.py "$OUT/payload.bin"
  # -c: full check (operations, extents, hashes); --dst_part_paths: apply the payload to temp
  # files and compare each byte with the staged image. No -k: paycheck only knows RSA-2048
  # signatures (checker.py:519); `insert` already checked ours with update_engine's own verifier.
  # shellcheck disable=SC2086
  python3 /opt/aosp/paycheck.py -c -t full -d payload-sig "$OUT/payload.bin" \
    --part_names $names --dst_part_paths $dsts
  echo "verify: ok"
}

case "${1:-}" in
  generate) generate ;;
  insert) insert ;;
  verify) verify ;;
  *) echo "usage: otagen generate|insert|verify"; exit 2 ;;
esac
