# Building and flashing the EMBER 0.1 image

> **This page is about EMBER 0.1**, the system built from a dump of rabbitOS v2.3.1 (Android 13), and its
> over-the-air updates. For EMBER 0.2 (Android 16), which needs no dump and has a ready-made image, read
> [installing.md](installing.md). The commands below use `image/install.sh 0.1`.

> **Read this whole page before you write anything to a device.** Flashing replaces your R1's system with
> software nobody supports. The restore path below has worked, but it depends on the dump you make in step 1.
> Keep that dump somewhere safe: it holds your device's IMEI, calibration and keys, so never share or publish it.

## The quick way

`image/install.sh` runs the steps below in order: it checks the tools and your dump, makes your keys, takes the
launcher, builds the image and flashes it. It stops and asks before every write to the device:

```sh
export DUMP=/path/to/your-r1-dump/partitions
image/install.sh 0.1 doctor    # read-only check
image/install.sh 0.1 build     # up to work/out, no device needed
image/install.sh 0.1 flash     # needs the unlocked R1; asks before each write
```

The launcher comes from `APK=` if you set it, then from your own release build, then from the latest
[release](https://github.com/sirruf/ember-r1/releases), checked against its `.sha256`. The image gives the
launcher's signing certificate platform rights, because system updates need them. So with the released APK,
your R1 trusts the EMBER release key for launcher updates. Build and sign your own launcher if you would rather
trust only yourself.

The rest of this page is what the script does, step by step.

## What changes and what doesn't

EMBER keeps Rabbit's kernel, vendor, boot, modem and firmware partitions, and modifies only `system_a` and
`product_a` (plus `vbmeta_a` with verification off, and the boot logo). See the header of `image/build_system.sh`
for the exact list and [architecture.md](architecture.md) for why.

The scripts were written on macOS (Apple silicon). They use BSD `sed -i ''`, Homebrew paths and Apple's
`container` CLI. On Linux, replace `container` with `docker` and the `sed -i ''` calls with `sed -i`.

## Tools

- Android platform-tools (`adb`, `fastboot`), the Android SDK build-tools (for the overlay)
- `brew install e2fsprogs openssl@3 uv`, Python 3
- [mtkclient](https://github.com/bkerler/mtkclient) for the full dump
- Apple's `container` CLI (or Docker) for the OTA generator
- The launcher's **release** APK, built with your release key ([building-the-launcher.md](building-the-launcher.md))
- `python3 tools/fetch_assets.py --image` (AnySoftKeyboard for the image)

## 1. Dump the stock device

Do this before anything else, on rabbit_OS v2.3.1. mtkclient reads the flash through the MT6765 boot ROM:

```sh
python3 mtk.py rl /path/to/r1-dump/partitions   # every partition as <name>.bin
```

The scripts need `super.bin`, `vbmeta_a.bin` and `logo.bin`. An OTA build also reads the slot-A firmware
(`lk_a.bin`, `_emmc_boot1.bin`, …). Point the scripts at the folder:

```sh
export DUMP=/path/to/r1-dump/partitions
```

## 2. Unlock the bootloader

Rabbit supports this officially; follow its article
[how to get developer mode on rabbit r1](https://www.rabbit.tech/support/article/unlock-bootloader-rabbit-r1).

> **Developer mode permanently voids the R1's warranty**
> ([limited warranty & return policy](https://www.rabbit.tech/warranty-and-return)). Rabbit support will not help
> with unlocking or flashing. Talk to other owners in the
> [developers & modding section](https://forum.rabbitcommunity.tech/c/developers-modding-zone/) of the Rabbit
> community forum.

1. **Request developer mode.** Sign in to OS3 (Rabbit's web app) and go to **settings → r1**. The section appears
   only once the device is linked. Type the acknowledgement Rabbit asks for, enter your R1's IMEI (shown on the
   R1 under **settings → about**) and press **void warranty and enable developer mode**.
2. **Allow unlocking.** With the R1 on and online, in OS3 go to **settings → r1 → developer → device
   modification** and choose **unlock**.
3. **Enter fastboot.** Use the [Rabbit R1 Flash Tool](https://rabbit-hmi-oss.github.io/flashing/) and press
   **Enter Fastboot Mode**. On Windows, install the MediaTek USB driver first; the tool's page links it.
4. **Unlock.** Run `fastboot flashing unlock` and confirm on the device. This **erases all user data**.

## 3. Make your keys (once)

`image/keys/` is ignored by git. Keep a backup of it: devices running your image accept updates signed only with
these keys.

```sh
mkdir -p image/keys
openssl req -x509 -newkey rsa:4096 -nodes -days 10000 -subj "/CN=EMBER OTA" \
  -keyout image/keys/ota.key -out image/keys/ota.x509.pem
```

`image/overlay/build.sh` creates the overlay key (`image/keys/overlay.*`) by itself the first time it runs.

## 4. Build the system images

```sh
image/overlay/build.sh                                   # the framework overlay (SMS and voice capability)
VERSION=0.1.0 image/build_system.sh    # APK=… to use another launcher build than launcher/…/release/app-release.apk
# → image/work/out/{system_a.img, product_a.img, logo.bin, SHA256SUMS, VERSION}
```

`build_system.sh` also puts your computer's adb key (`~/.android/adbkey.pub`) into `/adb_keys`. `ro.adb.secure`
stays on, so only that computer may connect over USB. The launcher keeps USB debugging on by design: the R1 has no
Settings app to turn it back on. If you give the device to someone else, rebuild without your key.

## 5. Flash

`image/flash.sh` does one step per call and checks the device state before every write:

```sh
image/flash.sh check     # read-only: fastboot sees one R1, unlocked, slot a
image/flash.sh vbmeta    # from the bootloader: stock vbmeta_a with verification off, EMBER logo → reboots to fastbootd
image/flash.sh system    # from fastbootd: removes the *_a-cow snapshots, writes system_a and product_a, reboots
```

The first boot takes longer than usual. After it, `adb devices` should list the R1. Install updates of the
launcher with `adb install -r` or over the air.

### Going back to stock

```sh
image/flash.sh restore   # in fastbootd: stock system_a and product_a; then again from the bootloader: stock vbmeta_a and logo
```

Rabbit's [Flash Tool](https://rabbit-hmi-oss.github.io/flashing/) can also reinstall rabbitOS with **Flash Stock
ROM**, using a release from [rabbit-hmi-oss/firmware](https://github.com/rabbit-hmi-oss/firmware/releases). This is
Rabbit's own way back to stock. Its images may be older than your device's software, though, and they don't include
the partitions unique to your device. That is why you made the dump.

## 6. System updates over the air (optional)

Once a device runs EMBER, later versions can be installed by `update_engine` on the inactive slot while the R1
keeps working:

```sh
VERSION=0.1.1 image/build_system.sh
image/ota_build.sh        # → releases/os/ember-0.1.1/{payload.bin, payload_properties.txt}
```

`ota_build.sh` builds the generator container once (`ota/Dockerfile`, AOSP Android 13 `delta_generator`). It then:

1. stages every slot-B partition (the first OTA must be full, because slot B still holds older firmware);
2. generates the payload;
3. signs it on the host with `image/keys/ota.key`, so the key never enters the container;
4. verifies the signatures with update_engine's own code;
5. re-applies the payload and compares every partition with the staged images.

Publish it on your server (see [server.md](server.md)):

```sh
cd server
tar -C ../releases/os/ember-0.1.1 -cf - payload.bin payload_properties.txt \
  | docker compose exec -T r1 sh -c 'mkdir /data/incoming-os && tar -xf - -C /data/incoming-os'
docker compose exec -T r1 r1-server os publish /data/incoming-os --version 0.1.1
docker compose exec -T r1 rm -rf /data/incoming-os
```

(Unpacking with the container's own user keeps the files readable for the server; `docker compose cp` would
leave them owned by root in a container that runs without capabilities.)

The launcher offers an update only when the version is newer than the running one. It checks the SHA-256, and
`update_engine` checks the signature against the certificate your image installed.

## Troubleshooting

- **`fastboot` sees nothing.** Re-enter fastboot from the Rabbit Flash Tool. `flash.sh` refuses to run unless
  exactly one device is connected.
- **Boot loop after a launcher update.** The launcher asked for a privileged permission the image does not grant.
  Build the image with the new launcher (`privapp-permissions-ember-r1.xml`), or publish the release with
  `--min-os`.
- **The OTA fails at "verifying".** The payload was signed with a key other than the one in the device's
  `otacerts.zip`.
