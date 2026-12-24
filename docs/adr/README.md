# ADR index

Architecture Decision Records. Numbered, never deleted; a changed decision is
superseded by a new ADR, and the status notes it here.

| ADR | Title | Status |
|---|---|---|
| 0001 | [Everything stays on the phone; transcription runs on demand and while charging](0001-everything-stays-on-the-phone.md) | accepted |
| 0002 | [The recognizer is chosen by measurement on pendant audio](0002-the-recognizer-is-chosen-by-measurement.md) | proposed |
| 0003 | [Pendant audio is stored as Ogg Opus chunks, never evicted](0003-audio-is-stored-as-ogg-opus-chunks.md) | accepted |
| 0004 | [Transcription is a resumable per-day segment log; conversations are read from it](0004-transcription-is-a-resumable-segment-log.md) | accepted |
| 0005 | [The app writes two settings to the pendant: the LED and the buzz](0005-the-app-writes-two-settings-to-the-pendant.md) | accepted |
| 0006 | [The app brings home the pendant's offline audio, when the user turns it on](0006-the-app-brings-home-the-pendants-offline-audio.md) | accepted |
| 0007 | [The speech gate decodes with libopus, in batches, and users install a release build](0007-the-speech-gate-decodes-with-libopus-in-batches.md) | accepted |
| 0008 | [Audio already in Drive can leave the phone by itself, if the user asks for it](0008-audio-in-drive-can-leave-the-phone.md) | accepted |

Follow-ups of 2026-12-02 (0.5.0, the second round of user feedback): ADR 0001 covers the phone's
own microphone and the place a conversation started, ADR 0003 the deletion the user asks for by
date, ADR 0004 the export cut into parts.

Follow-ups of 2026-12-02 (0.6.0, the third round): ADR 0001 covers the app as a bridge with
transcription off, the place file as its own `hora,lat,lon` stream in Drive, the Drive folder the
user names and the recording that outlives the window; ADR 0004 covers transcription as a setting
and the audio that will have no text.

Follow-ups of 2026-12-06 (0.7.0, the fourth round): ADR 0004 covers the conversation split by
speech when the phone does not transcribe, and the split and the upload wait as settings; ADR 0005
is new (the pendant's LED and buzz).

Follow-ups of 2026-12-13 (0.10.0): ADR 0006 is new (the offline sync); ADR 0004 covers the late
chunks it brings home behind the cursor; ADR 0005 covers the two writes it adds behind the switch.
