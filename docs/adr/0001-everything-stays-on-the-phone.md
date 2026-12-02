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

## Follow-up (2026-11-30): optional copy to the user's own Google Drive

The maintainer asked for the Google Cloud app that lets the phone copy each day's audio and text
to the user's own Drive. This stays inside the rule above: it is an export the user switches on
once, it goes straight from the phone to the user's storage, and no server of ours is in the path.

- Google Cloud project `go-ahead-app`, Drive API on, consent screen «Go Ahead», External,
  **in production** (not Testing, whose grants expire after 7 days).
- Only scope: `https://www.googleapis.com/auth/drive.file` (non-sensitive: the app sees only the
  files it created), so no Google verification is needed.
- Android OAuth client «Go Ahead Android»:
  `47333071034-t5g5m7mo23b7ut2egqa1u25dg9mu9g8n.apps.googleusercontent.com`, package
  `com.liveratti.digausted`, SHA-1 `7D:3E:3B:12:C3:0E:97:2D:3A:C0:F4:E6:22:28:A5:10:3A:15:F4:68`
  (the key the published APKs are signed with). ⚠️ A different signing key means a new client.
- Home page and privacy policy: the repo and `PRIVACY.md` (authorized domain `github.com`).
- Client side (not built yet): Google Identity Services `AuthorizationClient` with `drive.file`,
  Drive REST v3 resumable uploads, a switch in Settings, off by default.

## Follow-up (2026-12-01): the Drive copy, client side

Built in `android/.../drive/`. What it does, so the rule above stays checkable:

- The manifest now holds `INTERNET` and `ACCESS_NETWORK_STATE`. The only code that opens a
  connection is `HttpDrive` (Drive REST v3 at `www.googleapis.com`), and it runs only when the
  user has turned «Copy to Google Drive» on in Settings, which first shows Google's own consent
  screen (`AuthorizationClient`, scope `drive.file`, no Google Sign-In account linking).
- What is copied: inside a «Go Ahead» folder, one folder per day; per transcribed conversation
  its audio (`.ogg`, the same joined file as the manual export) and text (`.txt`, `.srt`).
  Audio not transcribed yet is not copied: a piece's boundaries change when it is transcribed,
  and copying it early would leave duplicates. With «Transcribe without waiting to charge» on
  (the default) that is a delay of minutes.
- A conversation is copied once it is settled (another one follows it, or 15 min without new
  text and no waiting audio within the 3 min split); if it grows after all, its files are
  replaced in place. A ledger in `noBackupFilesDir/drive/ledger.json` keeps Drive ids and
  fingerprints, so nothing is uploaded twice. What the user deletes in Drive stays deleted until
  its conversation changes; deleting the whole «Go Ahead» folder starts the copy over.
- When: a periodic job (1 h) and a one-off after each transcription run and when the user turns
  it on, on unmetered networks unless the user turns «Only on Wi-Fi» off, never with the battery
  low. Uploads are resumable in 4 MB pieces.
- Turning it off stops the jobs; files already in Drive stay. If Google asks for consent again
  (access removed in the Google Account), the background run stops and Settings shows «Authorize».

## Follow-up (2026-12-02): the phone's own microphone, and where a conversation started

0.5.0 adds two sources of data the rule above has to cover. Both stay on the phone, and both are
off until the user turns them on.

- **The microphone of the phone** (`recording/MicRecorder.kt`, `recording/MicService.kt`). The
  user asked to be able to record without wearing the pendant. It produces the same 20 ms Opus
  packets and the same chunk files as the pendant, so nothing downstream changes, and the chunk's
  tags say which of the two recorded it. `RECORD_AUDIO` is asked for the first time the user taps
  «Record with this phone», the service runs in the foreground with a notification and a stop
  action, and only `MicRecorder` opens `AudioRecord` (guard test in `RecordingTest`). One source
  at a time: starting the microphone pauses the pendant and stopping it turns the pendant back on,
  with the paused flag on disk so a process death cannot leave the user silently not recording.
- **Where a conversation started** (`recording/Places.kt`). The user asked for the coordinates of
  each conversation so his cloud assistant can place it. With «Save where it was recorded» on, the
  phone takes a fix when audio starts after a pause of more than 3 min, and at most every 10 min
  while it records; a fix is a line in `noBackupFilesDir/places/<day>.jsonl` and never leaves the
  phone by itself. An export then carries one more text file with, per conversation, the time, the
  coordinates, the accuracy and a plain `maps.google.com` search link; with the Drive copy on it
  goes to Drive with the rest. `ACCESS_COARSE_LOCATION`/`ACCESS_FINE_LOCATION` are asked for by
  that switch alone, `FOREGROUND_SERVICE_LOCATION` (not background location) is what lets the fix
  happen with the screen off, and only `Places.kt` touches `android.location` (guard test).
  ⚠️ This is why `PendantLinkTest` no longer asserts that the manifest holds no location
  permission: what that assertion protected — the pendant's BLE scan never dragging location in —
  is now checked where it belongs (`neverForLocation` on the scan, and no location in the
  pendant's own code).
