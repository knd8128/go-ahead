# 0008. Audio already in Drive can leave the phone by itself, if the user asks for it

- **Status:** accepted
- **Date:** 2026-12-24
- **Deciders:** maintainer
- **Related:** ADR 0001 (the Drive copy), ADR 0003 (never evicted), `drive/DriveCopy.kt`,
  `drive/DriveSync.kt` (`FreeRules`, `DriveSync.confirmed`, `DriveLedger.reserved`), `ReleaseTwelveTest`

## Context

ADR 0003 forbids the app to delete audio by itself. A user with 4.9 GB after 24 days asked for the
audio already in Drive to leave the phone after 7, 14 or 30 days. The same user had just deleted
files in Drive by hand, so what the phone remembers having uploaded is not proof that it is there.

## Decision

- Off by default. The user picks 7, 14 or 30 days and confirms a dialog that says what goes. ADR 0003
  stands for everyone else: nothing is ever deleted to make room.
- Once a day, during a Drive run, each old enough day is checked **against Drive itself**: the files
  in its folder that are not in the trash. The day goes only if every chunk is inside one of those
  files (the upload's fingerprint lists its chunks) or holds nobody talking. Only the speech gate can
  say so: a transcriber that wrote nothing may have failed on a distant voice. Speech without text,
  which no conversation takes to Drive, goes up as audio of its own first. Anything missing, or audio still waiting for its text, keeps the whole day.
- Only audio is deleted. Text and places stay.
- The names in Drive of a day that left the phone are reserved: audio that arrives late for that day
  goes up under a new name, never over the only copy. The same holds after a deletion by hand.
- Turning transcription off turns this off too, and asks again: «the text stays» no longer holds
  for the audio still waiting for its text.
- «Upload now» never deletes anything.
- The dialog for deleting by hand says which days are not complete in Drive.

## Consequences

- Stretches with nobody talking were never uploaded, so they are lost with the day. The dialog says so.
- With transcription off, a day that left the phone no longer appears in the app.
- A user who deletes a file in Drive keeps that day on the phone until they delete it by hand.

## Alternatives considered

- Trusting the ledger: it would have deleted the only copy of what the user removed from Drive.
- Comparing with today's plan of the day: a changed split, folder name or transcription switch
  would make an uploaded day look incomplete for good.
