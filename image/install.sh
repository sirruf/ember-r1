#!/bin/bash
# EMBER on your Rabbit R1, start to finish: checks, keys, the launcher APK, the system image, flashing.
# It calls the step scripts (build_system.sh, flash.sh, …) and stops before anything that writes to the device.
#
#   image/install.sh            all steps in order; safe to run again, finished steps are skipped
#   image/install.sh doctor     only check the tools, the dump and the keys
#   image/install.sh build      up to the built image (no device needed)
#   image/install.sh flash      flash the built image (asks before every write)
#
# Settings (environment):
#   DUMP=/path/to/partitions    your own R1's full dump (mtkclient), required: see docs/building-the-image.md
#   APK=/path/to/launcher.apk   the launcher to build in; default: your own release build if there is one,
#                               otherwise the latest release from GitHub (checked by its .sha256)
#   VERSION=0.1.0               the system image version
#
# Read docs/building-the-image.md first: unlocking voids the R1's warranty for good and erases the device.
set -euo pipefail
cd "$(dirname "$0")"
VERSION=${VERSION:-0.1.0}
REPO_RELEASES=https://github.com/sirruf/ember-r1/releases/latest/download
LOCAL_APK=../launcher/app/build/outputs/apk/release/app-release.apk
DL=work/download

say()  { printf '\n\033[1m== %s\033[0m\n' "$*"; }
ok()   { printf '   ok   %s\n' "$*"; }
bad()  { printf '   MISSING %s\n' "$*"; MISSING=1; }
ask()  { local a; read -r -p "   $1 [y/N] " a; [ "$a" = y ] || [ "$a" = Y ]; }
die()  { printf '\n   %s\n' "$*" >&2; exit 1; }

doctor() {
  say "1/6 Tools"
  MISSING=0
  for t in adb fastboot python3 openssl uv zip shasum curl; do command -v "$t" >/dev/null && ok "$t" || bad "$t"; done
  if command -v brew >/dev/null && [ -x "$(brew --prefix e2fsprogs 2>/dev/null)/sbin/debugfs" ]; then ok "e2fsprogs"; else bad "e2fsprogs (brew install e2fsprogs)"; fi
  SDK=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Library/Android/sdk}}
  ls -d "$SDK"/build-tools/*/ >/dev/null 2>&1 && ok "Android SDK build-tools" || bad "Android SDK build-tools (ANDROID_HOME)"
  JH=${JAVA_HOME:-"$HOME/Applications/Android Studio.app/Contents/jbr/Contents/Home"}
  [ -x "$JH/bin/java" ] || command -v java >/dev/null && ok "Java" || bad "Java 17+ (JAVA_HOME)"
  [ -f third_party/AnySoftKeyboard-1.12.7138.apk ] && ok "keyboard APK" || bad "keyboard APK: python3 tools/fetch_assets.py --image --no-voices"

  say "2/6 Your R1's dump"
  if [ -z "${DUMP:-}" ]; then
    bad "DUMP is not set"
    cat <<'EOF'
   Make a full dump of your own R1 first, on rabbitOS v2.3.1, with mtkclient (https://github.com/bkerler/mtkclient):
       python3 mtk.py rl /path/to/r1-dump/partitions
   then: export DUMP=/path/to/r1-dump/partitions
   Keep it safe and private: it holds your IMEI and calibration, and it is your way back to stock.
EOF
  else
    for f in super.bin vbmeta_a.bin logo.bin; do [ -f "$DUMP/$f" ] && ok "$DUMP/$f" || bad "$DUMP/$f"; done
  fi

  say "3/6 Keys"
  [ -f keys/ota.key ] && ok "OTA key (image/keys/ota.key)" || printf '   will be made: image/keys/ota.key (back it up afterwards)\n'
  [ "$MISSING" = 0 ] || die "Fix what is missing above, then run image/install.sh again."
}

keys() {
  if [ ! -f keys/ota.key ]; then
    say "3/6 Making your OTA key"
    mkdir -p keys
    openssl req -x509 -newkey rsa:4096 -nodes -days 10000 -subj "/CN=EMBER OTA" \
      -keyout keys/ota.key -out keys/ota.x509.pem 2>/dev/null
    chmod 600 keys/ota.key
    ok "image/keys/ota.key: back up the whole image/keys folder; your R1 accepts system updates signed only with it"
  fi
}

apk() {
  say "4/6 The launcher"
  if [ -n "${APK:-}" ]; then
    [ -f "$APK" ] || die "APK=$APK does not exist"
  elif [ -f "$LOCAL_APK" ]; then
    APK=$LOCAL_APK
  else
    mkdir -p "$DL"
    echo "   downloading the latest release from GitHub…"
    curl -fL --progress-bar -o "$DL/ember-launcher.apk" "$REPO_RELEASES/ember-launcher.apk" || die "download failed: build it yourself (docs/building-the-launcher.md) and set APK="
    curl -fsSL -o "$DL/ember-launcher.apk.sha256" "$REPO_RELEASES/ember-launcher.apk.sha256" || die "no checksum for the download"
    (cd "$DL" && shasum -a 256 -c ember-launcher.apk.sha256) || die "the download does not match its checksum"
    APK=$DL/ember-launcher.apk
  fi
  ok "$APK"
  export APK
}

build() {
  doctor
  keys
  apk
  say "5/6 Building the system image ($VERSION)"
  overlay/build.sh
  VERSION=$VERSION APK=$(cd "$(dirname "$APK")" && pwd)/$(basename "$APK") ./build_system.sh
  ok "work/out: system_a.img, product_a.img, logo.bin, SHA256SUMS"
}

wait_fastbootd() {
  for _ in $(seq 1 60); do
    [ "$(fastboot getvar is-userspace 2>&1 | awk -F': ' '$1=="is-userspace"{print $2}' | tr -d '\r ')" = yes ] && return 0
    sleep 2
  done
  return 1
}

flash() {
  [ -f work/out/SHA256SUMS ] || die "No built image: run image/install.sh build first."
  (cd work/out && shasum -a 256 -c SHA256SUMS >/dev/null) || die "work/out does not match its checksums: build again."
  : "${DUMP:?set DUMP to the dump of your R1: flashing writes its vbmeta}"
  say "6/6 Flashing"
  cat <<'EOF'
   Before this: developer mode and an unlocked bootloader, the official way. That permanently voids the R1's
   warranty and erases the device. Rabbit's steps: https://www.rabbit.tech/support/article/unlock-bootloader-rabbit-r1
EOF
  ask "Is your R1's bootloader unlocked, and do you want to put EMBER on it now?" || die "Stopped. Nothing was written."
  if [ "$(uname)" = Darwin ]; then
    echo "   Power the R1 off, then plug it in when asked."
    python3 enter_fastboot.py
  else
    echo "   Put the R1 into fastboot with the Rabbit R1 Flash Tool (https://rabbit-hmi-oss.github.io/flashing/), then press Enter."
    read -r _
  fi
  ./flash.sh check
  ask "Write vbmeta (verification off) and the EMBER logo now?" || die "Stopped. Nothing was written."
  ./flash.sh vbmeta
  echo "   waiting for fastbootd…"
  wait_fastbootd || die "The R1 did not come back in fastbootd. Check the cable, then run: image/flash.sh system"
  ask "Write the EMBER system (system_a, product_a) now?" || die "Stopped after vbmeta. To go back: image/flash.sh restore"
  ./flash.sh system
  say "Done"
  cat <<'EOF'
   The first boot takes a few minutes. Then pair the R1 with your server (docs/server.md).
   To go back to stock: image/flash.sh restore, or Rabbit's Flash Tool → Flash Stock ROM.
EOF
}

case "${1:-all}" in
  doctor) doctor ;;
  build)  build ;;
  flash)  flash ;;
  all)    build; flash ;;
  *) sed -n '2,17p' "$0"; exit 1 ;;
esac
