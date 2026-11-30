# 0001. Everything stays on the phone; transcription runs on demand and while charging

- **Status:** accepted
- **Date:** 2026-11-29
- **Deciders:** maintainer
- **Related:** [0002](0002-the-recognizer-is-chosen-by-measurement.md)

## Context

The app is for a few Omi pendant owners with Android phones. Three proposals were drawn on
2026-11-29: A (all on the phone), B (phone + a server: summaries, to-dos, "ask your day"),
C (on-demand meeting minutes through a server). A was chosen, with three changes:
transcription also on demand, not only while charging; export of audio and transcripts; and a
quality evaluation of the recognizer before it is chosen.

## Decision

- The phone is the only place the audio and the text live. No backend, no cloud speech-to-text,
  no account. The user takes data out only through an explicit export.
- Pipeline on the phone: BLE bridge (Opus frames, as the pendant sends them) → durable queue on
  disk → conversation files → a speech gate (Silero VAD) → the recognizer → transcript.
- Transcription has two triggers:
  1. **On demand**: «Transcribir ahora» on a conversation or on the day; runs as a foreground
     service with a visible notification, so Android does not kill it.
  2. **While charging**: a WorkManager job with `setRequiresCharging(true)` drains whatever is
     pending.
  The conversation is transcribed as one continuous stream (an earlier measurement on the same
  kind of audio went from 20.5 % to 14.0 % WER when the recognizer got the sentence instead of the VAD cut).
- Export through the Android share sheet: audio as the original Opus in an Ogg container
  (`.ogg`; no re-encoding), transcripts as `.txt` and `.srt` with timestamps; a day or a range as
  a `.zip`.
- No summaries, to-dos or chat in this product (that was proposal B).

## Alternatives considered

- **B, server-side transcription and digest.** Best quality and reuse, but it needs a server,
  per-person model cost, accounts and a privacy notice. Discarded for now.
- **C, on-demand minutes.** Loses everything that was not started by hand. Discarded.
- **Transcribe only while charging.** Rejected: users want a transcript when they need it, not the next morning.

## Consequences

- Quality is capped by what a phone can run; that is why ADR 0002 measures before choosing.
- Battery and storage are real costs: a model of 0.2–0.7 GB plus ~14 MB of Opus per hour of audio.
- On-demand transcription of a long conversation takes minutes; the UI shows progress and keeps
  the partial result.
