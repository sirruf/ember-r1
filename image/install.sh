#!/bin/bash
# EMBER on your Rabbit R1, start to finish: checks, the system image, flashing. It stops and asks before every write.
#
# EMBER 0.2 (Android 16, built on a LineageOS GSI): no dump of your R1 is needed.
#   image/install.sh            get the system image (or use the one you built), then flash it
#   image/install.sh doctor     only check the tools for getting and flashing the image
#   image/install.sh doctor build   also the tools for building the image yourself
#   image/install.sh get        only download the system image of the newest release that has one, checked by its
#                               .sha256 (no device needed)
#   image/install.sh build      build the system image yourself from the GSI and the launcher (build_system_gsi.sh)
#   image/install.sh flash      flash the image you got or built (asks before every write)
#
# EMBER 0.1 (rabbit_OS v2.3.1 base), the old way, from your own R1's dump: image/install.sh 0.1 [doctor|build|flash]
#
# Settings (environment):
#   SYSTEM=/path/to/system.img  flash this system image instead of the one got or built
#   APK=/path/to/launcher.apk   for build: the launcher to build in; default: your own release build if there is
#                               one, otherwise the latest release from GitHub (checked by its .sha256)
#   VERSION=0.2.0               for build: the system image version
#   DUMP=/path/to/partitions    for 0.1 only: your own R1's full dump (mtkclient), see docs/building-the-image.md
#
# Read docs/installing.md first: unlocking voids the R1's warranty for good and erases the device.
set -euo pipefail
cd "$(dirname "$0")"
if [ "${1:-}" = 0.1 ]; then LEGACY=1; shift; else LEGACY=0; fi
VERSION=${VERSION:-$([ "$LEGACY" = 1 ] && echo 0.1.0 || echo 0.2.0)}
REPO=sirruf/ember-r1
REPO_RELEASES=https://github.com/$REPO/releases/latest/download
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

# ---- EMBER 0.2 -------------------------------------------------------------------------------------------------
GSI_OUT=work/out-gsi
GOT=work/download/ember-system.img

doctor2() {
  say "1/3 Tools"
  MISSING=0
  for t in adb fastboot python3 curl shasum zstd; do command -v "$t" >/dev/null && ok "$t" || bad "$t"; done
  if [ "${1:-}" = build ]; then
    for t in uv 7z zip openssl; do command -v "$t" >/dev/null && ok "$t" || bad "$t"; done
    if command -v brew >/dev/null && [ -x "$(brew --prefix e2fsprogs 2>/dev/null)/sbin/debugfs" ]; then ok "e2fsprogs"; else bad "e2fsprogs (brew install e2fsprogs)"; fi
    SDK=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Library/Android/sdk}}
    ls -d "$SDK"/build-tools/*/ >/dev/null 2>&1 && ok "Android SDK build-tools" || bad "Android SDK build-tools (ANDROID_HOME)"
    [ -f third_party/AnySoftKeyboard-1.12.7138.apk ] && ok "keyboard APK" || bad "keyboard APK: python3 tools/fetch_assets.py --image --no-voices"
  fi
  [ "$MISSING" = 0 ] || die "Install what is missing above (macOS: brew install android-platform-tools zstd), then run image/install.sh again."
}

get() {
  doctor2
  say "2/3 The system image"
  mkdir -p "$DL"
  # Not every release carries a system image (launcher-only releases don't): take the newest one that does.
  local tag
  tag=$(curl -fsSL "https://api.github.com/repos/$REPO/releases?per_page=50" | python3 -I -c '
import json, sys
for r in json.load(sys.stdin):
    names = {a["name"] for a in r.get("assets", [])}
    if not r.get("draft") and not r.get("prerelease") and {"ember-system.img.zst", "ember-system.img.zst.sha256"} <= names:
        print(r["tag_name"]); break
') || die "could not list the releases of $REPO on GitHub"
  [ -n "$tag" ] || die "no release of $REPO has a system image yet: build it yourself with image/install.sh build"
  local url=https://github.com/$REPO/releases/download/$tag
  echo "   downloading the EMBER system from release $tag (about 1 GB)…"
  curl -fL --progress-bar -o "$DL/ember-system.img.zst" "$url/ember-system.img.zst" || die "download failed: build it yourself with image/install.sh build"
  curl -fsSL -o "$DL/ember-system.img.zst.sha256" "$url/ember-system.img.zst.sha256" || die "no checksum for the download"
  (cd "$DL" && shasum -a 256 -c ember-system.img.zst.sha256) || die "the download does not match its checksum"
  zstd -d -f -q "$DL/ember-system.img.zst" -o "$GOT"
  ok "$GOT"
}

build2() {
  doctor2 build
  apk
  say "2/3 Building the system image ($VERSION) from the GSI"
  VERSION=$VERSION APK=$(cd "$(dirname "$APK")" && pwd)/$(basename "$APK") ./build_system_gsi.sh
  ok "$GSI_OUT/system_a.img"
}

fbvar() { fastboot getvar "$1" 2>&1 | awk -F': ' -v k="$1" '$1==k{print $2}' | tr -d '\r '; }

flash2() {
  local img=${SYSTEM:-}
  if [ -z "$img" ]; then
    if [ -f "$GSI_OUT/system_a.img" ] && { [ ! -f "$GOT" ] || [ "$GSI_OUT/system_a.img" -nt "$GOT" ]; }; then
      (cd "$GSI_OUT" && shasum -a 256 -c SHA256SUMS >/dev/null) || die "$GSI_OUT does not match its checksums: build again."
      img=$GSI_OUT/system_a.img
    elif [ -f "$GOT" ]; then img=$GOT
    else die "No system image: run image/install.sh get (or build) first."; fi
  fi
  [ -f "$img" ] || die "SYSTEM=$img does not exist"
  say "3/3 Flashing $img"
  printf '%s\n' \
    "   Before this: developer mode and an unlocked bootloader, the official way. That permanently voids the R1's" \
    "   warranty and erases the device. Rabbit's steps: https://www.rabbit.tech/support/article/unlock-bootloader-rabbit-r1" \
    "   Coming from rabbitOS or EMBER 0.1, everything on the R1 is erased once more: Android 16 cannot use their data."
  ask "Is your R1's bootloader unlocked, and do you want to put EMBER on it now?" || die "Stopped. Nothing was written."
  if ! fastboot devices | grep -q .; then   # not yet in fastboot (getvar would wait for a device)
    if [ "$(uname)" = Darwin ]; then
      echo "   Power the R1 off, then plug it in when asked."
      python3 enter_fastboot.py
    else
      echo "   Put the R1 into fastboot with the Rabbit R1 Flash Tool (https://rabbit-hmi-oss.github.io/flashing/), then press Enter."
      read -r _
    fi
  fi
  [ "$(fastboot devices | wc -l | tr -d ' ')" = 1 ] || die "fastboot must see exactly one device. Nothing was written."
  [ "$(fbvar unlocked)" = yes ] || die "The bootloader is not unlocked. Nothing was written."
  local slot; slot=$(fbvar current-slot)
  [ "$slot" = a ] || [ "$slot" = b ] || die "Unknown active slot «$slot». Nothing was written."
  ok "unlocked, active slot $slot"

  python3 -I tools/vbmeta_disabled.py work/vbmeta_disabled.img
  ask "Write vbmeta_$slot (verification off, so the R1 boots a system Rabbit did not sign)?" || die "Stopped. Nothing was written."
  fastboot --disable-verity --disable-verification flash "vbmeta_$slot" work/vbmeta_disabled.img
  fastboot reboot fastboot
  echo "   waiting for fastbootd…"
  wait_fastbootd || die "The R1 did not come back in fastbootd. Check the cable, then run image/install.sh flash again."

  ask "Write the EMBER system to system_$slot now?" || die "Stopped after vbmeta. To go back: Rabbit's Flash Tool → Flash Stock ROM."
  for c in "system_$slot-cow" "product_$slot-cow" "vendor_$slot-cow"; do fastboot delete-logical-partition "$c" >/dev/null 2>&1 || true; done
  # 64 MB pieces: with fastbootd's default 256 MB ones, the R1's USB link drops now and then mid-write.
  local n=0
  until fastboot -S 64M flash "system_$slot" "$img"; do
    n=$((n+1)); [ $n -lt 3 ] || die "Writing system failed 3 times. The R1 stays in fastbootd: check the cable (no hub), then run image/install.sh flash again, or go back with Rabbit's Flash Tool."
    echo "   the write failed; trying again in 10 s…"; sleep 10
  done
  if ask "Erase the R1's data now? Needed when coming from rabbitOS or EMBER 0.1; answer n when updating EMBER 0.2."; then
    fastboot erase userdata
    fastboot erase md_udc
  fi
  fastboot reboot
  say "Done"
  printf '%s\n' \
    "   The first boot takes a few minutes: the R1 logo with «Orange State» (the unlocked bootloader), then EMBER." \
    "   Then pair the R1 with your server (docs/server.md)." \
    "   To go back to stock: Rabbit's Flash Tool → Flash Stock ROM (https://rabbit-hmi-oss.github.io/flashing/)."
}

if [ "$LEGACY" = 1 ]; then
  case "${1:-all}" in
    doctor) doctor ;;
    build)  build ;;
    flash)  flash ;;
    all)    build; flash ;;
    *) sed -n '2,21p' "$0"; exit 1 ;;
  esac
else
  case "${1:-all}" in
    doctor) doctor2 "${2:-}" ;;
    get)    get ;;
    build)  build2 ;;
    flash)  doctor2; flash2 ;;
    all)    if [ -f "$GSI_OUT/system_a.img" ] || [ -f "$GOT" ] || [ -n "${SYSTEM:-}" ]; then doctor2; else get; fi; flash2 ;;
    *) sed -n '2,21p' "$0"; exit 1 ;;
  esac
fi
