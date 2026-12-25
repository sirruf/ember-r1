# Installing EMBER 0.2

> **Read this whole page before you write anything to a device.** Flashing replaces your R1's system with
> software nobody supports. Rabbit's own [Flash Tool](https://rabbit-hmi-oss.github.io/flashing/) is the way back.

EMBER 0.2 is Android 16. Its system image is built on the
[LineageOS 23.2 GSI by MisterZtr](https://github.com/MisterZtr/LineageOS_gsi) (TrebleDroid patches), with the
EMBER launcher built in. Rabbit's kernel, vendor, boot, modem and firmware partitions stay as they are on your R1:
only `system` and `vbmeta` are written. The image contains no Rabbit software, so it can be downloaded ready-made.
You don't need a dump of your device.

EMBER is not LineageOS and is not supported by the LineageOS project. Please don't ask them about it.

To see it done first, watch the [video guide](https://youtu.be/lsW9QTEOUww) (4 min): it follows the steps on
this page, from unlocking to the first boot.

## What you need

- A Rabbit R1 with **developer mode and an unlocked bootloader** (step 1 below).
- A computer with `adb` and `fastboot` (Android platform-tools), Python 3, `curl` and `zstd`.
  On macOS: `brew install android-platform-tools zstd`.
- About 4 GB of free disk space.

## 1. Unlock the bootloader

Rabbit supports this officially. Follow its article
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

A full dump of the device with [mtkclient](https://github.com/bkerler/mtkclient) is still a good idea before you
flash anything (`python3 mtk.py rl r1-dump/partitions`). EMBER 0.2 does not need it, but it is the only copy of your
R1's own calibration. Keep it private: it holds your IMEI.

## 2. Install

```sh
image/install.sh doctor    # read-only: checks the tools
image/install.sh           # downloads the system image (checked by SHA-256), then flashes it
```

The script stops and asks before every write. It:

1. downloads `ember-system.img.zst` from the newest [release](https://github.com/sirruf/ember-r1/releases) that has
   one (launcher-only releases don't) and checks it against its `.sha256`;
2. puts the R1 into fastboot (on macOS: power the R1 off and plug it in when asked; elsewhere use the Flash Tool's
   **Enter Fastboot Mode**), and checks that the bootloader is unlocked;
3. writes an empty `vbmeta` with verification off to the active slot (made by `image/tools/vbmeta_disabled.py`,
   as Google's GSI instructions do), so the R1 boots a system Rabbit did not sign;
4. reboots into fastbootd and writes the EMBER system to the active slot's `system` partition;
5. erases user data, which is needed when coming from rabbitOS or EMBER 0.1 (answer *n* when updating EMBER 0.2:
   your apps, messages and pairing stay; see the note below);
6. reboots.

The first boot takes a few minutes. While the bootloader is unlocked, the R1 shows its logo with **Orange State**
for about a minute at every boot; that is the bootloader's warning, not an error. Then EMBER starts.

Pair the R1 with your server next: [server.md](server.md).

### Updating EMBER 0.2

Run `image/install.sh` again and answer *n* when it offers to erase data. Usually the R1 then starts as before,
with everything in place. Rarely (we have seen it once, updating 0.2.7 to 0.2.8, and could not make it happen
again) the R1 boots into recovery after such an update and **Try again** does not help. Then only
**Factory data reset** brings it back, and everything on the R1 is erased: it has to be set up and paired again.
If you need what is on the R1, copy it off before updating.

### By hand

The same steps without the script, from the bootloader (`fastboot devices` lists the R1):

```sh
zstd -d ember-system.img.zst -o ember-system.img
python3 image/tools/vbmeta_disabled.py vbmeta_disabled.img
fastboot getvar current-slot                       # a or b
SLOT=a                                             # what it said
fastboot --disable-verity --disable-verification flash vbmeta_$SLOT vbmeta_disabled.img
fastboot reboot fastboot                           # fastbootd: the R1 shows «fastbootd»
fastboot -S 64M flash system_$SLOT ember-system.img
fastboot erase userdata
fastboot erase md_udc                              # the R1's metadata partition
fastboot reboot
```

`fastboot` may print `Invalid sparse file format at header magic` while it sends the image. That message is
harmless. `-S 64M` sends the image in small pieces: with bigger ones the R1's USB link sometimes drops in the
middle of a write. If a write fails anyway, run the same command again, and avoid USB hubs.

## Building the image yourself

You don't have to trust the released image. `image/install.sh build` makes the same one from the GSI (downloaded
from MisterZtr's SourceForge and checked by SHA-256) and the launcher (your own release build, or the latest
release). It needs the tools listed by `image/install.sh doctor build`, then:

```sh
python3 tools/fetch_assets.py --image --no-voices   # the keyboard for the image
image/install.sh build                               # → image/work/out-gsi/system_a.img
image/install.sh flash
```

What `image/build_system_gsi.sh` changes in the GSI is listed at the top of the script. In short:

- **Removed:** the LineageOS apps EMBER does itself (launcher, messaging, camera, gallery, music, clock, calendar,
  calculator, browser, dialer, contacts, keyboard, wallpapers), TrebleDroid's prebuilt BusyBox (nothing on the R1
  uses it, and it comes with no source) and the setup wizard: the launcher is the first
  screen and marks the device set up. Launcher3 and Messaging would also crash, because the R1 has no app widget
  service.
- **Added:** the EMBER launcher as a privileged system app, AnySoftKeyboard, the R1's button map (the side button
  goes to the launcher, the wheel wakes the screen), EMBER's boot animation, and a framework overlay with no lock
  screen, no status bar, a black wallpaper, and SMS and calls on; overlays that put EMBER's wording where About
  phone and Settings would name LineageOS; LineageOS's anonymous statistics start off.
- **adb over USB:** `init/ember-usb.rc` turns off Rabbit's own USB mode, which otherwise blocks adb.

For your own builds, `build_system_gsi.sh` can also take `ADBKEY=` (a computer adb trusts without asking) and
`OTA_CERT=` (your key for system updates). The released image has neither.

## Going back to stock

Use Rabbit's [Flash Tool](https://rabbit-hmi-oss.github.io/flashing/): **Flash Stock ROM** with a release from
[rabbit-hmi-oss/firmware](https://github.com/rabbit-hmi-oss/firmware/releases). It rewrites the system and vbmeta
partitions EMBER changed. Relocking the bootloader is up to you and Rabbit's instructions; don't relock while EMBER
is installed, or the R1 will refuse to boot.

## Known limits of 0.2

- **Calls are not tested.** The carriers tried so far (Boost and AT&T in the US) keep the R1 off VoLTE.
- **Signed with test keys.** The GSI is signed with its builder's keys, not with keys of a release you could
  check. Treat it like any unofficial build. A build from source with EMBER's own platform keys is planned.
- **No system updates over the air yet** for 0.2: install a newer release with `image/install.sh` (answer *n* to
  erasing data; see [Updating EMBER 0.2](#updating-ember-02)). Launcher updates over the air work as before.
- **One device model:** only the Rabbit R1.

## Troubleshooting

- **`fastboot` sees nothing.** Re-enter fastboot from the Rabbit Flash Tool. The script refuses to go on unless
  exactly one device is connected.
- **The R1 boots into recovery ("Try again" / "Factory data reset").** The data partition was not erased after
  coming from rabbitOS or EMBER 0.1, or (rarely) an update of EMBER 0.2 kept data the new system would not start
  with. Choose **Factory data reset**, or run `fastboot erase userdata` and `fastboot erase md_udc` from fastbootd.
  To flash again while the R1 is stuck in recovery (it will not power off from there): on macOS run
  `image/install.sh`, plug the R1 in when asked and choose **Try again**; the script catches it on the way to
  fastboot. Elsewhere use the Flash Tool's **Enter Fastboot Mode**.
- **adb asks for authorisation.** The launcher keeps USB debugging on, but the released image trusts no computer
  by default: accept the computer's key on the R1's screen the first time it connects.
