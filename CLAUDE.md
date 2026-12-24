# Go Ahead (Diga Usted)

An Android app that reads an Omi pendant over Bluetooth, keeps the audio on the phone and
transcribes it on the phone. Not for sale. **This repository is public.**

## Start of every session

1. Read `docs/ROADMAP.md` — current priorities and the latest decisions.
2. Read the newest 2–3 entries of `docs/WORKLOG.md`.
3. If a task touches an area with an ADR, read that ADR first (`docs/adr/README.md` is the index).
4. If `CLAUDE.local.md` exists, read it: the maintainer's private notes (never committed).

## While working

- A decision with lasting consequences gets an ADR (`docs/adr/`), numbered, from `0000-template.md`, added to the index. Accepted ADRs are never edited away: supersede them or add a dated `## Follow-up`.
- Verify for real: tests, a real phone with a real pendant, the eval harness — never "should work".
- Secrets are referenced by name, never pasted into the repo.

## End of every session

Worklog entry, roadmap register (every idea discussed, including the "no"), ADRs, commit, push.

## Rules

- ⚠️⚠️ **Public repo: nothing private in a tracked file.** No names of users or third parties, no phone numbers, message ids, private hosts or paths, meeting content, personal quotes. Users are "the users"; private context goes to `CLAUDE.local.md`.
- Everything in this repo is English. User-facing text lives only in string resources: English in `res/values`, Mexican Spanish in `res/values-es` (`LocalizationTest` fails on a hardcoded Spanish literal or a missing translation).
- Keep this file under 7 KB. Long history goes to the worklog; this file keeps one index line per milestone.
- ⚠️⚠️ **Nothing leaves the phone unless the user exports it** (ADR 0001): no backend, no cloud STT, no analytics that carry content.
- ⚠️⚠️ **A model is chosen by measurement on pendant audio, never by a model card** (`eval/README.md`).
- The app name is **Go Ahead** in every language (`app_name`, not translatable). «Diga usted» is only the Spanish value of the localized `main_title`. Neither is ever explained in the product or the docs.

## Current state — index

- 🚧 Phase 3, the sixth round: 0.12.0 (2026-12-24, released to both users) — cheaper speech gate and release
  builds (ADR 0007), reconnect waits, upload rhythm, «Upload now», audio in Drive can leave the phone (ADR 0008).
- 🚧 Phase 0, choosing the recognizer: `eval/` + `docs/research/01-on-device-stt-android.md`. Parakeet TDT v3 int8 (ADR 0002): 20.9 % WER, 1 h ≈ 3.5 min and ≈ 48 mAh on a Pixel 11 Pro. whisper.cpp is too slow on a phone; ML Kit advanced 25.2 %, fallback only; ML Kit basic unmeasured.
- 🚧 Phase 2, transcription and export: `android/.../transcription/`, ADR 0004 (+ follow-ups). Runs on a user's phone (0.2.0); 0.3.0 adds untranscribed audio, joined multi/day export and off-charger transcription. Drive copy (`drive/`, ADR 0001 follow-ups) and the audio player released in 0.4.0 (2026-12-01); 0.4.1 swaps A's teal for an aubergine accent `#5B2B66`.
- 🚧 Phase 3, the fifth round's large asks: 0.9.0 (2026-12-13) — audio to Drive without waiting for
  transcription (ADR 0001 follow-up), the per-conversation status map with retry, the pendant
  connection screen and shareable diagnosis (`pendant/LinkReport.kt`).
- 🚧 Phase 3, the fifth round: 0.8.0 (2026-12-07, released to both users) — the small and medium asks: notification that
  comes back and shows the app's icon, colour-blind marks, location on Today, single tap opens apps
  (`pendant/BackgroundStart.kt`). The large asks wait (roadmap 2026-12-07).
- 🚧 Phase 3, the fourth round: 0.7.0 (2026-12-06) answers a user's thirteen asks — four tabs and one
  day at a time (the slowness: the whole history re-listed every second), pause schedules, the
  coloured upload bar, split and upload wait as settings, the split by speech with Silero VAD in
  bridge mode, charging, LED level, buzz and single tap (ADR 0005: the app writes two pendant settings).
- 🚧 Phase 3, what the users asked for: 0.6.0 (2026-12-02) answers the third round — the place
  file as its own `hora,lat,lon` stream that also reaches Drive (it was only ever in an export,
  which is the bug a user reported), transcription as a switch so the app can be a bridge for the
  audio alone, the Drive folder the user names, and the ongoing notification with the pendant's
  battery and the last backup plus «Detener». Follow-ups on ADRs 0001 and 0004. 0.6.1 (same day)
  wakes the Drive copy after each chunk when transcription is off (bridge mode never uploaded).
  ⚠️ A new mode needs its own trigger, not only its own plan.
- 🚧 Phase 3, the second round: 0.5.0 (2026-12-02) answers the second round of feedback — named hours of the day as a filter, a calendar, exports cut under 50 MB / 9 h, what is kept on the phone and deleting it by date, the phone's own microphone, transcription off the charger unless battery saver or < 10 %, a places file beside the export, and dark mode. Follow-ups on ADRs 0001, 0003 and 0004; no new ADR.
- 🚧 Place interval and battery-saver mode: 0.11.0 (2026-12-13, released to both users), `PlaceRules`.
- 🚧 Phase 1, offline-storage sync: 0.10.0 (2026-12-13; inside 0.11.0 and later) behind a switch that ships off, ADR 0006; one partial run against a real pendant.
- 🚧 Phase 1, pendant bridge and local record: `android/` (README there), ADR 0003. Installed on a phone with proposal A's look (`ui/Theme.kt`, accent `#5B2B66` since 0.4.1); in daily use on the users' phones.

## Build and run

- Eval (desktop): `eval/README.md`; tests `cd eval && python3 -m unittest -q test_score`. Audio under `eval/data/` is gitignored and never committed.
- App: `android/README.md` (needs the sherpa-onnx AAR and `android/fetch-model.sh` first; APK ≈ 730 MB). Phone bench: `spikes/stt-bench-android/README.md`. ⚠️ Build with `--rerun-tasks` and check the dex; `-q` builds left a stale APK twice.

## Gotchas

- ⚠️⚠️ The vendor's Omi app empties the pendant's offline memory into its cloud if it connects first. The pendant must not stay paired to it.
- ⚠️ Whisper transcribes a whole conversation far better than 0.5–7 s VAD cuts (WER 20.5 % → 14.0 % on the same audio). Transcribe per conversation, not per cut.
- ⚠️ A 3 s hold on the pendant's button powers it off (`OmiButton.LONG_TAP`), and off it neither records nor hands over what it stored: the button is not to be pressed while the pendant goes on the charger.
- ⚠️ Pendant firmware ≥ 3.0.21 stores offline audio as a ring; older firmware as files, where command `0x12` DELETES a file.
