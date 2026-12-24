# Go Ahead — Android app

The Omi pendant's BLE link (ported from an earlier, unpublished Android client, uploads removed),
the local record (ADR 0003), and transcription on the phone with export (ADR 0004). Tabs Today /
Search / Settings; a conversation opens with its text and «Export audio» / «Export text»; audio
not transcribed yet is listed too, and several rows or a whole day export as one file, cut into
parts when it would pass 50 MB or 9 h. Today also carries the phone's own microphone, a filter by
named hours of the day and a calendar; Settings carries those hours, the places switch, what is
kept on the phone (and letting go of it by date) and light / dark.

Two things are not in git and must be fetched once:

- `app/libs/sherpa-onnx-2.0.3.aar`, from the sherpa-onnx v2.0.3 GitHub release
  (sha256 `4c766e2e74c9d33d595338c21fe3b305c73ba45d47e96a235675c33142a2ec50`).
- The speech model, ~640 MB: `./fetch-model.sh` (downloads) or `./fetch-model.sh --from <dir>`.
  Without it the APK builds, but the app says the model is not on the phone.

```bash
./gradlew testDebugUnitTest assembleRelease --rerun-tasks > build.log 2>&1   # never trust -q builds
adb -s <serial> install -r app/build/outputs/apk/release/app-release.apk
```

Users get the release build (ADR 0007), signed with the machine's default debug keystore like every
earlier APK. It needs NDK 29.0.14206865 and CMake 3.31.6; CMake downloads libopus 1.5.2 (BSD) once,
pinned by hash.

- `pendant/` — `OmiWire.kt` (GATT UUIDs, codec, packet reassembly, button), `LinkState.kt`
  (link ledger, mute, absences), `Recovery.kt` (GATT op queue, discovery watchdog, reconnect
  backoff); `PendantBridge.kt` drives the link; `PendantService.kt` is the
  `connectedDevice` foreground service; `PendantHost.kt` owns the bridge.
- `recording/` — `OggOpus.kt` (RFC 7845 writer), `AudioStore.kt` (durable chunks, `ends.log`),
  `MicRecorder.kt` + `MicService.kt` (the phone's own microphone, same chunks as the pendant;
  the pendant pauses while it runs), `Places.kt` (where a recording started, off by default),
  `Purge.kt` (what is on disk, and the deletion the user asks for by date), `Usage.kt` (what the app
  did each day, for the diagnosis file).
- `transcription/` (ADR 0004) — `Transcriber.kt` (runs, cursor, open tail), `TranscriptStore.kt`
  (per-day segment log), `Conversations.kt` (split rule, search), `Export.kt` (joined Ogg, `.txt`,
  `.srt`), `OpusDecoder.kt` + `Resampler.kt`, `NativeOpus.kt` (libopus, for the speech gate), `Parakeet.kt` (sherpa-onnx), `ModelFiles.kt`,
  `TranscriptionHost.kt`, `SpeechMarks.kt` (the split by speech of audio without text, in both modes since 0.9.0), `Days.kt` (one day as the screen reads it); `TranscribeService.kt` holds «Transcribe now» and `ChargingJob`.
- `drive/` (ADR 0001 follow-ups) — the optional copy to the user's own Google Drive:
  `DriveApi.kt` (`HttpDrive`, Drive REST v3, resumable uploads; the only network code),
  `DriveSync.kt` (`DrivePlan` = which conversations are settled, `DriveLedger`, `DriveSync`),
  `DriveCopy.kt` (authorization with `AuthorizationClient`, settings, `DriveJob`, retry from the status map). The OAuth
  client is tied to the signing key's SHA-1: a build signed with another key gets «Could not
  connect to Google Drive».
- `ui/` — `Theme.kt` (proposal A on paper and on the dark ground, one `Shades` per ground),
  `Parts.kt` (card, chip, switch row), `Player.kt`, `Calendar.kt`, `Windows.kt`, `Storage.kt`.
- Tests: `ReleaseTwelveTest` (0.12.0: reconnect waits, place retries, names in Drive, letting go of audio), `ReleaseNineTest` (0.9.0: audio to Drive before its text, failure codes, link outages and the diagnosis file), `ReleaseEightTest` (0.8.0: single tap opens apps, Drive upload time), `ReleaseSevenTest` (0.7.0: split by speech, gaps, pause schedules, pendant settings, single tap, Drive marks), `DriveTest`, `PlacesTest`, `PendantWireTest`, `PendantLinkTest`, `PendantRecoveryTest`,
  `RecordingTest`, `TranscriptionTest`, `ExportPartsTest`, `WindowsTest`, `StorageTest`,
  `ThemeTest` and `LocalizationTest` (`RecordingTest`'s decode check needs `ffmpeg` on the PATH or in `/opt/homebrew/bin`; skipped without it).

The pendant's offline-storage sync (ADR 0006) runs only with the user's switch on: `pendant/OfflineSync.kt`
drives the pure engines in `OmiStorage.kt` (ring, firmware ≥ 3.0.21) and `OmiFileStorage.kt` (files, older).
⚠️ On firmware < 3.0.21 command `0x12` DELETES a file; the files engine never sends it.
