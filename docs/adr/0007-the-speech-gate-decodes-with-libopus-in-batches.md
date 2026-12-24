# 0007. The speech gate decodes with libopus, in batches, and users install a release build

- **Status:** accepted
- **Date:** 2026-12-24
- **Deciders:** maintainer
- **Related:** ADR 0003 (the chunks), ADR 0004 (the split by speech), `src/main/cpp/`,
  `transcription/NativeOpus.kt`, `transcription/SpeechMarks.kt`, `recording/Usage.kt`

## Context

A user with transcription off reported Go Ahead at 30.9 % of the phone's battery use on a day with
one minute of screen, and a warm phone. With transcription off the one heavy piece of work left is
the speech gate: every 30 s chunk is decoded and heard by Silero, 2 880 times on a full day.

Measured on 2026-12-24 on an arm64 emulator (CPU of the app's own process, per 30 s chunk):

| Step | 0.11.0 path | Now |
|---|---|---|
| Decode to 16 kHz | 252–275 ms (MediaCodec, 48 kHz, resampled in Kotlin; ≈ 1 500 trips to the codec's process) | 14–15 ms (libopus straight to 16 kHz) |
| Silero | 96–110 ms (a new session per chunk) | 90–97 ms (one session per batch) |
| Reading the day's list and marks | 10–21 ms, every chunk | the same, once per batch |

The codec's own process is not in those numbers, so MediaCodec's real cost was higher. The published
APK was also a debug build; on this path that made little difference (decode 275 against 262 ms), so
it is **not** the cause of the battery use, but a debuggable app lets anyone with the phone
unlocked and USB debugging on read the recordings through `run-as`.

## Decision

- The gate decodes with libopus 1.5.2 (BSD), built from source by CMake, which downloads it pinned
  by SHA-256, behind one JNI function. If the library does not load it falls back to MediaCodec.
- The transcriber keeps MediaCodec: its accuracy was measured on that path (ADR 0002).
- Chunks are heard ten at a time (5 min). The Drive copy asks for the marks up to date before it
  plans, and so does the screen when it opens.
- One Silero session per batch, `reset()` between chunks; on the test chunks it gives the same
  speech as a new session each time.
- Users get `assembleRelease`, not debuggable and not shrunk, signed with the key of every earlier
  APK, so it installs over them and the Drive OAuth client still answers.
- The app counts what it does per day (`Usage`: CPU, chunks heard, Drive runs, uploads, places,
  connections, scans), keeps a week, and writes it only in the diagnosis file the user shares.

## Consequences

- The gate's own CPU drops from about 0.4 s to 0.1 s per chunk, ≈ 19 to ≈ 5 min per full day on
  the emulator. **The effect on a phone's battery is not measured**, and this is not shown to be all
  of the 30.9 %: the Bluetooth link carries ≈ 50 packets a second whatever the app does.
- The build needs the NDK and CMake, and the network the first time.
- libopus and MediaCodec do not give identical samples: speech marks can move by some tens of
  milliseconds, below the 1 s of padding around them (one stretch end moved by 0.7 s in the test).

## Alternatives considered

- Hearing only on the charger: conversations would not end on silence until night.
- Android's low-power Bluetooth connection for everyone: it can lose audio, and it has not run on a
  real pendant. It ships as a switch, off.
