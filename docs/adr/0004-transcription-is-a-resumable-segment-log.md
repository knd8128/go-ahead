# 0004. Transcription is a resumable per-day segment log; conversations are read from it

- **Status:** accepted
- **Date:** 2026-11-30
- **Deciders:** maintainer
- **Related:** [0001](0001-everything-stays-on-the-phone.md), [0002](0002-the-recognizer-is-chosen-by-measurement.md), [0003](0003-audio-is-stored-as-ogg-opus-chunks.md), `android/app/src/main/java/com/liveratti/digausted/transcription/`

## Context

Phase 2 has to turn the stored chunks (ADR 0003) into text on the phone, through two triggers
(ADR 0001): «Transcribe now» and a job while charging. The pendant streams the whole time it is
connected, silence included, so a day is not a list of conversations until something listens for
speech. A run can be stopped at any moment: Android ends a plain job after about ten minutes, the
user can close the app, the phone can die. The proposed engine (ADR 0002) is Parakeet TDT v3 int8,
measured with Silero VAD cuts of at most 20 s; it is a 670 MB model and the app has no network.

## Decision

1. **Pipeline:** chunk (Ogg Opus) → MediaExtractor/MediaCodec → 48 kHz PCM → windowed-sinc
   decimation to 16 kHz → Silero VAD (min silence 0.4 s, max speech 20 s) → Parakeet greedy, 4
   threads: exactly the configuration measured in Phase 0. Chunks with no hole between them
   (≤ 1.5 s) are one **run**, fed to one VAD, so speech crossing a chunk boundary is one segment.
2. **Storage:** `noBackupFilesDir/transcripts/<day>.jsonl`, one segment per line with wall-clock
   start and end (epoch ms) and text, appended and fsynced one at a time; `<day>.cursor` records
   audio listened to that held no speech. The day's cursor is the later of the two, so it never
   disagrees with the segments. A stopped run loses nothing finished and repeats nothing.
3. **Open tail:** the last run of a day, if it ended less than 2 min ago, is not flushed: speech
   still open waits and is heard whole on the next run.
4. **Conversations are not stored.** They are read from the segments: a new one after 3 min with
   no speech, or after a double tap on the pendant (`ends.log`). Changing the rule re-reads, never
   migrates.
5. **Triggers:** «Transcribe now» is a foreground service (`mediaProcessing` on Android 15+,
   `dataSync` before; Android 15's 6 h limit stops it cleanly). Charging is a persisted periodic
   **JobScheduler** job (30 min, requires charging) that works in 8 min slices; slices add up
   because the log resumes. One run at a time, per process.
6. **The model ships in the APK's assets**, uncompressed, and is copied once to
   `noBackupFilesDir/models` the first time it is needed (sherpa-onnx loads from a path). The build
   bundles it when `android/fetch-model.sh` has filled `android/model-assets/` (gitignored).
7. **Export** joins a conversation's chunks into one Ogg Opus file with the pendant's own packets,
   filling holes with 20 ms Opus silence frames so the file's clock is the day's clock; text goes
   out as `.txt` (clock times) and `.srt` (timed against that file), through the share sheet.

## Alternatives considered

- **Transcribe per conversation, whole.** Better for Whisper (14.0 % vs 20.5 % WER), but Parakeet
  was measured with VAD cuts, and conversations cannot be known before speech is detected.
- **WorkManager for the charging job.** Adds a dependency and `ACCESS_NETWORK_STATE` to the
  manifest; its long-running mode needs a foreground service started from the background, which
  Android 12+ may refuse. A plain job in resumable slices needs neither.
- **Downloading the model on first use.** Impossible without the INTERNET permission (ADR 0001).
- **A Play asset pack** (fast-follow or on-demand) would give a real path and avoid the copy;
  it needs Play distribution, which is not decided. It is the way to drop the copy later.
- **A database for segments.** No query needs one yet; Phase 3 search scans a few days of text.

## Consequences

- The model is on disk twice (≈ 1.3 GB: APK plus the copy) and the APK is ≈ 730 MB.
- Conversation boundaries are a pure function of the log, so the 3 min rule can be tuned freely.
- The pendant's offline sync (Phase 1) will add chunks *before* a day's cursor; when it lands, it
  must move the cursor back to the earliest synced chunk, or that audio is never transcribed.
- The timestamps assume the decoded length matches the chunk's name (ADR 0003 derives it from TOC
  bytes); drift within a run is a few ms.

## Verification

- 2026-11-30: `TranscriptionTest` (10 JVM tests): log and torn line, runs, a sentence across a
  chunk boundary, stop-and-resume equals one run, open tail, conversation splits, accent-blind
  search, `.srt`/`.txt`, joined Ogg with silence fill, resampler.
- 2026-11-30: emulator (API 36.1, arm64), the 729 MB APK; 264.6 s of Spanish meeting audio
  re-encoded as 30 s Opus chunks: model copied, loaded in 11.7 s, run finished in 86 s; 51
  segments, 88 % word-sequence agreement with the Phase 0 bench output on the phone; exported Ogg
  264.62 s; share sheet opens for audio and for text. The charging job is scheduled (periodic,
  persisted); its run while charging is not verified yet.

## Follow-up — 2026-11-30: audio before text, joined exports, transcription off the charger

After the first day on a user's phone (0.2.0):

- **Audio not transcribed yet is listed** (`Conversations.untranscribed`): everything after a
  day's cursor, grouped by the same rule as conversations (a double tap, or 3 min without audio
  between chunks). Its rows say it is not transcribed yet and export audio only. Nothing is
  stored for it; it is read from the chunks and the cursor like everything else.
- **Several pieces export as one file.** Rows (or a whole day) are selected and exported as one
  Ogg: holes inside a piece are filled with silence as before, nothing is added *between* pieces,
  so a day's file is its audio, not 24 h. The `.txt` holds each conversation with its clock
  times; the `.srt` is timed on that same joined file (`Export.layout`, from the chunks' recorded
  lengths, without reading audio). The Ogg is streamed to disk (`OggOpus.Writer`), never held
  in memory. The selection is kept as time ranges, so a piece transcribed while selected stays
  selected.
- **Transcription off the charger** is a setting, on by default: a second schedule of the same
  job, every 15 min with `setRequiresBatteryNotLow`, no charger. The charging schedule stays.
  Reason: the users would rather not wait for the night, and Parakeet costs about 48 mAh per hour
  of audio (Phase 0). Turning it off cancels that schedule.

Verified on the emulator (API 36.1) with synthetic Spanish chunks: untranscribed rows, «Whole
day» → one 27.48 s Ogg of three pieces (27.456 s of chunks) that ffmpeg decodes; `.txt`/`.srt`
timed on it; a selected piece transcribed by the background job stays selected; the switch
schedules and cancels job 3. 72 JVM tests (3 new). Not yet seen on a user's phone.

## Follow-up (2026-12-02): an export is cut into parts that fit

The user feeds the exported audio to a cloud assistant that refuses a file over 50 MB or longer
than 9 h, and a whole day already passes both. `Export.parts` now cuts a selection into as few
parts as possible, always between chunks, so no audio is lost and no part is re-encoded: a part
is itself a list of conversation groups, joined by the same `joinOgg` and timed by the same
`layout`, and each part's text is trimmed to what is said inside it (`Export.said`). One part
keeps the old name; several get `_1-3`, `_2-3`… Sizes come from the chunk files' lengths and the
silence that joins them, so planning the cut reads no audio.

## Follow-up (2026-12-02, 0.6.0): transcription is a setting, and audio that will have no text

The user asked to be able to turn transcription off entirely and leave the app a bridge for the
audio. This ADR does not change: the segment log per day and its cursor stay the record of what
has been transcribed, so nothing is lost and nothing is transcribed twice.

- Off, `ChargingJob.schedule` cancels both schedules, `mayRun` is false and `TranscribeService`
  stops itself, so no engine is loaded. The cursor stays where it was; turning it back on
  resumes there.
- What the copy sends changes with it. With text, a conversation waits for its text and is copied
  once settled, as before. Without, audio no longer waits for a transcript it will never get: the
  day's pieces (`Conversations.untranscribed`, plus whatever already had text) are copied as
  audio, each named by the moment it started (`Export.baseName(startMs, zone)`) so a piece that
  grows keeps its name, and no `.txt` or `.srt` is planned at all. A piece still settles the same
  way — another piece follows it, or it has been quiet for 15 min.
- The days to copy no longer come from the transcripts alone (with transcription off there are
  none): the plan reads the recording's own days and the place log's days too.

## Follow-up (2026-12-06, 0.7.0): the split by speech, and the two gaps as settings

- **The gap that ends a conversation is a setting** (`ConversationOptions`: 1, 2, 3, 5 or 10 min,
  default 3). The same value splits transcribed conversations (`Conversations.of(splitMs)`) and the
  untranscribed pieces.
- **With transcription off, silence is heard on the phone.** A pendant that streams all day never
  leaves a hole, so a bridge-mode piece only ended on a double tap or a disconnect. Each new chunk
  now goes through Silero VAD (`SpeechMarker`, a fresh `SileroGate` per 30 s chunk, the model copied
  alone by `ModelFiles.installGate`), and its speech stretches go to `<day>/speech.log` (`c` = chunk
  heard, `s` = speech). `Conversations.untranscribed(marks)` cuts at the user's gap between speech
  stretches, padded 1 s; a chunk not heard yet counts whole, so nothing is dropped while the gate
  catches up. With transcription on, the recognizer's own segments do this and the log is not written.
- **The upload wait is a setting** (1, 3, 5 or 15 min after the conversation closes, default 5;
  `DriveJob.settleDelayMs` = split + wait + 30 s). `DrivePlan.settled` waits for the longer of the two.
- **The Drive ledger remembers failures and finished days.** A failed upload is marked until the same
  file goes up (the red bar); a day older than yesterday that is fully in Drive is marked done and the
  next runs skip it (one folder name; renaming or clearing starts over).
- **The screen reads one day at a time** (`Days.read`): today, the day shown and the days opened; the
  search tab builds its index only when opened. Before, every status tick (1 s) listed every chunk of
  every day on the main thread and every 10 s re-read every day's text.

## Follow-up (2026-12-13, 0.10.0): late chunks, instead of moving the cursor back

The Consequences above said the offline sync would move a day's cursor back. It does not: the cursor
is the later of its file and the last segment's end, so it cannot move back, and if it could, the
cursor's pass would hear audio that already has text again. Instead each chunk the sync brings home
is listed in `<day>.late` before it is filed (ADR 0006). `Transcriber.day` first runs the cursor's
pass over everything not late (a late chunk at or after the cursor stops being late and is heard in
order), then a late pass that hears each run of late chunks whole and only appends segments; the
list empties as they are heard. `Conversations.untranscribed`, `pendingMs`, the status map and the
Drive copy count late chunks as waiting wherever they fall. `OfflineAudioTest`.

