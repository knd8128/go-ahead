# Roadmap and decision register

Living doc. Last revision: 2026-11-30. Dates are always absolute.
Legend: ✅ done · 🚧 in progress · 📐 designed, not started · ⏸ blocked on a third party

## Priorities (2026-11-30)

1. Phase 1 on hardware: a real pendant on an Android phone, then the offline-storage sync.
   The same session checks Phase 2 on the phone (install the 730 MB APK, transcribe a real day).
2. Close Phase 0: the `family` set (the users' own pendant audio), then accept ADR 0002.
3. ML Kit basic, whenever Google delivers its es-ES pack; it only matters as a fallback.
4. ~~The second user's phone model~~ ✅ (2026-11-30): Galaxy S24+ SM-S926B (Exynos 2400).

## Phases

### Phase 0 — Choose the recognizer by measurement (2026-11-29 → ) 🚧
**Acceptance:** a table of WER, key-term recall, RTF and peak memory on `ref-345` and `family`,
for every candidate, with the on-device-only engines measured on a real phone; ADR 0002 accepted.
- `eval/` harness and `ref-345` set ✅ (2026-11-30)
- `spikes/stt-bench-android` (ML Kit GenAI Speech, sherpa-onnx and whisper.cpp on the phone) ✅ (2026-11-30)
- ML Kit advanced and Parakeet measured on a Pixel 11 Pro ✅ (2026-11-30)
- whisper.cpp on the phone ✅ (2026-11-30): too slow (small RTF 1.47, 1.66 with i8mm; turbo > 4), discarded
- Battery per hour of audio ✅ (2026-11-30): Parakeet ≈ 48 mAh, whisper small ≈ 240 mAh
- ML Kit basic ⏸ (Google's language pack never finished downloading)
- `family` set: 20–30 min of the users' own pendant audio, hand-corrected 📐

### Phase 1 — Pendant bridge and local record 🚧
**Acceptance:** a full 8 h day recorded from the pendant on a user's phone with no gap that the
pendant's own counters do not explain, including what it stored offline.
- Port the earlier Android bridge, drop everything that uploads ✅ (2026-11-30, `android/`, 56 JVM tests, emulator smoke)
- Local record as Ogg Opus chunks, never evicted (ADR 0003) ✅ (2026-11-30)
- First run with a real pendant on an Android phone 🚧 (app installed on a Pixel 11 Pro 2026-11-30; pendant not yet connected)
- Offline-storage sync 📐 (⚠️ `0x12` deletes on firmware < 3.0.21)

### Phase 2 — Transcription and export 🚧
**Acceptance:** «Transcribir ahora» on a 1 h conversation finishes on the phone with the screen
off, and the charging job drains a day; export of audio (`.ogg`) and text (`.txt`, `.srt`) opens
in common messaging and storage apps.
- Pipeline, segment log, conversations, «Transcribe now», charging job, export ✅ (2026-11-30, ADR 0004, emulator)
- On a real phone with a real day of pendant audio 📐
- Charging job seen draining a day 📐
- Audio player in the conversation screen (the design's scrubber) 📐
- A day or a range as `.zip` (ADR 0001) 📐

### Phase 3 — Search, polish and delivery 📐
**Acceptance:** the users use it for a week and the worklog records what they reported.

## Decision register

Newest first. Every idea, decision, plan or "for later" is recorded here the same day — the "no"
decisions too. Every bullet ends with `Status: agreed / proposed / discarded / done`.

### 2026-11-30 — Phase 2: transcription on the phone
- **Done**: 0.2.0 shipped to the users as a GitHub pre-release APK (sideload, debug key); later
  versions must keep the same signing key or the update will not install over it. Status: done.
- **Proposed**: that key is the maintainer machine's default debug keystore, so losing or
  regenerating it forces the users to uninstall (and lose their recordings) before the next
  version. Before 0.3.0: back it up, or move to a dedicated release key in the build (referenced
  by name, never committed) and accept one last reinstall. Status: proposed.
- **Decided**: transcription is a per-day segment log with a cursor, resumable at any moment;
  conversations are read from it (3 min without speech or a double tap), never stored (ADR 0004).
  Status: done.
- **Decided**: Parakeet runs with exactly the Phase 0 settings (Silero cuts ≤ 20 s, greedy, 4
  threads); whole-conversation decoding is not used because it was not what was measured. Status: agreed.
- **Decided**: the charging trigger is a persisted periodic JobScheduler job in 8 min slices, not
  WorkManager (no extra dependency, no network-state permission, no background FGS start). Status: done.
- **Decided**: the model rides in the APK's assets and is copied once to private storage (≈ 1.3 GB
  in total). A Play asset pack would avoid the copy if distribution goes through Play. Status: agreed.
- **Decided**: search over the transcripts ships now (case- and accent-blind, ranges week / month /
  all); it was planned for Phase 3 but costs a few lines once the log exists. Status: done.
- **Noted**: the offline sync must move a day's cursor back to the earliest chunk it adds, or that
  audio is never transcribed. Status: agreed.
- **Proposed**: the conversation screen's audio player and the `.zip` export of a day. Status: proposed.

### 2026-11-30 — The app takes proposal A's look
- **Done**: the app uses proposal A's visual system: paper `#F6F5F2`, white cards, accent
  `#0F6B5E` (soft `#CDE8E2`), Inter for text and Space Grotesk for titles, bundled as variable
  fonts (OFL, `android/third_party/fonts/`) so nothing is fetched; three tabs, Today / Search /
  Pendant. Light only. Status: done.
- **Decided**: places whose feature is not built yet show their empty state, never sample data:
  Search has the field and range chips and says nothing is transcribed; each recorded day reads
  «waiting to be transcribed». Transcription card, conversation screen and real search come with
  Phases 2–3. Status: agreed.
- **Decided**: the status card's «Pause» turns the pendant off (recorded as stopped on the
  phone); it is not a mute, so the rule that only the pendant starts a mute stands. Muted → «Record
  again»; off → «Turn on». Status: agreed.
- **Proposed**: a dark variant of proposal A, designed, not inverted. Status: proposed.

### 2026-11-30 — First install
- **Done**: the app is installed on the maintainer's Pixel 11 Pro; the next step is the first
  pendant run (Phase 1 acceptance starts there). Status: done.

### 2026-11-30 — Name
- **Decided**: the app is **Go Ahead** in every language (`res/values/strings.xml` `app_name`,
  `translatable="false"`; launcher, notifications, Ogg vendor tag). «Diga usted» is the Spanish
  value of the localized main-screen heading `main_title` (`values-es`), «Go ahead» in English.
  The app declares `en` and `es` in `locales_config.xml`, so the language can be picked per app.
  The repository is `go-ahead`. Status: done.
- **Done**: every user-facing string is a resource, English default and `values-es`: screen,
  link status, notifications and channels, absence sentences, codec refusals. Bridge and ledger
  diagnostics (logs, ledger reasons) are English, not user text. `LocalizationTest` walls key
  parity, placeholders, the name, and any Spanish literal in Kotlin. Status: done.

### 2026-11-30 — Repository made public
- **Decided**: the repository is public under the MIT license, with a fresh history. Personal
  context (who the users are, the meeting behind `ref-345`, private tools) stays out of tracked
  files; the pre-publication history is kept privately. Status: done.

### 2026-11-30 — Phone measurements
- **Decided**: whisper.cpp is not a phone engine. On a Pixel 11 Pro (Tensor G6, 4 threads) turbo
  did not finish one 264.6 s piece in 19 min (RTF > 4.3); small took 388.7 s (RTF 1.47) and
  439.5 s with an i8mm build (RTF 1.66, no gain for q5_1). Parakeet on the same piece: 16.8 s
  (RTF 0.064). An opt-in "better but slower" turbo mode is dropped. Status: agreed.
- **Measured**: battery per hour of audio, by Android's batterystats power model (phone on AC,
  unplug simulated): Parakeet ≈ 48 mAh (~1 % of 5 025 mAh), whisper small ≈ 240 mAh. Status: done.
- **Noted**: one user's phone is a Galaxy S24 Ultra (SM8650), which is not on ML Kit's
  advanced-mode list; Parakeet fits its 12 GB. Status: done.
- **Noted** (2026-11-30): the second user's phone is a Galaxy S24+ SM-S926B, the international
  variant with an Exynos 2400 (not Snapdragon), so the Pixel and S24 Ultra timings do not carry
  over as-is. Parakeet runs on the CPU through sherpa-onnx (arm64, no vendor NPU), so it should
  work; its speed and battery on that phone are unmeasured. Next step: read the app's own
  transcription timing from that phone after its first real day. Status: noted.
- **Noted**: ML Kit basic es-ES fails with «Model download is not completed yet and will be
  retried automatically» two days in a row; nothing to do on our side. Status: waiting on Google.
- **Proposed**: Parakeet TDT v3 int8 is the default engine (20.9 % WER on the phone, 1 h of audio
  ≈ 3.5 min); ML Kit advanced (25.2 %) is a fallback only for phones without room for a 670 MB
  model (ADR 0002). Status: proposed until the `family` set is in.

### 2026-11-30 — Phase 1
- **Decided**: pendant audio is stored as Ogg Opus chunks per local day, durable, never evicted;
  a double tap marks a conversation end in `ends.log`; no INTERNET permission and backups off
  (ADR 0003). Status: agreed.
- **Decided**: hold-to-mute and its caps (15/30/60/120 min) are kept from the earlier client; its
  transcription-language setting was dropped (the engine decides language, Phase 2). Status: agreed.
- **Proposed**: the offline-storage sync is its own step after the first real pendant run, because
  it is the only part that writes commands to the pendant. Status: proposed.

### 2026-11-29 — The product
- **Decided**: a standalone app that shares code with an earlier private project by copying,
  never through a server. Status: agreed.
- **Decided**: of three proposals (A all on the phone, B server digest, C on-demand minutes
  through a server), A: everything on the phone, no backend (ADR 0001). B and C discarded for
  now. Status: agreed.
- **Decided**: two transcription triggers, «Transcribir ahora» as a foreground service and a
  charging WorkManager job (ADR 0001). Status: agreed.
- **Decided**: share-sheet export, audio as the original Opus in Ogg, text as `.txt` and `.srt`,
  a range as `.zip` (ADR 0001). Status: agreed.
- **Decided**: the recognizer is chosen by measurement on pendant audio (ADR 0002, `eval/`).
  Status: agreed.
- **Noted**: ML Kit GenAI Speech Recognition is Android's native on-device option (on iOS the
  equivalent is Apple's Speech framework); it is measured on a phone, not assumed. Status: done.
- **Proposed**: distribute as a signed APK or a Play closed test, not a public listing. Status: proposed.
- **Proposed**: no summaries, to-dos or chat until a phone-only way to do them is measured.
  Status: proposed.
