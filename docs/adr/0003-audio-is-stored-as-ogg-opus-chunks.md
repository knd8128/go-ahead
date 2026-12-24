# 0003. Pendant audio is stored as Ogg Opus chunks, never evicted

- **Status:** accepted
- **Date:** 2026-11-30
- **Deciders:** maintainer
- **Related:** [0001](0001-everything-stays-on-the-phone.md), `android/app/src/main/java/com/liveratti/digausted/recording/`

## Context

Phase 1 ports the pendant bridge of an earlier, unpublished Android client, which keeps chunks
in a JSON upload queue (base64 packets) that empties into a server; Diga Usted has no server (ADR 0001), so the
chunks ARE the record. ADR 0001 also promises audio export as the original Opus in Ogg, and
Phase 2 must decode the audio on the phone for the recognizer.

## Decision

1. Every ~30 s chunk the bridge cuts is written as one standard **Ogg Opus file** (RFC 7845),
   with the pendant's packets unchanged (no re-encode), at
   `noBackupFilesDir/audio/<local yyyy-MM-dd>/<startMs>-<durationMs>.ogg`. Duration comes from
   each packet's TOC byte, not from an assumed 20 ms.
2. Each file is written to a dot-file, fsynced and renamed: readers see whole files only, and a
   crash loses at most the ≤ 30 s still in RAM.
3. **Nothing is evicted to make room.** Low disk (< 500 MB) is shown on screen.
4. A double tap on the pendant appends an epoch-ms line to `ends.log`: hand-given conversation
   boundaries for Phase 2's per-conversation transcription.
5. Backups are off (`allowBackup=false`, data-extraction rules exclude everything), and the
   manifest has no `INTERNET` permission. Tests wall both.

## Alternatives considered

- **The earlier client's JSON upload queue.** Rejected: 33 % base64 overhead, not playable, and a second step to export.
- **One growing file per day.** Rejected: a crash mid-append can corrupt the day; small files
  are atomic and map onto conversations later.
- **A database (Room) of packets.** Rejected for now: no query needs it yet; the folder sort is
  the timeline. Phase 3's search may add an index beside the files, not instead of them.

## Consequences

- Export is a share of existing files (or a concatenation into one Ogg for a range).
- Decoding for transcription can use Android's MediaExtractor/MediaCodec, no native Opus lib.
- Pre-skip is 0 (the pendant encoder's lookahead is unknown); at most a few ms of warm-up plays.

## Verification

- 2026-11-30: `RecordingTest` (9 tests) — Ogg CRC vector, TOC durations, page layout, ffmpeg
  decodes a file built from libopus packets to the same 3.00 s, store naming/day/drops/ends,
  no network code or permission, backups off. Not yet verified with a real pendant's packets.

## Follow-up (2026-12-02): the user may let go of dates, and the phone may be the source

Two changes in 0.5.0 touch the store. Point 3 above stands: **the app still never evicts
anything to make room.**

- **Deletion is the user's, by date, and only there.** The user asked to see what is kept on the
  phone and to let go of part of it («the three oldest months»). Settings → «Recordings on this
  phone» shows the span and the weight, offers «more than 1 / 3 / 6 months old» and a pair of date
  pickers, and deletes only after a dialog that names the days and the amount. It deletes a day's
  audio, its transcript (segments and cursor) and its places together, cancelling any transcription
  run first; `recording/Purge.kt` chooses the days and `AudioStore.deleteDay` refuses a name that
  is not a `yyyy-MM-dd` day of the store.
- **A chunk may come from the phone's own microphone**, with the same name and layout; the tag
  `ENCODER` says which source wrote it. See the ADR 0001 follow-up of the same date.

## Follow-up (2026-12-24, 0.12.0)

Point 3 gets one exception, off by default: ADR 0008 lets the user have the audio already confirmed
in Drive leave the phone after 7, 14 or 30 days. Low disk still deletes nothing.
