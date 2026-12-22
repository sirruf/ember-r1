# EMBER for the Rabbit R1

EMBER turns the [Rabbit R1](https://www.rabbit.tech/) into a pocket device that runs on its own terms: an Android
launcher built around the R1's scroll wheel and side button, a lightly modified system image, and a small server
you host yourself for speech, the assistant, maps and updates.

It is a personal project made public. It runs every day on one R1. It is not a product, and nothing here is endorsed
by Rabbit Inc.

EMBER is free and open source (GPL-3.0). There is no account with us and no subscription: you run the server
yourself, and the assistant can use a local model through Ollama. Only a cloud model you choose (Claude or OpenAI)
bills you, through your own key.

> [!WARNING]
> **Read before you flash.** Installing EMBER needs developer mode and an unlocked bootloader.
> - Developer mode **permanently voids your R1's warranty**. Rabbit says so, and you confirm it with your IMEI
>   before it is turned on: see Rabbit's [how to get developer mode on rabbit r1](https://www.rabbit.tech/support/article/unlock-bootloader-rabbit-r1)
>   and the [limited warranty & return policy](https://www.rabbit.tech/warranty-and-return).
> - Rabbit support does not help with unlocking or with third-party software, and neither can anyone here.
> - Unlocking the bootloader **erases everything on the device**.
> - A mistake while flashing can leave the R1 unable to boot. Make the full dump first. To go back, use
>   `image/flash.sh restore`, or the official [Rabbit R1 Flash Tool](https://rabbit-hmi-oss.github.io/flashing/)
>   with a [stock rabbitOS release](https://github.com/rabbit-hmi-oss/firmware/releases).
> - EMBER comes with **no warranty of any kind** (GPL-3.0, sections 15 and 16). You use it at your own risk.
> - **Don't rely on the R1 for emergency calls.** Calling is not tested.
> - The radio and card features only listen and read. Read only cards that are yours, and follow your local
>   radio laws.

## Why the R1

The R1 is a lovely piece of hardware, and that is the reason this project exists. Rabbit and Teenage Engineering made
a bright orange square that fits in a palm. It has a scroll wheel you can use without looking, one big button, a camera
that turns to face you or the world, a SIM slot and a sharp little screen. Few devices are this pleasant to hold.
EMBER is a thank-you to that design: another way to use the same object, so it keeps a place in your pocket.

<p align="center">
  <img src="docs/screenshots/01-home.png" width="200" alt="Home screen">
  <img src="docs/screenshots/04-assistant.png" width="200" alt="Assistant">
  <img src="docs/screenshots/05-assistant-sms-confirm.png" width="200" alt="The assistant asks before it sends">
  <img src="docs/screenshots/09-radio.png" width="200" alt="Player">
</p>

More screens: [docs/screenshots](docs/screenshots/README.md).

## What it does

**On the R1 itself**
- A wheel-first interface (EMBER//OS): a home deck with the clock, groups (Media, On air), a quick panel and a
  pull-up player. One press acts, a hold talks, the wheel scrolls everything.
- On-device speech: streaming recognition (sherpa-onnx, Kroko and Vosk models) and Piper voices for English,
  Russian and Spanish. Plain commands (alarm, timer, note, radio, volume) are understood without a network.
- Alarms, timers and reminders, a Pomodoro-style focus timer, notes, a dictaphone with transcripts and summaries.
- Radio (Radio Browser) and podcasts (Apple directory, RSS), offline episodes, sleep timer, recording a station
  on a schedule. Media sessions for cars and headphones.
- A vector map (OpenFreeMap tiles drawn by the launcher), routes for foot, bike and car, saved places.
- Camera with QR reading: Wi-Fi, contacts (vCard/MECARD), events, links; hold to ask about a photo.
- SMS and contacts.
- Meshtastic over BLE (its own client): channels, direct messages, a node radar, an SOS that repeats until answered.
- Flipper Zero over BLE: device info, a live mirror of its screen, NFC/125 kHz card reading and Sub-GHz
  listening through two small companion apps (`flipper/`).
- Netrunner: the Wi-Fi networks, Bluetooth devices and trackers around, with a hot/cold finder.
- A network speed test, Wi-Fi with captive-portal sign-in, cellular settings and APNs, encrypted daily backups.

**With your server** (`server/`, Docker)
- Pairing by QR. Every request is signed by a key in the R1's Android Keystore, and every body is encrypted
  end to end, so a TLS-terminating proxy (such as Cloudflare) sees only ciphertext.
- The assistant: Claude, OpenAI, Ollama or Ollama Cloud, one model or a simple/hard pair. Its tools act on the R1
  (alarms, radio, map and messages ask for a press first) and on the web (search through your own SearXNG).
- Server-side speech for long phrases, place search and reverse geocoding (Nominatim), routes (OSRM), map tiles.
- Over-the-air updates for the launcher (signed APK) and for the system (signed A/B payload through update_engine).
- An owner web page: sign in with the R1, manage devices, choose and configure the AI.

## Status and limits

- **One device model.** Only the Rabbit R1 (MT6765, rabbit_OS v2.3.1 base) is supported. Kernel, vendor and boot
  stay stock; EMBER replaces the launcher and a few system parts.
- **Calls are not tested yet.** The code is there, but the carriers tried so far (Boost and AT&T in the US) keep the R1
  off VoLTE, so the launcher hides calling until the modem can actually place a call. Texts and data work.
- **Languages:** the interface is English, Russian and Spanish.
- **The server is not optional** for most networked features. Nothing in this repository points at a server of
  ours: you pair the R1 with your own.
- **No warranty**, and flashing voids Rabbit's: see the warning at the top.

## Getting started

| You want to | Read |
|---|---|
| Understand how the pieces fit | [docs/architecture.md](docs/architecture.md) |
| Build the launcher | [docs/building-the-launcher.md](docs/building-the-launcher.md) |
| Build and flash the system image | [docs/building-the-image.md](docs/building-the-image.md) |
| Run your own server | [docs/server.md](docs/server.md) |
| Know what is protected and how | [docs/security-model.md](docs/security-model.md) |

**Installing.** Read the warning at the top first. Then one script takes you from your R1's dump to EMBER on the
device. It checks the tools, makes your keys, takes the launcher from
[Releases](https://github.com/sirruf/ember-r1/releases) (or your own build), builds the image and flashes it. It asks
before every write:

```sh
export DUMP=/path/to/your-r1-dump/partitions   # your own R1's full dump: docs/building-the-image.md, step 1
image/install.sh doctor                         # check everything first, nothing is written
image/install.sh                                # build, then flash (asks before each write)
```

There is no ready-made system image to download. It would contain Rabbit's own software, which only Rabbit may
distribute, so you build yours from your own device's dump.

The launcher APK in Releases leaves out the English and Russian voices, because their licences are unclear. The
R1 downloads them once over Wi-Fi from their Hugging Face exports and checks each file by SHA-256.

The short path for development, if you already have an unlocked R1 with EMBER on it and a server running:

```sh
python3 tools/fetch_assets.py                 # speech models and the sherpa-onnx runtime, checked by SHA-256
cd launcher && ./gradlew :app:assembleDebug   # JDK 17–25 and the Android SDK (platform 36)
adb install -r app/build/outputs/apk/debug/app-debug.apk
docker compose -f server/docker-compose.yml exec r1 r1-server pair   # then scan the QR on the R1
```

## Repository layout

```
launcher/   Android launcher (Kotlin, Jetpack Compose), the Russian keyboard pack, system API stubs
server/     r1-server (Python, FastAPI): pairing, signed and encrypted API, assistant, speech, maps, updates
image/      scripts that build the EMBER system image and OTA payloads from your own stock dump
ota/        the Linux container that runs AOSP's payload generator (Apache-2.0 code from AOSP)
flipper/    EMBER Air (Sub-GHz) and EMBER Card (NFC/RFID) apps for the Flipper Zero
tools/      fetch_assets.py, a minimal super.img unpacker, an offline-assistant benchmark
docs/       the documentation
```

## Licence

EMBER is free software under the [GNU General Public License v3.0](LICENSE). The launcher bundles espeak-ng
data (GPL-3.0) and the Flipper apps are GPL-3.0 as well. Third-party components keep their own licences: see
[THIRD_PARTY.md](THIRD_PARTY.md).

"Rabbit" and "R1" are trademarks of Rabbit Inc., used here only to say which device this runs on. EMBER contains
no Rabbit software. The image scripts work on a dump you make of your own device, and nothing from that dump is
published here.
