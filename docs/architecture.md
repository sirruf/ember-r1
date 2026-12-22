# Architecture

EMBER has three parts that ship separately: the **launcher** (an Android app), the **system image** (a modified
rabbit_OS system partition), and **r1-server** (a Docker service you host). The launcher also runs on an Android
emulator (that is where most of it is developed); without the image, the features that need system privileges
(silent updates, system updates, SMS and calls, Bluetooth pairing without a Settings app) stay off.

```
 Rabbit R1                                         your server (Docker)
┌─────────────────────────────────────────┐        ┌─────────────────────────────────────┐
│ EMBER image (system_a, product_a)        │        │ r1-server (FastAPI)                 │
│  ├─ launcher: priv-app, the only HOME    │ HTTPS  │  ├─ pairing, signed+encrypted API   │
│  │   ├─ UI (Compose, wheel and button)   │◄──────►│  ├─ assistant → Claude / OpenAI /   │
│  │   ├─ on-device ASR + TTS (sherpa-onnx)│  r1-v2 │  │   Ollama, SearXNG, Nominatim      │
│  │   ├─ BLE: Meshtastic, Flipper Zero    │        │  ├─ speech (GigaAM), tiles, routes  │
│  │   ├─ SMS, calls, contacts, camera/QR  │        │  ├─ releases: launcher APK, OS      │
│  │   └─ updaters (APK, update_engine)    │        │  └─ owner web page                  │
│  ├─ framework overlay (SMS/voice on)     │        └─────────────────────────────────────┘
│  └─ stock kernel, vendor, boot, modem    │                 ▲ optional: Cloudflare Tunnel
└─────────────────────────────────────────┘                 │ (no open port on the host)
```

## The launcher (`launcher/`)

Kotlin and Jetpack Compose, one activity. `minSdk` and `targetSdk` are 33 (the R1 runs Android 13 on top of a
vendor Android 12). Only `arm64-v8a` is built.

- **State and navigation.** `app/Navigation.kt` is a pure reducer: `(state, event) → (state, effects)`. Hardware
  events (wheel, side button, its double press and hold), touches and results all go through it. This is what
  most of the 270+ unit tests exercise (`NavigationTest`). `app/MainViewModel.kt` runs the effects.
- **UI kit.** `ui/Os*.kt` is the EMBER//OS design system: a 360×480 design canvas, the Tektur, JetBrains Mono and
  Handjet fonts, the SIGNAL orange on EMBER black, rows that follow the wheel, and a menu on every press.
- **Speech.** `speech/` runs streaming recognition on the device (Kroko English, Vosk small-ru, Kroko Spanish on
  request) and Piper voices through sherpa-onnx. Long phrases can be sent to the server for a cleaner text.
- **Assistant.** The chat goes to the server, which runs the model. Tool calls come back to the R1, which runs
  them (alarms, radio, map, recorder, MESH, Flipper…) and answers in the next request. Anything that sends,
  calls or deletes waits for a press on the R1.
- **Accessories.** `mesh/` is an independent Meshtastic client over BLE (its own protobuf codec, no Meshtastic
  code). `accessory/` speaks the Flipper Zero RPC over BLE and talks to the two companion apps in `flipper/`.
- **Network.** `net/R1Client.kt` signs and encrypts every request (see [security-model.md](security-model.md)).
  `update/Updater.kt` installs a newer launcher signed with the same certificate; `update/OsUpdater.kt` downloads
  a system payload and hands it to `update_engine`.
- **Keyboard pack.** `keyboard-ru/` is a tiny APK with a Russian layout for AnySoftKeyboard. The launcher carries
  it as an asset and installs it.
- **Stubs.** `stubs/` produces `libs/systemapi-stubs.jar`: compile-time signatures of `android.os.UpdateEngine`,
  a system API the device has but the public SDK does not.

## The system image (`image/`, `ota/`)

EMBER does not build Android. It starts from a dump of your own R1 (rabbit_OS v2.3.1) and changes a few things
in `system_a` and `product_a` with e2fsprogs, without mounting anything:

- removes Rabbit's launcher, browser, the service that turns adb off, and Rabbit's system updater;
- adds the EMBER launcher as a privileged app with its permission allow-list, and makes it the only HOME;
- gives the launcher's certificate the `platform` SELinux domain so it may drive `update_engine`;
- replaces `otacerts.zip` with your own OTA certificate, so only payloads you signed install;
- hands the side button to the launcher (key 116 → F12 WAKE) and lets the wheel wake the screen;
- adds a framework overlay that turns SMS and voice capability on and makes the launcher the default SMS app
  and dialer;
- installs the stock AnySoftKeyboard in place of Rabbit's cut-down build;
- draws the EMBER boot logo and animations.

`image/ota_build.sh` turns the result into a signed, full A/B payload. The payload generator is AOSP's
`delta_generator`, run in a Linux container (`ota/`). The private key never enters the container: the container
gives out two digests, OpenSSL signs them on the host, and the container inserts the signatures, verifies them
with update_engine's own code, and finally re-applies the payload and compares every partition byte for byte.

Details and the flashing procedure: [building-the-image.md](building-the-image.md).

## The server (`server/`)

Python 3.12, FastAPI, SQLite in a Docker volume. It holds:

- devices (public keys, expiry), one-time pairing and sign-in codes, an audit log, telemetry if the R1 sends it;
- the server's own P-256 key, used for the encrypted bodies and to encrypt stored API keys;
- launcher releases and OS payloads it offers to devices;
- encrypted backups the R1 uploads (the key is in the person's 12 words and never reaches the server).

Outbound requests on the R1's behalf (pages for the assistant, podcast feeds) go only to public addresses, and the
connection is made to the exact address that was checked. Details: [server.md](server.md).

## Where to look first

| Question | File |
|---|---|
| What does a press do on this screen? | `launcher/app/src/main/java/io/github/sirruf/ember/app/Navigation.kt` |
| What does a screen look like? | `launcher/app/src/main/java/io/github/sirruf/ember/ui/` |
| How is a request signed? | `net/R1Protocol.kt`, `net/R1Crypto.kt`, `server/r1server/auth.py`, `crypto.py` |
| Which tools does the assistant have? | `server/r1server/chat.py` |
| What exactly changes in the system? | the header of `image/build_system.sh` |
