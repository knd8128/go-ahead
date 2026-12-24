# Go Ahead

The app is called Go Ahead in every language. Its interface is localized: English by default and
Mexican Spanish on phones set to Spanish, where the main screen's heading reads «Diga usted».

An Android app that reads an [Omi](https://www.omi.me/) pendant over Bluetooth Low Energy, keeps
the audio on the phone, and transcribes it **on the phone**. There is no backend, no cloud
speech-to-text, no account and no analytics: the audio and the text leave the phone only when
the user exports them.

It is built for a handful of Spanish-speaking (Mexican Spanish) users and is not a commercial
product. The code, the measurements and the decisions behind them are public because they may
be useful to anyone building an offline companion app for a wearable recorder.

> Status (2026-11-30): **Phase 0** (choosing the recognizer) is nearly closed. **Phase 1**
> (pendant link and local recording) is built and tested on the JVM and the emulator but has not
> yet run against a real pendant. Transcription in the app (Phase 2) is not built yet.

## What it does (and will do)

| | Status |
|---|---|
| Interface in English and Mexican Spanish, chosen by the phone's or the app's language | ✅ built, emulator-tested |
| Connect to an Omi pendant (Opus codec 21), reassemble packets, survive disconnects | ✅ built, emulator-tested |
| Store the audio as standard Ogg Opus files, ~30 s each, never evicted ([ADR 0003](docs/adr/0003-audio-is-stored-as-ogg-opus-chunks.md)) | ✅ built, tested |
| Mute from the pendant (long press), mark the end of a conversation (double tap) | ✅ built |
| Pull the audio the pendant stored while no phone was near | 📐 next |
| Transcribe on demand and while charging, on the phone ([ADR 0001](docs/adr/0001-everything-stays-on-the-phone.md)) | 📐 Phase 2 |
| Export audio (`.ogg`) and text (`.txt`, `.srt`) through the share sheet | 📐 Phase 2 |

The UI is in English and Mexican Spanish (`res/values`, `res/values-es`); the code and the docs are in English.

## Which recognizer, and why

The recognizer is chosen by measuring it on real pendant audio, not by its model card
([ADR 0002](docs/adr/0002-the-recognizer-is-chosen-by-measurement.md)). Results on 17.6 minutes
of a seven-speaker meeting recorded by an Omi pendant, Mexican Spanish:

| Engine | WER | Time for 1 h of audio on a Pixel 11 Pro | Battery per hour of audio | Peak RAM |
|---|---|---|---|---|
| **Parakeet TDT 0.6B v3 int8** (sherpa-onnx) — chosen | 19.0 % (Mac) / 20.9 % (phone) | **≈ 3.5 min** | **≈ 48 mAh (~1 %)** | 1.7–2.0 GB |
| whisper large-v3-turbo q5_0 (whisper.cpp) | 14.4–16.4 % | > 4 h | — | ~0.95 GB |
| whisper small q5_1 (whisper.cpp) | 24.6 % | ≈ 1.5 h | ≈ 240 mAh (~5 %) | 0.6 GB |
| ML Kit GenAI Speech, advanced mode, es-ES | 25.2 % | ≈ 14 min | — | 0.2 GB (system model) |
| ML Kit GenAI Speech, basic mode, es-ES | not measured (language pack never finished downloading) | | | |

Whisper turbo is the most accurate but is two orders of magnitude too slow on a phone CPU; Parakeet
is a transducer with no autoregressive decoder and runs ~20× faster than real time. Full method
and caveats: [docs/research/01-on-device-stt-android.md](docs/research/01-on-device-stt-android.md).

## Repository layout

| Path | What it is |
|---|---|
| [`android/`](android/README.md) | The app: pendant bridge, foreground service, Ogg Opus store, one Compose screen |
| [`spikes/stt-bench-android/`](spikes/stt-bench-android/README.md) | Developer-only benchmark app that runs ML Kit, sherpa-onnx and whisper.cpp on WAV files on a phone |
| [`eval/`](eval/README.md) | Desktop harness: run recognizers, score WER and key-term recall |
| [`docs/adr/`](docs/adr/README.md) | Architecture decision records |
| [`docs/research/`](docs/research/) | Measurements and their reading |
| [`docs/ROADMAP.md`](docs/ROADMAP.md) | Phases, priorities, decision register |
| [`docs/WORKLOG.md`](docs/WORKLOG.md) | What was done, session by session |

## Build

Requirements: JDK 21, Android SDK (compileSdk 37), NDK 29.0.14206865 and CMake 3.31.6, an arm64 phone with Android 12+ (minSdk 31).

```bash
cd android
./gradlew --rerun-tasks testDebugUnitTest assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

`RecordingTest` decodes a generated file with `ffmpeg` if it is installed, and skips that check
otherwise. Use `--rerun-tasks`: incremental `-q` builds have produced a stale APK with exit 0.

## Privacy model

- The manifest has **no `INTERNET` permission**; a unit test fails if one is added.
- Backups are off (`allowBackup=false`, data-extraction rules exclude everything); a test checks it.
- Audio lives in the app's no-backup storage and is never deleted to make room; low space is
  shown on screen instead.
- Evaluation audio and transcripts are never committed (`eval/data/` is ignored): they contain
  other people's voices.

## Known hazards

- The vendor's Omi app empties the pendant's offline memory into its cloud if it connects first.
  Unpair the pendant from it before using this app.
- On pendant firmware older than 3.0.21 the storage command `0x12` deletes a file; the offline
  sync will check the firmware before sending it.

## License

[MIT](LICENSE).
