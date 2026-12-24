# Third-party components

EMBER's own code is GPL-3.0 (see [LICENSE](LICENSE)). These parts come from others and keep their licences.

## In this repository

| Component | Where | Licence |
|---|---|---|
| espeak-ng data (phoneme tables, dictionaries) | `launcher/app/src/main/assets/tts/espeak-ng-data/` | GPL-3.0-or-later |
| Tektur, JetBrains Mono, Handjet fonts | `launcher/app/src/main/res/font/`, `server/r1server/webui/`, `image/branding/fonts/` | SIL OFL 1.1 (texts in `launcher/third_party/fonts/`, `server/r1server/webui/FONTS-OFL.txt`, `image/branding/fonts/`) |
| AOSP `update_payload` and `paycheck` | `ota/aosp/` | Apache-2.0 (The Android Open Source Project) |
| Russian keyboard layout | `launcher/keyboard-ru/` | after AnySoftKeyboard's Russian pack, Apache-2.0 |
| BIP-39 English word list | `launcher/app/src/main/assets/words/bip39.txt` | from the BIP-39 specification (bitcoin/bips) |

## Downloaded by `tools/fetch_assets.py` (pinned by SHA-256)

| Component | Licence |
|---|---|
| sherpa-onnx 1.13.8 Android runtime (k2-fsa), includes ONNX Runtime | Apache-2.0; ONNX Runtime MIT |
| Kroko ASR English streaming model (Banafo) | CC-BY-SA-4.0 |
| Vosk small-ru streaming zipformer, int8 (Alpha Cephei, sherpa-onnx export) | Apache-2.0 |
| Piper voices en_US *amy* (low) and ru_RU *irina* (medium), sherpa-onnx exports | unclear: the model cards give the training data's licence as "see URL" (amy) and "Unknown" (irina). They go only into builds you make yourself. The released APK leaves them out, and the R1 downloads them from [csukuangfj's Hugging Face exports](https://huggingface.co/csukuangfj) |
| AnySoftKeyboard 1.12.7138, F-Droid build (system image only) | Apache-2.0 |

## In the released system image (EMBER 0.2)

`ember-system.img.zst` in Releases is the GSI below with EMBER's changes (`image/build_system_gsi.sh`), the EMBER
launcher and AnySoftKeyboard. EMBER is not affiliated with or endorsed by the LineageOS project.

| Component | Sources | Licence |
|---|---|---|
| LineageOS 23.2 GSI, VANILLA-EXT4 build of 2026-05-24 by MisterZtr (Android 16 QPR2) | build scripts and patches: [MisterZtr/LineageOS_gsi](https://github.com/MisterZtr/LineageOS_gsi), release v2026.05.24-lineage23.2; [LineageOS](https://github.com/LineageOS) 23.2; [TrebleDroid](https://github.com/TrebleDroid); [Android Open Source Project](https://source.android.com/) | mostly Apache-2.0; some components GPL-2.0 or other licences, as stated in each project's sources and in the image's `/system/etc/NOTICE.xml.gz` |

The build is pinned by SHA-256 in `image/build_system_gsi.sh`, which downloads it from MisterZtr's SourceForge.
Everything EMBER changes in it is in this repository: `image/build_system_gsi.sh`, `image/init/`, `image/overlay/`,
the launcher and `image/third_party/`.

### Written offer for the source code

The system image contains components licensed under the GNU General Public License (version 2 or 3) and the GNU
Lesser General Public License; `/system/etc/NOTICE.xml.gz` in the image lists them with their licences.

For at least three years after we last distribute a given EMBER system image, we will give anyone who asks a
complete machine-readable copy of the corresponding source code of those components, for no more than our cost of
physically performing the distribution, on a medium customarily used for software interchange or by download.
Ask by opening an issue at [github.com/sirruf/ember-r1/issues](https://github.com/sirruf/ember-r1/issues) and
name the release (for example `v0.2.9`). This offer is valid to anyone in receipt of this information.

## Fetched by the server's Docker build (pinned by SHA-256)

| Component | Licence |
|---|---|
| GigaAM v4 ru-en transducer with punctuation (sherpa-onnx export) | MIT |
| Kroko ASR Spanish streaming model (served to the R1 when Spanish is chosen) | CC-BY-SA-4.0 |
| Piper voice es_MX *claude* (high, int8) | as stated in the archive's `MODEL_CARD` |
| Python packages in `server/uv.lock` (FastAPI, Uvicorn, cryptography, HTTPX, qrcode, NumPy, sherpa-onnx…) | each package's own licence |

## Libraries the launcher links (Maven)

AndroidX (Core, Activity, Lifecycle, Compose, CameraX, Media3), Kotlin and kotlinx.coroutines, ZXing core —
all Apache-2.0.

## Online services the server or the launcher use

Your server talks to these on the R1's behalf; none needs an account except the AI providers you configure.

| Service | Used for | Terms |
|---|---|---|
| OpenFreeMap | vector map tiles | map data © OpenStreetMap contributors, ODbL |
| Nominatim (openstreetmap.org) | place search, addresses | OSMF usage policy; © OpenStreetMap contributors |
| routing.openstreetmap.de (FOSSGIS OSRM) | routes | FOSSGIS usage policy |
| Radio Browser | radio stations | community API |
| Apple Podcasts search API | podcast directory | Apple's terms |
| SearXNG (your own container) | web search for the assistant | AGPL-3.0 (runs as a separate service) |
| Anthropic, OpenAI, Ollama, Ollama Cloud | the assistant, if you configure them | each provider's terms |
| speed.cloudflare.com (from the R1 directly) | the network speed test | Cloudflare's terms |

## The Flipper Zero apps

`flipper/ember_air` and `flipper/ember_card` are built with the Flipper Zero SDK and are GPL-3.0, like the
firmware they run on.

## Trademarks

Rabbit and R1 are trademarks of Rabbit Inc. LineageOS is a trademark of LineageOS LLC. Flipper Zero is a trademark of Flipper Devices Inc. Meshtastic is a
trademark of Meshtastic LLC. They are named only to describe compatibility.
