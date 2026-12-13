# 0006. The app brings home the pendant's offline audio, when the user turns it on

- **Status:** accepted
- **Date:** 2026-12-13
- **Deciders:** maintainer
- **Related:** ADR 0003 (the bridge and the chunks), ADR 0004 (the cursor), ADR 0005 (the write wall),
  `pendant/OmiStorage.kt`, `pendant/OmiFileStorage.kt`, `pendant/PendantBridge.kt`,
  `transcription/TranscriptStore.kt` (`late`), `PendantStorageTest`, `PendantFileSyncTest`

## Context

The stock firmware keeps recording when no phone is connected and stores the audio on the
pendant, but only with a valid clock, which a phone must set (the ring dialect records nothing
without it). Until 0.9.0 this app never set the clock and never read that storage, so whatever the
pendant heard while the phone was away was lost to the user, or taken by the vendor's app (and its
cloud) the next time that app connected first. A user reported about 95 disconnections a week; each
one is a hole in the day that the pendant could have filled.

The protocol has two dialects that share command bytes with different meanings: on firmware
≥ 3.0.21 the storage is a ring (`0x12` = advance), on older firmware a directory of files
(`0x12` = DELETE a file). An earlier private client of the maintainer's implemented both as pure
state machines tested with byte fixtures, and ran the ring dialect on a real pendant (2026-11-09:
4 min away, every record brought home, placed to the second).

## Decision

- A switch, «Traer lo que el collar guardó sin el celular», off by default. With it off the bridge
  behaves exactly as in 0.9.0.
- With it on, on every connect the bridge writes the phone's clock to the pendant (time
  characteristic, u32 LE epoch) and then, once per link, runs the offline sync in the dialect the
  firmware revision selects; an unknown revision falls back to the files dialect, the one that is
  safe to be wrong in.
- The engines are pure Kotlin ports of the earlier client's, with its tests: the files engine never
  sends a command that deletes anything, the ring engine never sends CLEAR, and any answer that is
  not what was asked stops the sync without advancing, so unread audio stays on the pendant.
- What comes home is filed as ordinary chunks (ADR 0003) at the time the pendant stamped it. Before
  each chunk is filed its start is written to the day's `.late` list (ADR 0004 follow-up): the
  cursor only moves forward, so audio landing behind it is heard on its own by a late pass, after
  the cursor's pass, and never moves the cursor. A late chunk at or after the cursor is simply heard
  in order. Conversations, the status map and the Drive copy treat late chunks as waiting for text
  wherever they fall.
- The write wall (ADR 0005) grows by two characteristics, the time and the storage control, and only
  while the switch is on; `PendantLinkTest` holds it. Still no mic gain and no update door.
- No place is recorded for offline audio: the phone was not there.

## Alternatives considered

- **Leave offline storage alone.** Every disconnection stays a hole, and the vendor app can still
  drain what the pendant kept.
- **On by default.** The engines are tested against fixtures and one dialect against one real
  pendant, but not yet against the users' units; a switch keeps 0.9.0's behaviour until the first
  real run on their phones.
- **Move the cursor back to the earliest synced chunk** (what ADR 0004 anticipated). The cursor is
  the later of a file and the last segment's end, so it cannot move back without a second source of
  truth; and moving it back would make the cursor's pass hear audio that already has text again.

## Consequences

- Syncing takes about as long as the time away (the ring is read at roughly real time), and runs
  while live audio keeps flowing.
- Audio the ring hands over is freed by the firmware as it is sent: what reaches the phone is fsynced
  before the next window is asked for, but a phone killed mid-window can lose that window.
- On files firmware the stamp is per file (up to 30 min), so offline audio is placed as early as it
  could have happened; firmware ≥ 3.0.21 stamps every record.

## Verification

- 2026-12-13: 80 engine tests (ported fixtures), `OfflineAudioTest`, `PendantLinkTest`'s wall.
- 2026-12-13, 13:37–13:45, a real pendant (fw 3.0.21) on an Android phone: about 82 min of offline
  audio brought home in 8 min at the pendant's time, late-listed, decoding; stopped by hand before the
  ring was empty. The late pass, the Drive copy and a sync's end are still to be seen.

## How to revert

Turn the switch off (nothing is written to the pendant again). In code: remove `OmiStorage.TIME` and
`OmiStorage.CONTROL` from the bridge's writable set; the `.late` lists empty themselves as the
transcriber hears them.
