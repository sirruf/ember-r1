# Third-party APKs in the EMBER image

Not in git: `python3 tools/fetch_assets.py --image` downloads them and checks the SHA-256 below.

- `AnySoftKeyboard-1.12.7138.apk` — AnySoftKeyboard (Apache-2.0), com.menny.android.anysoftkeyboard 1.12.7138,
  from F-Droid: https://f-droid.org/repo/com.menny.android.anysoftkeyboard_7138.apk
  SHA-256 matches F-Droid's index-v2.json (2026-12-18); signer: F-Droid (eefe3d1d…/F-Droid repo key).
  Replaces Rabbit's cut-down build (RabbitIme): that one has no language key, no gestures and no settings,
  so the Russian layout (launcher/keyboard-ru) could not be switched to. No INTERNET permission.
