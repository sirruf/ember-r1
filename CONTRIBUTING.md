# Contributing

Issues and pull requests are welcome. A few things make them easy to take:

- **One change per pull request**, with what it fixes or adds and how you checked it on a device or the
  emulator.
- **Tests.** `cd launcher && ./gradlew :app:testDebugUnitTest` and `cd server && .venv/bin/python -m pytest -q`
  must pass. Navigation and protocol changes come with a test (`NavigationTest`, `server/tests/`).
- **Interface text** goes into `ui/i18n/En.kt`, `Ru.kt` and `Es.kt` together. `StringsTest` checks that every
  language has every key.
- **Nothing private.** No keys, dumps, device identifiers, real phone numbers or personal data in code, tests or
  screenshots.
- **The wheel comes first.** Every screen must work with the wheel and the side button alone; touch is extra.

By contributing you agree that your contribution is licensed under the GPL-3.0, like the rest of EMBER.
