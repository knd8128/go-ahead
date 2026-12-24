# Roadmap and decision register

Living doc. Last revision: 2026-12-24. Dates are always absolute.
Legend: ✅ done · 🚧 in progress · 📐 designed, not started · ⏸ blocked on a third party

## Priorities (2026-12-24)

0000. 0.12.0 (2026-12-24, released to both users): battery, reconnects, upload rhythm and letting go of
   audio already in Drive (register below, ADRs 0007 and 0008). Next: a user's battery
   screen after a full day, and the diagnosis file, which now also says what the app did each day.
000. 0.11.0 (2026-12-13, released and sent to both users): the place interval and the battery-saver
   mode a user asked for (register below). Next: battery per mode on a real phone.
00. 0.10.0 (2026-12-13): the pendant's offline-storage sync behind a switch that ships off (ADR 0006).
   It is inside 0.11.0 and 0.12.0; the users have not been told. A first run against a real pendant
   brought home ~82 min. Next: a run to the end, with the late pass and the Drive copy, before telling
   the users; then decide whether it ships on.
0. 0.9.0 (2026-12-13, released and sent to both users): the fifth round's large asks — Drive without waiting for transcription, the
   status map with retry, the connection diagnosis. Next: the users' diagnosis file to explain the
   drops and the 1-minute blocks, and Silero's battery cost now that it runs in both modes.
   0.8.0 (2026-12-07, released and sent to both users): the fifth round's small and medium asks,
   register below. Next from that round
   when Abraham says: the status map with retry, Drive not waiting for transcription, the
   disconnections.
1. 0.7.0 (2026-12-06) on the users' phones: the thirteen asks of the fourth round, register below.
   What only a real pendant and phone can show: the LED and the buzz (whether these firmware builds
   publish the settings and haptic services), the charging flag, the speed and battery after the
   per-day loading, and the split by speech on a pendant that streams all day. Still open from
   earlier: whether the place file fills on a real phone, whether the app survives their phones'
   sleeping of it, and Parakeet's speed and battery on their phones.
2. Phase 1 gap check on a full day, then the offline-storage sync.
3. Google Drive automatic copy: released in 0.4.0 (2026-12-01); next, see it run on a user's phone with their own account.
4. Close Phase 0: the `family` set (the users' own pendant audio), then accept ADR 0002.
5. ML Kit basic, whenever Google delivers its es-ES pack; it only matters as a fallback.
6. ~~The second user's phone model~~ ✅ (2026-11-30): Galaxy S24+ SM-S926B (Exynos 2400).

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
- First run with a real pendant on an Android phone ✅ (2026-11-30, on a user's phone: connected, recording and transcribing; the gap check of the acceptance is still open)
- Offline-storage sync 🚧 (2026-12-13, 0.10.0, ADR 0006): built behind a switch that ships off, 80 engine tests ported from the earlier client, emulator smoke; first run against a real pendant on 2026-12-13 (ring, ~82 min of audio in 8 min), stopped before the end (⚠️ `0x12` deletes on firmware < 3.0.21; the files engine never sends it)

### Phase 2 — Transcription and export 🚧
**Acceptance:** «Transcribir ahora» on a 1 h conversation finishes on the phone with the screen
off, and the charging job drains a day; export of audio (`.ogg`) and text (`.txt`, `.srt`) opens
in common messaging and storage apps.
- Pipeline, segment log, conversations, «Transcribe now», charging job, export ✅ (2026-11-30, ADR 0004, emulator)
- On a real phone with a real day of pendant audio 📐
- Charging job seen draining a day 📐
- On a user's phone with a real day of pendant audio ✅ (2026-11-30, reported by screenshot: 1 h 33 min, conversations listed)
- Audio before transcription, multi-select and whole-day export as one file, transcription off the charger ✅ (2026-11-30, 0.3.0, ADR 0004 follow-up, emulator)
- Audio player in the conversation screen (the design's scrubber) ✅ (2026-12-01, 0.4.0, emulator)
- Optional copy to the user's own Google Drive ✅ (2026-12-01, emulator + real Drive; ADR 0001 follow-up)
- Export cut into parts under 50 MB / 9 h ✅ (2026-12-02, 0.5.0, ADR 0004 follow-up, emulator)
- A place file beside the export (coordinates + Maps link per conversation) ✅ (2026-12-02, 0.5.0, emulator)
- ~~A day or a range as `.zip` (ADR 0001)~~ replaced by the joined export (one `.ogg`, one `.txt`, one `.srt`)

### Phase 3 — Search, polish and delivery 📐
**Acceptance:** the users use it for a week and the worklog records what they reported.
- Named hours of the day as a filter, calendar, storage and purge by date, dark mode, recording
  with the phone's microphone ✅ (2026-12-02, 0.5.0, emulator)
- The place file as its own `hora,lat,lon` stream in Drive, transcription as a switch, the Drive
  folder the user names, the ongoing notification with battery and backup, «Detener y cerrar»
  ✅ (2026-12-02, 0.6.0, emulator)

## Decision register

Newest first. Every idea, decision, plan or "for later" is recorded here the same day — the "no"
decisions too. Every bullet ends with `Status: agreed / proposed / discarded / done`.

### 2026-12-24 — Sixth round: battery, drops and storage (0.11.0 → 0.12.0)

A user with transcription off saw Go Ahead at 30.9 % of the phone's battery use, 308 drops in a week
and 4.9 GB in 24 days, and asked six things.
- **(1) What keeps the phone busy** — no wake lock, no scan of the stored files, no encoding (the
  pendant sends Opus already). Found: the speech gate decoded every 30 s chunk through MediaCodec
  with a new Silero session each time; the Drive copy asked Google for a token every few minutes
  with nothing to send; the place file went up with every new point; a pendant scan had no end.
  All four fixed (ADR 0007). Status: done; the effect on a real battery is not measured.
- **(1) Per-day counters in the diagnosis file** ✅ — `recording/Usage.kt`. Status: done.
- **(1) Low-power Bluetooth connection** — a switch, off: it may lose audio and has not run on a
  real pendant. Status: done as a switch; on by default is proposed.
- **(2) Growing wait between reconnects** ✅ — 5, 15, 30, 60 s for a link that falls within a minute
  of coming up; a link that held reconnects at once, so a walk to another room loses nothing. The
  cause of the 308 drops is unknown until the diagnosis file arrives. Status: done.
- **(3) Location** ✅ — each request was already one-shot and cancelled at 20 s. New: 60 min and «only
  when it starts», a growing wait after failed tries (it was every minute), chips on several lines.
  «Only when it starts» follows the speech gate, since the pendant streams through silence.
  Status: done.
- **(4) «Wi-Fi only» covers every upload** ✅ — audio, text and places; a run already waiting when the
  switch changed kept the old rule, fixed. «Upload now» on Today uses any network. Upload rhythm:
  after each conversation (default, unchanged), 30 min, 60 min, while charging. Status: done.
- **(5) Drive and the phone** — the phone is first and Drive is a copy; deleting in Drive deletes
  nothing here and is not uploaded again unless that conversation changes, or the whole top folder
  is deleted. Deleting by hand did not check Drive; the dialog now says which days are not complete
  there and offers to delete only the others. Status: done.
- **(6) Audio leaves the phone once in Drive** ✅ — 7, 14 or 30 days, off by default, checked against
  Drive itself (ADR 0008). Status: done.
- **Found on the way** ✅ — two pieces starting in the same minute shared a name in Drive and wrote
  over each other on every run; audio brought home late to a finished day was never uploaded; the
  published APKs were debug builds. Status: done.
- **How it reaches the users** ✅ — released as `v0.12.0` and sent to both, with the six answers to the
  one who asked. Status: done.
- **A day with nobody talking never leaves the phone by itself** — Drive holds no file of it, so there
  is nothing to confirm, and it stays until deleted by hand. Status: proposed (let the speech gate's
  word be enough), if a user's days show it matters.
- Evicting audio when the disk is low: no, ADR 0003 stands. Status: discarded.

### 2026-12-13 — Where it was recorded: how often and how precisely (0.10.0 → 0.11.0)

A user asked (after 0.9.0) three things about the place: (1) how it works — on a timer, each time a
transcription is sent, or both; (2) if on a timer, to choose the interval; (3) two modes, a precise
one and one that uses the position the phone already holds, to save battery.
- **(1) Answer** — neither a timer nor transcription: a point when audio opens a conversation (after
  the user's split of silence) and then at most once per interval while audio keeps coming; no audio,
  no point. Status: done (to be told to the user).
- **(2) Interval** ✅ — 1, 2, 5, 10, 15 or 30 min, default 10 (the old fixed value). The "new
  conversation" rule now follows the user's split instead of a fixed 3 min. Status: done.
- **(3) Two modes** ✅ — Precise (fused, high accuracy, GPS) is the default and the old behaviour;
  Battery saver takes the phone's last known fix if no older than the interval (capped at 15 min),
  otherwise a low-power fused/network request that never wakes the GPS while another provider exists.
  `PlaceRules` in `recording/Places.kt`, `PlaceRulesTest`. Status: done.
- **Released with 0.10.0's offline sync still behind its switch, off** — the sync has had one real
  pendant run; it stays off by default. Released on Abraham's go as `v0.11.0`; answer [1]–[3] sent to
  the user who asked, the same text to the other. Status: done.
- Not measured: the battery cost of each mode on a real phone. Status: proposed.

### 2026-12-13 — The pendant's offline-storage sync (0.9.0 → 0.10.0)

Abraham asked to advance the pending development work. No user had written since 0.9.0, so the
next roadmap item that does not wait on a user was taken: the offline-storage sync (Phase 1).
- **Built behind a switch, off by default** ✅ — «Traer lo que el collar guardó sin el celular» in
  Settings → pendant. With it on: the clock is written on every connect, then one sync per link in
  the dialect the firmware revision picks (unknown → files, the safe one). Decided (Claude): off by
  default until it runs against a real pendant on Android, because the ring frees what it sends.
  Status: done (code) / proposed (turning it on by default).
- **Late chunks instead of moving the cursor back** ✅ — ADR 0004 follow-up. Status: done.
- **No place for offline audio** — the phone was not there. Status: agreed.
- **Not released, not sent to the users** — nobody asked, and it is unverified on hardware. Next
  step: a real pendant on the test phone (it must not take the maintainer's pendant away from its
  daily use without asking). Status: proposed.
- **First real-pendant run** (13:37–13:45) ✅ — ring firmware 3.0.21: ~82 min of offline audio in 8 min,
  placed at the pendant's time, late-listed, decoding. Next: a run to the end with a time-spoken
  oracle, the late pass and the Drive copy, then decide on default on. Status: proposed.
- Finding, proposed: a direct connect to the pinned address can stall for minutes after another
  phone releases the pendant while a scan finds it in seconds — fall back to a scan sooner. Not decided.
- Idea, proposed: a «Traer ahora» button (the gate already supports a request) and the sync's
  numbers in the shared diagnosis file. Not decided.

### 2026-12-13 — The fifth round's large asks (0.8.0 → 0.9.0)

Abraham asked to advance what the user asked for and send a version to both users at the end.
No new ask from the users since 0.8.0, so the three large ones of 2026-12-07 were built:
- **Audio to Drive without waiting for transcription** ✅ — see ADR 0001 follow-up 2026-12-13.
  Decided (Claude): the speech gate runs in both modes; the text keeps the audio's Drive name; a
  stretch continuing an already transcribed conversation waits, so no file is split. Status: done.
- **Status map per conversation with a forced retry** ✅ — «Dónde está» on the conversation screen;
  retry = clear the failure and ask for a Drive run, or «Transcribir ahora». A retry never bypasses
  the user's Wi-Fi-only rule. Status: done.
- **Diagnosis of the disconnections and the 1-minute blocks** ✅ (the tool, not the answer) —
  «Conexión del collar» and a shared text file. The answer waits for the user's file. Status: done
  (tool) / proposed (diagnosis).
- Idea, proposed: once a user's file shows the pattern, decide whether the reconnect policy or the
  chunk cut on a drop should change. Not decided.

Release delivery (2026-12-13): to both users when the release is up, the detailed answer to the one
who asked, a summary to the other. Status: done (released and sent 2026-12-13).

### 2026-12-07 — Fifth round: a user's asks after 0.7.0 (0.7.0 → 0.8.0)

The user who sent the fourth round confirmed 0.7.0 works on his phone (speed, tabs, charging flag,
LED off and the pendant's buzz all worked) and sent a fifth list. Abraham sized it with Claude and
asked for the small and medium asks only; the large ones wait without a date. He also set how the
users are answered: technical limits of Android or the pendant may be explained, his own reasons
never.

Built in 0.8.0:
- **The ongoing notification comes back when cleared** ✅ — Android 14+ lets the user swipe a
  foreground-service notification away; a delete intent re-posts it while the recording runs.
- **The app's microphone in the status bar** ✅ — `ic_stat_mic` instead of Android's Bluetooth icon,
  and the channel moved to «default» importance with no sound (`pendant_visible`): Samsung hides the
  status-bar icon of «silent» (low) notifications, which is why only Bluetooth's showed. The old
  channel is deleted.
- **Colour-blind marks** ✅ — Okabe–Ito hues (blue in Drive, orange pending, magenta failed, violet
  recording) and a short word on every row, so no state rests on hue alone.
- **«Grabando» on the open conversation** ✅ — the newest conversation of today that ended less than
  the split ago.
- **Location on Today** ✅ — the last point of today (4 decimals) and its time, and when the day's
  place file last reached Drive (the ledger now keeps an upload time per file).
- **Single tap** ✅ — the options as a vertical list (the scrolling row cut them off); two new jobs,
  «Abrir Go Ahead» and «Abrir una app» with an app picker; and the assistant fix: Android refuses a
  background start silently, so the old «did not throw» check proved nothing, and since Android 15
  «Display over other apps» only counts while an overlay window is shown. Now: screen on and
  unlocked → a 1×1 invisible overlay for a moment, then the start; otherwise a full-screen
  notification (`USE_FULL_SCREEN_INTENT`) opens `TapActivity`, which turns the screen on and starts
  the target (another app asks to unlock first; the assistant does not). Status: done, unverified
  with a real pendant.
- **«Otro…» no longer cut** ✅ — the hour chips wrap (`FlowRow`) instead of scrolling under the icon.
- **Delete buttons say so** ✅ — «Eliminar lo de más de un mes», «Eliminar entre fechas…». He asked
  for «Borrar»; «Eliminar» is the product's es-MX verb and the confirmation already says it.

Not built (large; no date): the per-conversation status map with a forced retry; uploading the
`.ogg` to Drive without waiting for transcription; the diagnosis of 95 disconnections a week and the
1-minute blocks at the same minute. Status: proposed.

Release delivery (2026-12-07): Abraham asked for 0.8.0 to go to both users once the release is
up — the detailed [1]–[5] answer to the one who asked, a summary to the other. Status: done (released
and sent the same day). The direct upload of the 730 MB APK to GitHub from the maintainer's network timed out
(HTTP 408 at ~45 KB/s), so the APK goes to a fast server with rsync's delta against 0.7.0 and is
uploaded to the release from there (87 MB sent instead of 730 MB).
Idea, proposed: shrink what each release has to upload (the model files dominate the APK and do not
change between versions) — a download of the model on first run would cut each release to a few MB,
but it is a network fetch the app does not do today (ADR 0001 allows it only for the model, if
decided). Not decided.

### 2026-12-06 — Fourth round: thirteen asks from a user (0.6.1 → 0.7.0)

A user sent thirteen numbered asks and wanted each one answered by number: app or firmware, plan and
order. Abraham asked for them to be attended. **All thirteen are app-side**; none needs a
firmware change. Built in 0.7.0 unless marked otherwise.

1. **Slow, hot, battery** (the app at 25 % of a day's battery with 7 min on screen). Cause found: the
   screen re-listed every chunk of every day on the main thread once a second, and re-read every
   day's text every 10 s. ✅ It now reads only the day shown (`Days.read`), the search index only on
   the search tab, and Drive skips finished days. The background cost of streaming over BLE all day is
   unmeasured; to be seen on their phones.
2. **Four tabs** Hoy · Transcripciones · Buscar · Configuración ✅. Transcripciones shows one day, with
   arrows and the calendar; «Seleccionar» lives there.
3. **Small buttons in a row with ⓘ** ✅ (each explanation under its button's name).
4. **Hoy as a dashboard** ✅: status, buttons, minutes and conversations of the day, in Drive / not
   uploaded / failed.
5. **Hour filters in Transcripciones, kept across days** ✅ (edited from the filter icon there).
6. **Pause schedules** ✅ in Configuración with the same editor. The pendant's audio is not subscribed
   inside a window (`PendantBridge.checkSchedule`); the phone's mic files nothing. ⚠️ The phone's mic
   stays open (Android's green dot) inside a window; stopping and restarting it is a follow-up.
7. **Coloured bar per conversation** ✅ green in Drive, yellow not yet, red failed (the ledger marks a
   failed upload; an overdue one with Drive failing or signed out is red too). Ok/Pending colours pass
   3:1 on both grounds (`ThemeTest`).
8. **Upload wait** ✅ 1, 3, 5 or 15 min (default 5).
9. **Charging next to the battery** ✅ (`19B10013`, notify), in Hoy and the notification.
10. **LED off or low** ✅ Apagada 0 / Baja 10 / Normal 50 — ADR 0005.
11. **Buzz on each action** ✅ on the pendant (`CAB1AB96`, a pattern per action) and/or the phone —
    ADR 0005. Off by default.
12. **Single tap configurable** ✅ nothing (default) / close conversation / mute / the phone's voice
    assistant (needs «Mostrar sobre otras apps» to open with the screen off).
13. **Split at 1 min** ✅ 1/2/3/5/10 min, and with transcription off the phone hears the silence
    (Silero VAD) instead of waiting for a hole the pendant never leaves — ADR 0004 follow-up. The user
    listed it as waiting on firmware; it is not.

Decided (Claude): the pendant writes stay at two characteristics behind one guarded function, with the
source wall kept in `PendantLinkTest` (ADR 0005); mic gain, clock and any update door stay out. The
`#B8860B` yellow failed 3:1 on paper and became `#A0760A`.

Released 2026-12-07 (`v0.7.0`) and sent to both users: the answer [1]–[13] to the one who asked, a
summary to the other. Next: their screenshots of battery and of the LED, buzz and charging on a real
pendant. Status: done (0.7.0); pendant-side behaviour unverified.

### 2026-12-02 (16:37) — A user's first feedback on 0.6.0

- **Bug, confirmed from his screenshots: with transcription off, audio does not reach Drive.** His
  Drive folder for 2026-12-02 at 15:50 has `2026-12-02_1212.ogg` (uploaded 14:49) but nothing for the
  13:08–14:51 and 14:55–15:49 conversations, which the app shows as «Sin transcribir todavía · el
  audio ya está». 0.6.0 promised the bridge mode still saves and uploads audio and location; he
  suspects the upload is triggered by the transcription. Answered: failure
  acknowledged, no date given. **Done in 0.6.1 (2026-12-02 ~19:00)**: the plan for bridge mode was right;
  the *trigger* was missing. Only a finished transcription run called `DriveJob.soon`, so with
  transcription off the audio waited for the hourly periodic job (unmetered + battery-not-low, which
  Samsung defers further). Now every chunk filed with transcription off asks for a one-off run 16 min
  later (`DriveJob.afterAudio`, job id 6, never replaced so continuous recording still uploads every
  ~16 min), and a run that leaves audio still settling schedules one follow-up on the other id (a job
  cannot reschedule its own id while running). Verified on Medium_Phone_API_36.1: job 6 pending with
  16 min latency after the first phone-mic chunk, enqueue time unchanged after three chunks. Not
  verified: the upload itself (that AVD has no Google account; the other has no room for the APK).
  The user was told it was being fixed before the maintainer said go — a defect of ours, not a
  feature. Status: done.
- **A user asks: pause the Omi by schedule** — choose the hours in which it listens, with more options
  like the filters. Passed to Abraham, not promised. Status: proposed.
- **A user asks: a dot on each conversation that shows its audio is already uploaded.** Passed to
  Abraham, not promised. Status: proposed. The user asked again at 21:03 and 21:09: with no mark he
  checks Drive by hand.
- **A user asks (21:13): shorter conversations** — split at 1 min of silence instead of 3, or make
  it configurable; he prefers many files to one long one. Context, measured from his screenshots:
  0.6.1 does upload (14:55–19:04 reached Drive 19:57), but with the Omi streaming non-stop a
  bridge-mode conversation only closes on a double tap or a disconnect (his ran 4 h and 1 h 43 min),
  so the open one sits on the phone. Claude's suggestion: upload long open conversations in parts
  (e.g. hourly) together with the dot. Passed to Abraham, not promised. Status: proposed.
- **The user refines the mark (21:17):** a bar at the start of each conversation instead of a dot —
  yellow = finished, not uploaded; green = uploaded; red = failed to upload or save. **And** the
  wait before upload configurable, 3 min or less instead of 15. The user was sent the four asks as one
  list (schedules, the bar, the 1-min split, the upload wait). Status: superseded by the next bullet.
- **Abraham's word (2026-12-02 21:18, in that WhatsApp chat):** on the split, «esto no lo podemos
  hacer aún porque eso viene en el firmware del OMI y no hemos hecho pruebas, hasta que sea seguro no
  podemos actualizarlo customizado»; then «Lo que no dependa del firmware constrúyelo». So: the
  schedules, the coloured bar and the configurable upload wait are **agreed** (phone side). ⚠️ The
  split is NOT firmware, checked in code: `Conversations.SILENCE_SPLIT_MS` is a phone constant; with
  transcription on, segments come from Silero VAD on the phone, and in bridge mode only the chunks
  exist and the pendant streams non-stop, so no gap ever shows. A VAD-only pass in bridge mode
  (Silero is already bundled) would split by speech with no firmware change. Told to Abraham in the
  terminal, not in the user's chat; the split stays **proposed** until he answers. Next: build the
  three agreed items as 0.7.0. Status: agreed (3 items) / proposed (split).
- **Abraham (2026-12-02, in the terminal, after being told the split is phone-side): «Si».** The
  conversation split goes into 0.7.0 too: in bridge mode, run Silero VAD alone over the pendant's
  audio so silence ends a conversation by speech, never by the stream stopping; the gap (1 min or
  his choice) configurable as the user asked. No firmware is touched: Abraham keeps the pendant on its
  vendor image until a custom one is tested (his words, 21:18). Next: build 0.7.0 in a session opened in this repo. Status: agreed.

### 2026-12-02 (afternoon) — Waiting on 0.6.0, and how the waiting is done

- **No answer yet on 0.6.0.** Neither user said anything about the release between 12:34 and 15:10;
  one acknowledged it, the other had not written since before it went out. So priority 1 stands
  exactly as written this morning: the place file, the phones' sleeping of the app, and Parakeet's
  speed and battery are all still unanswered, and all three need a real phone and a real day.
  Status: agreed.
- **Claude: a watch on the users' messages covers both of them, not only whoever sent the last
  round of feedback.** The second user writes in his own thread and answers there; a watch on one
  thread would have missed him. Status: done.
- **Claude: the watch is one background process that ends when a message arrives, not a watch
  re-armed every 30 minutes.** Re-arming spends a turn per half hour to report silence; the poll
  interval (90 s) is unchanged, so nothing is learned later, and it gives up after 8 hours.
  ⚠️ It lives in the session's scratchpad, so it is only a watch while the session is open.
  Status: done.

### 2026-12-02 — Third round of user feedback (0.5.0 → 0.6.0)

A user wrote at 11:40 after a morning on 0.5.0 (paraphrased; public repo); 0.6.0 answers all five
the same day. Each was taken as a requirement and built with the product's own patterns.

- **Reported**: «Save where it was recorded» produced no place file on his phone, while the Drive
  copy and the shape of what is uploaded are what he wanted. **Done**: two causes, both fixed.
  The file only ever existed in a manual share-sheet export, never in the Drive copy he actually
  reads — now the day's places go to the day's folder in Drive. And a switch that is on now has to
  prove it: Settings says when the last fix was saved and how many there are, or why there is none
  (permission, the phone's location off, no fix); turning it on takes a fix at once and «Save one
  now» takes one on demand; a try that gives nothing is retried in a minute instead of ten; and a
  fix the phone already has (under 15 min old) counts as the place rather than writing nothing.
  Status: done.
- **Asked**: the place file as its own stream, a line per new audio file, `hora,lat,lon`
  (`08:25,20.5888,-100.3899`), beside the audio in Drive and not only in an export. **Done**:
  `PlaceLog.csv` per day, uploaded as `ubicaciones.csv` in the day's folder, and the same file for
  the exported piece (`csvBetween`, `<base>_lugares.csv`). A fix is taken when a conversation
  starts, which is when a new audio file begins, so one line per audio file is what it writes;
  fixes are not taken per 30 s chunk, which would be a track rather than a place. Status: done.
- **Asked**: a way to turn transcription off entirely, so the app is a bridge for the audio (and
  the place file) and nothing else; he only wants text when he has no internet. **Done**:
  «Transcribir en este celular» in Settings, on by default. Off, both jobs are cancelled, no model
  is loaded, «Transcribir ahora» is gone, and the copy no longer makes audio wait for a transcript
  it will never get: the day's pieces go up as audio named by the moment they started, with no
  `.txt` or `.srt`. The place file survives the switch, the audio is not lost, and turning it back
  on transcribes what piled up (the cursor never moved). Status: done.
- **Asked**: choose the destination folder of the Drive copy instead of «Go Ahead» (he said to drop
  it if complex). **Done**: a name in Settings. The ledger keys its folders by that name, so what
  is already in Drive stays where it is and what follows goes to the new folder; a ledger written
  before the name existed is adopted, so an upgrade does not make a second folder. Status: done.
- **Asked**: a foreground service with a permanent notification, so the app keeps recording when
  its window is closed or «close all» is used, and the notification shows that it is running, the
  pendant's battery and the last sync already backed up. **Done**: the recording was already a
  foreground service; its notification now reads «Grabando · 72 % · respaldado 11:48» (the backup
  line only with the Drive copy on) and carries a «Detener» action, the same as turning the switch
  off. Settings adds «Detener y cerrar» and, while Android may still sleep the app, a row that
  opens Android's own battery-exemption screen — nothing is requested silently. Status: done.
- **Noted**: a hold of 3 s on the pendant's button powers it off, so pressing it while the pendant
  goes on the charger silently ends the recording. Both users were told; it is now a gotcha in
  `CLAUDE.md` rather than something each session re-derives from `OmiWire.kt`. Status: done.
- **Noted**: what no longer holds and what is still unverified. A real phone decides whether the
  place file now fills, since the emulator's location and the Samsung's sleeping of apps are both
  unlike the real thing. Status: noted.

### 2026-12-02 — Second user feedback (0.4.1 → 0.5.0)

A user sent eight asks the night of 2026-12-01 (paraphrased; public repo). Each was taken as a
requirement and built with the product's own patterns, not always in the shape it was asked in.

- **Asked**: named ranges of hours, set in Settings, to list only the conversations of those
  hours, the same hours every day, plus one range set on the spot. **Done**: up to four named
  ranges (default «Work» 08:00–17:00 and «Personal» 17:00–22:00), a chip row on Today with «Any
  time», the ranges and «Other…», and a range that crosses midnight holds both halves of the
  night. The filter changes what is listed and what the day totals say; search and the calendar
  still open a conversation the filter hides. Status: done.
- **Asked**: exports under 50 MB and under 9 h, because his cloud assistant refuses more.
  **Done**: `Export.parts` cuts a selection into as few parts as possible, always between chunks,
  named `_1-3`, `_2-3`…, with each part's text trimmed to it (ADR 0004 follow-up). Status: done.
- **Asked**: a calendar to reach a date, pick days and export from there. **Done**: a month grid
  from Today's header; a day with audio shows how much, a tap opens it (and leaves the day
  filtered as «Only 2 Dec»), a long press selects it for export. The days still to come keep
  their number, dimmed. Status: done.
- **Asked**: see which dates are kept on the phone and delete by date or by «the three oldest
  months». **Done**: Settings → «Recordings on this phone»: the span and the weight, «more than
  1 / 3 / 6 months old», a pair of date pickers, and a dialog that names the days and the amount
  before deleting audio, text and places together (ADR 0003 follow-up: the app still never
  deletes anything by itself). Status: done.
- **Asked**: record with the phone's microphone, so the pendant is not the only way in.
  **Done**: a card on Today; the same Opus chunks as the pendant, so transcription, export,
  player and the Drive copy need no change. One source at a time: the pendant pauses while the
  phone records and comes back when it stops. Status: done.
- **Asked**: drop the «not off the charger» limit on transcription, or limit it to power-save
  only. **Done**: off the charger it now stops for two things the user can see — the phone's own
  battery saver, and a battery under 10 %, which is left to the recording rather than to catching
  up on text. Status: done.
- **Asked**: a separate file with each conversation's starting coordinates and a standard Google
  Maps link, maybe also in the transcript. **Done**: an extra text file in the export, one line
  per conversation (time, coordinates, accuracy, link), off until the user turns «Save where it
  was recorded» on. **Not done**: the coordinates are not repeated inside the transcript, which
  is fed to an assistant as speech; the file travels with it and says the same thing once.
  Status: done, with that part discarded.
- **Asked**: dark mode. **Done**: a palette for the dark ground beside proposal A's paper one and
  a chooser in Settings (like the phone / light / dark). Every pair the screens put together is
  checked numerically against WCAG AA in `ThemeTest` (4.5:1 text, 3:1 outlines and icons), which
  is what made the dark accent a lighter aubergine for lines and icons. Status: done.
- **Decided**: no new ADR for 0.5.0; three follow-ups instead (0001 microphone and places, 0003
  deletion by the user, 0004 the split export), because none of them changes a decision, they
  extend one. Status: done.
- **Decided**: `PendantLinkTest`'s «location is never asked for the pendant» assertion was
  re-expressed rather than removed. Ask 7 needs the permission in the manifest, so the invariant
  moved to where it can still be checked: the pendant's BLE scan keeps `neverForLocation`, a new
  guard walks `pendant/` for any use of location, and `RecordingTest` walls location to
  `Places.kt` and the microphone to `MicRecorder.kt`, the way network code is walled to
  `DriveApi.kt`. The guard was obeyed first and explained afterwards, in the test's own KDoc and
  in the ADR 0001 follow-up. Status: done.
- **Noted**: the eight asks are a user's words, not a design. Where the literal shape would have
  broken the product's own patterns it was adapted and recorded here. Status: agreed.
- **Pending**: the phone's microphone has never recorded a real voice. The emulator feeds silence,
  so what 0.5.0 proves is that the encoder, the chunk files, the pendant pause and the restore
  work — not how the recording sounds. Next step: a minute recorded on a real phone, transcribed,
  and the text compared with what was said. Status: agreed.
- **Proposed**: speaker turns, a launcher icon of our own, and the offline-storage sync are still
  open from earlier sessions. Status: proposed.

### 2026-12-01 — Proposal A keeps its layout but changes accent
- **Decided**: the look stays proposal A's; the teal accent `#0F6B5E` goes, because green, blue
  and orange are already taken by the maintainer's other products. The new accent must be a hue
  none of them uses. Status: agreed.
- **Proposed**: three candidates shown on the design canvas (Today screen, AA-checked against
  white text and the paper ground): aubergine `#5B2B66` (soft `#EADCEE`, the farthest from every
  other product), olive `#5A6219` (free hue, may read as green from afar), tobacco `#6E4A2E`
  (brown, but near the orange family). Board kept in `docs/design/process/2026-12-01-accent/`.
  Status: decided below.
- **Decided**: aubergine. `ui/Theme.kt`: `Accent` `#5B2B66`, `AccentDark` `#42204A`, `AccentSoft`
  `#EADCEE`, `OnAccentMeta` `#E3D3E8`; ships as 0.4.1. The launcher icon is still the platform's
  microphone, so it has no accent to change. Status: done.
- **Proposed**: a launcher icon of the app's own, in the new accent. Status: proposed.

### 2026-12-01 — 0.4.0
- **Done**: 0.4.0 to both users: the Drive copy and an audio player in the conversation screen
  (tap a line to play from there). Status: done.
- **Done**: the APK signing key is backed up off the repo in two places (closes the 2026-11-30
  proposal; no move to a new key, so no reinstall). Status: done.
- **Decided**: the player plays a private joined Ogg in cache, built like the export and deleted
  when the screen closes. Status: done.
- **Open**: whether to copy untranscribed audio to Drive too. Status: proposed.

### 2026-12-01 — Google Drive copy: the app side
- **Done**: «Copy to Google Drive» in Settings (off by default), Google's consent screen with
  `drive.file` only, «Only on Wi-Fi» (on by default), «Copy now». A «Go Ahead» folder, one folder
  per day, per conversation `.ogg` + `.txt` + `.srt` named like the manual export. Status: done.
- **Decided**: only transcribed, settled conversations are copied (followed by another one, or
  15 min quiet with no waiting audio that could join); audio not transcribed yet is not copied,
  so a piece never lands twice under two names. Status: agreed.
- **Decided**: a conversation that grows after it was copied is replaced in place (same Drive
  file). What the user deletes in Drive stays deleted until its conversation changes; deleting
  the whole «Go Ahead» folder starts over. Status: agreed.
- **Decided**: runs hourly, after every transcription run and when turned on; never with the
  battery low; the `INTERNET` permission is now in the manifest, used by `HttpDrive` only (guard
  test in `RecordingTest`). Status: agreed.
- **Not done**: no 0.4.0 release or message to the users this session; that waits for the
  maintainer. Status: agreed.
- **Next**: release as 0.4.0 to the users; whether to also copy untranscribed audio when the user
  turns «Transcribe without waiting to charge» off. Status: proposed.

### 2026-11-30 — Google Drive copy: the Google Cloud side
- **Agreed**: the automatic copy to the user's own Drive goes ahead (the maintainer asked for the
  Google Cloud app). Scope `drive.file` only, consent screen in production, Android OAuth client
  tied to the APK's signing key; details in the ADR 0001 follow-up. Status: done (cloud side).
- **Next**: sign-in with `AuthorizationClient`, a «Copy to Google Drive» switch in Settings (off
  by default), one folder per day, resumable uploads, Wi-Fi only by default. Status: agreed.
- **Done**: `PRIVACY.md`, which the consent screen links. Status: done.
- **Done**: 0.3.0 link sent to the second user. Status: done.

### 2026-11-30 — First user feedback (0.2.0 → 0.3.0)
A user ran 0.2.0 on a real day and sent feedback the same night (paraphrased; public repo).
- **Asked**: select several conversations, or a whole day, and export them at once, audio and
  text. **Done** in 0.3.0: «Select» on Today (or a long press), «Whole day» per day; one Ogg with
  nothing between the pieces, one `.txt`, one `.srt` timed on that Ogg. Status: done.
- **Asked**: see and export the audio without waiting for the transcription. **Done**: audio
  after the cursor is listed as «not transcribed yet» and exports audio only. Status: done.
- **Asked**: not wait for the charger to get text. **Done**: a Settings tab (replaces the Pendant
  tab, which becomes its first section) with «Transcribe without waiting to charge», on by
  default. Status: done.
- **Noted**: the user sends the exported audio to a cloud assistant, which names the speakers and
  splits the topics; the phone's text is good enough as context when that assistant is not
  available. So the export is the product's main output. Status: agreed.
- **Proposed**: an optional automatic copy of each day's audio and text to the user's own Google
  Drive (the users pay for a large Google plan; a manual share to Drive already works). It needs
  network access, Google sign-in with an OAuth client tied to the app's signing key, and a
  follow-up to ADR 0001 (an export the user switched on once, to their own storage). Microsoft
  storage was offered too and set aside as harder. Status: proposed.
- **Proposed**: speaker turns on the phone («Voice 1 / Voice 2») with sherpa-onnx's speaker
  diarization, measured like the recognizer. Names are out of reach on the phone. Status: proposed.
- **Proposed**: the users' own laptops as a faster transcription server on their network, as an
  option. Status: proposed.
- **Noted**: Parakeet v3 is multilingual and once took a Spanish sentence for Portuguese on the
  user's day. Whether to force Spanish is a Phase 0 question. Status: proposed.
- **Fixed**: «battery 22 %» wrapped before the «%»; the space is now non-breaking. Status: done.
- **Done**: 0.3.0 keeps the same signing key as 0.2.0 (same keystore), so it installs over it;
  the key backup proposed below is still open. Status: done.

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
