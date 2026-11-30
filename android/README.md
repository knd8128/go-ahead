# Diga Usted — Android app

Phase 1: the Omi pendant's BLE link (ported from an earlier, unpublished Android client, uploads removed) and
the local record (ADR 0003). One screen: «Usar el collar», the link's facts, minutes per day.

```bash
./gradlew testDebugUnitTest assembleDebug --rerun-tasks > build.log 2>&1   # never trust -q builds
adb -s <serial> install -r app/build/outputs/apk/debug/app-debug.apk
```

- `pendant/` — `OmiWire.kt` (GATT UUIDs, codec, packet reassembly, button), `LinkState.kt`
  (link ledger, mute, absences), `Recovery.kt` (GATT op queue, discovery watchdog, reconnect
  backoff); `PendantBridge.kt` drives the link; `PendantService.kt` is the
  `connectedDevice` foreground service; `PendantHost.kt` owns the bridge.
- `recording/` — `OggOpus.kt` (RFC 7845 writer), `AudioStore.kt` (durable chunks, `ends.log`).
- Tests: `PendantWireTest`, `PendantLinkTest`, `PendantRecoveryTest` and
  `RecordingTest` (its decode check needs `ffmpeg` on the PATH or in `/opt/homebrew/bin`; skipped without it).

Not built yet: the pendant's offline-storage sync. ⚠️ On firmware < 3.0.21 command `0x12` DELETES a file.
