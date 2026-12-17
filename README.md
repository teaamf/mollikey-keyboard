# MolliKey

An accessible, configuration-driven keyboard for Android.

Keyboards are data: groups, placements, buttons, effects, states, styles, feedback and language profiles. A generic runtime interprets them, and no code branches on a key's id or label. The same model builds a QWERTY keyboard, a French variant, Pinyin, Romaji and Hangul input, a right-to-left Arabic layout and an AAC communication board.

**Status: early preview (0.1.0, alpha).** Expect rough edges and breaking changes to the configuration format. Not yet recommended as your only keyboard. This preview's automated tests pass, but it has not yet been tested on devices in its public form, and no downloadable APK is published yet: build it from source.

## What it does today

- Built-in keyboards (Latin variants, Pinyin, Romaji, Hangul, Arabic, an AAC board) and a live preview.
- **Edit keys:** select a key to see where it is used and where its look comes from; change its label, colours and repeat behaviour everywhere or for that key only.
- **JSON:** edit, validate, import or share a full configuration, then activate it. A configuration that fails validation never replaces the running keyboard.
- **Get packs** opens the public pack site, [-mollikey-packs](https://github.com/teaamf/-mollikey-packs), for downloadable keyboards and dictionaries.

## Privacy

- The app requests **no internet permission**, and there is no telemetry, analytics or account.
- MolliKey doesn't log what you type. Learning words from your typing is off unless you turn it on, and stays on the phone.
- Password and no-learning fields get no learning, suggestions, clipboard chips or speech.
- Your text still goes to the app you type into, and to any suggestion plugin or Android service you choose. See [docs/PRIVACY.md](docs/PRIVACY.md) for exactly what goes where.

## Requirements

- Android 8.0 (API 26) or later.
- Building: JDK 17, Android SDK platform 37.0 (`platforms;android-37.0`) and build-tools 36.0.0. Gradle comes from the wrapper (`gradlew.bat` on Windows). Tooling checks use Python 3.10+ and Bash.

## Build and test

```text
./gradlew :core:test :app:testDebugUnitTest
./gradlew :app:assembleDebug :app:assembleRelease :app:lintDebug
python -m unittest discover -s tools/tests -p test_prepare_emulator.py
```

Optional packs: the build bundles pack files from a sibling checkout of [-mollikey-packs](https://github.com/teaamf/-mollikey-packs) at `../-mollikey-packs/` when it exists (each file is optional). Device tests that open the Chinese pinyin keyboard need it.

Device tests (`:app:connectedDebugAndroidTest`) create and edit fixture keyboards. Run them on an emulator or a test device, not on a phone whose keyboard settings you want to keep. `tools/prepare_emulator.sh` needs an explicit target, for example `ANDROID_SERIAL=emulator-5560 bash tools/prepare_emulator.sh`.

## Install and use

1. Install the APK from a release (when one is published) or your own build.
2. Open **MolliKey** → **Set up**: turn on and choose the keyboard.
3. **Keyboards:** pick the keyboard the IME shows and try it in the live preview.

## Layout

| Path | What |
|---|---|
| `core/` | Pure Kotlin: configuration service, model and codec, validation (VAL-001…), style/feedback resolution, deterministic compiler, runtime, language engines, built-in templates, editing operations |
| `app/` | Android: input method service, keyboard view and accessibility, authoring UI (Compose). `src/debug` holds a test host editor; `src/androidTest` the device tests |
| `docs/SPEC.md` | The specification (requirements cited as `[CORE-001]`, `[VAL-005]`, …) |
| `docs/FEATURES.md` | What keyboards can do by composing primitives, with a conformance matrix and known gaps |
| `docs/PACKS.md`, `docs/PLUGINS.md` | Pack format and plugin contract |

## Known limitations

- Preview quality: tested on a limited set of devices and Android versions.
- The configuration format may still change between previews.
- Some references in the specification describe design decisions whose internal records are not part of this repository.

## Feedback and contributing

Use GitHub Issues for bugs, feature requests, usability and accessibility feedback. Please include the app version, Android version and device, the steps to reproduce, and what you expected. **Don't attach anything you typed, personal documents or full device logs.** Report security problems privately through the repository's security advisory form, not in a public issue.

## Licence

MolliKey's code is licensed under the [Apache License 2.0](LICENSE); see [NOTICE](NOTICE). The Unicode data it includes is under the [Unicode License V3](licenses/README.md).

Packs are separate works with their own licences, which MolliKey shows before installing a pack. For example, the Chinese Pinyin dictionary pack is CC BY-SA 4.0.
