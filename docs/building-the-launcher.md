# Building the launcher

## What you need

- JDK 17–25 (the JetBrains Runtime bundled with Android Studio works) and the Android SDK with platform 36 and
  build-tools. Tell Gradle where the SDK is with `ANDROID_HOME` or `launcher/local.properties` (`sdk.dir=…`).
- Python 3.9+ to fetch the large assets.
- About 1 GB free: the speech models are ~250 MB, and the debug APK is ~300 MB because the models are stored
  uncompressed (native code reads them through the AssetManager).

## Steps

```sh
python3 tools/fetch_assets.py          # sherpa-onnx AAR + ASR/TTS models, every file checked by SHA-256
                                       # --no-voices: without the Piper voices (the R1 downloads them)
cd launcher
./gradlew :app:testDebugUnitTest       # ~280 JVM tests, a few seconds
./gradlew :app:assembleDebug           # → app/build/outputs/apk/debug/app-debug.apk
```

`:app` depends on `:keyboard-ru:assembleRelease` (the Russian layout pack rides inside the launcher). Without a
release key the pack is signed with the debug key, which is fine for development.

### Build properties

| Property | Meaning | Default |
|---|---|---|
| `-Pr1Server=https://r1.example.org` | The server a bare pairing code goes to. Leave it empty and pair with the QR from your server, or type `CODE@your.host`. | empty |
| `-PbundleVoices=false` | Leave the English and Russian Piper voices (`app/src/voices`) out of the APK. The R1 then downloads them once over Wi-Fi from Hugging Face and checks each by SHA-256. Releases are built this way, because the voices' licences are unclear. | `true` |
| `-PemberCode=12 -PemberName=0.12.0` | `versionCode` and `versionName` of a release. The server offers a release only to devices with a lower code. | `1`, `0.1.0` |

You can also put them in `launcher/gradle.properties`.

## Release builds and signing

The release build looks for `keys/keystore.properties` at the repository root (the `keys/` folder is ignored by
git):

```properties
storeFile=/absolute/path/to/ember-release.jks
storePassword=…
keyAlias=ember
keyPassword=…
```

Make the keystore once, for example:

```sh
keytool -genkeypair -v -keystore keys/ember-release.jks -alias ember -keyalg RSA -keysize 4096 -validity 10000
```

Use the **same** key for every release you put on a device. The system image trusts the launcher's certificate
(it gets the `platform` SELinux domain), and the self-updater installs only an APK signed by the certificate it
was itself signed with. Losing the key means rebuilding the image.

```sh
./gradlew :app:assembleRelease -PemberCode=2 -PemberName=0.1.1
```

## Installing

On an R1 with the EMBER image the launcher lives in `/system/priv-app`, and an update installed over it with
`adb install -r` keeps those privileges, as long as it is signed with the same key:

```sh
adb install -r app/build/outputs/apk/release/app-release.apk
```

After the first install, updates can come over the air from your server (`r1-server release publish`, see
[server.md](server.md)).

## Running on an emulator

Most of the launcher was developed on an emulator shaped like the R1:

- device: 480 × 640 px, 160 dpi, hardware keyboard on, no D-pad; system image Android 13 or newer, arm64-v8a
  (Apple silicon) — the launcher builds only `arm64-v8a`;
- keys: **↑ / ↓** (or volume keys) turn the wheel, **Space** or **F12** is the side button, **Esc** is back.

Debug builds on the emulator accept a few test intents, for example:

```sh
adb shell am start -n io.github.sirruf.ember/.MainActivity --es r1_ask "what's the weather in Lisbon?"
adb shell am start -n io.github.sirruf.ember/.MainActivity --es r1_say "Hello from EMBER"
```

The full list is in `MainActivity.handleAlarm`. Release builds ignore them.

## Translations

Interface strings live in `ui/i18n/En.kt`, `Ru.kt` and `Es.kt` with the same keys; `StringsTest` fails when a
language misses a key. `launcher/tools/i18n.py` is the one-off tool that moved in-code text into those files.

## Sounds

The interface sounds are generated, not recorded: `launcher/tools/sfx.py` writes them into `res/raw`.

## Official releases

The APKs in [Releases](https://github.com/sirruf/ember-r1/releases) are built from this repository with
`-PbundleVoices=false`. They are signed with the EMBER release key, certificate SHA-256
`8700416d8fa2265f34be3255feda4b671687e8707e53e59f7391487ae5b968c2`. Check with:

```sh
apksigner verify --print-certs ember-launcher.apk | grep SHA-256
shasum -a 256 -c ember-launcher.apk.sha256
```
