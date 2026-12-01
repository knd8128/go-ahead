# Go Ahead — Android app

The Omi pendant's BLE link (ported from an earlier, unpublished Android client, uploads removed),
the local record (ADR 0003), and transcription on the phone with export (ADR 0004). Tabs Today /
Search / Settings; a conversation opens with its text and «Export audio» / «Export text»; audio
not transcribed yet is listed too, and several rows or a whole day export as one file.

Two things are not in git and must be fetched once:

- `app/libs/sherpa-onnx-2.0.3.aar`, from the sherpa-onnx v2.0.3 GitHub release
  (sha256 `4c766e2e74c9d33d595338c21fe3b305c73ba45d47e96a235675c33142a2ec50`).
- The speech model, ~640 MB: `./fetch-model.sh` (downloads) or `./fetch-model.sh --from <dir>`.
  Without it the APK builds, but the app says the model is not on the phone.

```bash
./gradlew testDebugUnitTest assembleDebug --rerun-tasks > build.log 2>&1   # never trust -q builds
adb -s <serial> install -r app/build/outputs/apk/debug/app-debug.apk
```

- `pendant/` — `OmiWire.kt` (GATT UUIDs, codec, packet reassembly, button), `LinkState.kt`
  (link ledger, mute, absences), `Recovery.kt` (GATT op queue, discovery watchdog, reconnect
  backoff); `PendantBridge.kt` drives the link; `PendantService.kt` is the
  `connectedDevice` foreground service; `PendantHost.kt` owns the bridge.
- `recording/` — `OggOpus.kt` (RFC 7845 writer), `AudioStore.kt` (durable chunks, `ends.log`).
- `transcription/` (ADR 0004) — `Transcriber.kt` (runs, cursor, open tail), `TranscriptStore.kt`
  (per-day segment log), `Conversations.kt` (split rule, search), `Export.kt` (joined Ogg, `.txt`,
  `.srt`), `OpusDecoder.kt` + `Resampler.kt`, `Parakeet.kt` (sherpa-onnx), `ModelFiles.kt`,
  `TranscriptionHost.kt`; `TranscribeService.kt` holds «Transcribe now» and `ChargingJob`.
- `drive/` (ADR 0001 follow-ups) — the optional copy to the user's own Google Drive:
  `DriveApi.kt` (`HttpDrive`, Drive REST v3, resumable uploads; the only network code),
  `DriveSync.kt` (`DrivePlan` = which conversations are settled, `DriveLedger`, `DriveSync`),
  `DriveCopy.kt` (authorization with `AuthorizationClient`, settings, `DriveJob`). The OAuth
  client is tied to the signing key's SHA-1: a build signed with another key gets «Could not
  connect to Google Drive».
- Tests: `DriveTest`, `PendantWireTest`, `PendantLinkTest`, `PendantRecoveryTest`,
  `RecordingTest`, `TranscriptionTest` and `LocalizationTest` (`RecordingTest`'s decode check needs `ffmpeg` on the PATH or in `/opt/homebrew/bin`; skipped without it).

Not built yet: the pendant's offline-storage sync. ⚠️ On firmware < 3.0.21 command `0x12` DELETES a file.
