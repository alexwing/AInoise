# AInoise

[![Android build](https://github.com/alexwing/AInoise/actions/workflows/android.yml/badge.svg)](https://github.com/alexwing/AInoise/actions/workflows/android.yml)

Relaxing noise for Android, synthesized in real time. No recordings and no loops: every sound is
generated sample by sample on the device, so it never repeats, and the whole app is a little over 1 MB.

AInoise can also listen to the room through the microphone and gently raise or reshape the mix to mask
whatever is going on around you — then settle back down when it gets quiet again.

<p align="center">
  <img src="docs/screenshots/home.png" width="23%" alt="Mix picker with your own mixes and the built-in ones" />
  <img src="docs/screenshots/presets.png" width="23%" alt="Built-in mixes: city, summer night, forest dawn, singing bowls, zen garden" />
  <img src="docs/screenshots/editor.png" width="23%" alt="Mix editor with per-layer volume, intensity and frequency" />
  <img src="docs/screenshots/adaptive.png" width="23%" alt="Adaptive mode settings" />
</p>

## Features

- **19 procedural sounds** in six families:
  - *Noise*: white, pink, brown
  - *Nature*: rain, wind, waves, underwater
  - *City*: distant traffic, distant cars passing, crowd murmur, footsteps
  - *Animals*: crickets, birds, frogs
  - *Instruments*: singing bowls, wind chimes, ambient pad
  - *Starship*: engine hum, bridge console beeps
- **Layered mixes.** Combine up to 12 layers, each with its own volume, intensity and frequency (tone).
- **21 built-in mixes**, plus your own: save, rename, duplicate and delete.
- **Adaptive mode.** The microphone measures the ambient level in three bands; each layer moves between
  the minimum and maximum you set, with separate reaction times for rising and falling noise. The app
  subtracts its own output from what the microphone hears, so it does not chase itself.
- **Made for sleeping.** Sleep timer, background playback with a media notification, lock-screen and
  Bluetooth headset controls, and pauses when headphones are unplugged.
- **Light on battery.** About 3 % of one CPU core on a mid-range phone with the screen off and adaptive
  mode on.
- **Real-time spectrum visualizer.**
- **14 languages**, following the system language: English, Spanish, French, German, Italian,
  Portuguese, Russian, Simplified Chinese, Japanese, Korean, Arabic, Hindi, Turkish and Indonesian.

## Privacy

The app has no internet permission. Microphone audio is only used to compute loudness per frequency
band; it is never recorded, stored or sent anywhere. The microphone is only opened when adaptive mode
is on and a mix is playing.

## Install

Download the APK from the [latest release](https://github.com/alexwing/AInoise/releases), or take the
`AInoise-apk` artifact from the most recent
[workflow run](https://github.com/alexwing/AInoise/actions/workflows/android.yml).

Requires Android 8.0 (API 26) or newer. Background blur effects need Android 12+.

## Build

Requirements: JDK 17 or newer (21 recommended) and the Android SDK (platform 35).

```sh
./gradlew :dsp:test :app:testDebugUnitTest :app:lintDebug :app:assembleRelease
```

The APK is written to `app/build/outputs/apk/release/app-release.apk`. Without a signing key the
release build is signed with the Android debug key, which is fine for trying it on your own device.

### Release signing

The signing key is never stored in the repository. The build reads it from environment variables, which
GitHub Actions fills from repository secrets:

| Secret | Content |
|---|---|
| `ANDROID_KEYSTORE_BASE64` | The keystore file, base64-encoded |
| `ANDROID_KEYSTORE_PASSWORD` | Keystore password |
| `ANDROID_KEY_ALIAS` | Key alias |
| `ANDROID_KEY_PASSWORD` | Key password |

Locally, set `ANDROID_KEYSTORE_FILE` to the keystore path together with the last three variables.
Pushing a tag such as `v1.0.0` builds the signed APK and publishes it as a GitHub release.

## Project layout

| Module | What it is |
|---|---|
| `dsp/` | Pure Kotlin/JVM, no Android dependencies. Sound generators, mixer, ambient analyzer and adaptation logic, with their unit tests. |
| `app/` | The Android app: Jetpack Compose UI, audio engine (`AudioTrack`), microphone monitor, foreground service and media session. |
| `tools/` | Scripts for measuring CPU use on a connected device. |

The contract between both modules is in
[`dsp/src/main/kotlin/com/ainoise/dsp/Contracts.kt`](dsp/src/main/kotlin/com/ainoise/dsp/Contracts.kt).

The `dsp` module ships a few developer tasks:

```sh
./gradlew :dsp:renderSamples   # one WAV per sound and per built-in mix, in dsp/build/renders/
./gradlew :dsp:benchmark       # CPU cost of each generator
./gradlew :dsp:analyzeWav -Pfiles="a.wav;b.wav"   # spectrum and level of WAV files
```

## How the sound is made

Each generator is a small synthesis model rather than a sample player: filtered noise for the coloured
noises, a noise bed plus Poisson-distributed droplets for rain, state-variable filters swept by slow
gusts for wind, modal resonators for bowls and chimes, soft trills of tree crickets, and pulsed frog croaks shaped by formants. Everything
runs on the audio thread without allocating memory, and all parameter changes are smoothed so nothing
clicks.

## Status

A personal project, built with a lot of help from AI coding agents. Translations other than English and
Spanish are machine-made and have not been reviewed by native speakers — corrections are welcome.

## License

[MIT](LICENSE)
