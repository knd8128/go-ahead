# 0005. The app writes two settings to the pendant: the LED and the buzz

- **Status:** accepted
- **Date:** 2026-12-06
- **Deciders:** maintainer
- **Related:** ADR 0003 (the bridge), `pendant/OmiWire.kt` (`OmiSettings`), `pendant/PendantBridge.kt`
  (`writeSetting`), `PendantLinkTest` (the source wall)

## Context

Until 0.6.1 the bridge wrote nothing to the pendant except its own subscriptions (CCCD
descriptors), and a source test forbade `writeCharacteristic(`. The rule kept the pendant exactly as
its vendor firmware left it while nobody had watched a write on a real unit.

On 2026-12-06 a user asked for three things that need the pendant to be told something: the LED off
or almost off, so nobody notices the pendant is on; a buzz that confirms each gesture, since with the
LED off there is no other sign; and a configurable single tap. The maintainer had held anything that
depends on the firmware until a custom image is tested (2026-12-02, «hasta que sea seguro no podemos
actualizarlo customizado») and asked for everything that does not to be built.

Read from the vendor firmware source at the version the users' pendants run (`transport.c:174-206`,
`haptic.c:35-82`): the stock firmware already exposes the LED brightness (`19B10011`, one byte 0–100)
and a haptic motor (`CAB1AB96`, one byte 1/2/3 = 100/300/500 ms), and the charging state as a
notification (`19B10013`). The vendor's own app writes the first two. None of this is a firmware
change: no image is flashed, nothing is installed, and the button events and the single tap are
already notified by the stock firmware.

## Decision

The bridge may write exactly two characteristics, `OmiSettings.WRITABLE = {LED_DIM, HAPTIC}`, through
one function (`writeSetting`) that refuses any other UUID:

- the LED level the user picks in Settings (off 0, low 10, normal 50), written on every connect and
  when changed; nothing is written while the user has never touched it;
- a buzz after a gesture the bridge acts on, only when the user turned «Vibrar el collar» on, with a
  different pattern per action (`Feedback`). The phone can play the same pattern instead or as well.

It reads and subscribes to the charging state. The single tap gets a job only if the user gives it
one (nothing, close the conversation, mute, open the phone's voice assistant); it ships off.

`PendantLinkTest` now holds the wall: one `writeCharacteristic(` in the pendant code, guarded by
`WRITABLE`, and no mention of the mic gain, the clock or any update door.

## Alternatives considered

- **Keep the wall and vibrate only the phone.** Loses the LED, which was the point of the ask; a
  phone in a pocket buzzing also says less than the pendant on the chest.
- **Write the mic gain and the clock too, since the firmware exposes them.** Nobody asked; the clock
  turns on the pendant's offline storage, which needs the sync that is not built yet.
- **A custom firmware with these defaults.** Exactly what the maintainer held back.

## Consequences

- The pendant can now be put in a state the vendor app also produces (LED level). A level the user
  set stays on the pendant if it is later paired elsewhere; «Normal» puts the firmware default back.
- Untested on a real unit at the time of writing: whether these firmware builds publish the settings
  and haptic services, and how the buzz feels. Without the service the options do nothing (the
  phone's buzz still works).
- Any further write needs its own ADR and a change to the wall.

## How to revert

Empty `OmiSettings.WRITABLE` (the bridge then writes nothing but subscriptions) and put the old
assertion back in `PendantLinkTest`. Users who set the LED to off should pick «Normal» first.

## Follow-up (2026-12-13, 0.10.0): two more writes, only behind the offline-sync switch

ADR 0006 lets `writeSetting` also write the pendant's clock (`19B10031`) and the storage control
(`30295781`), and only while the user has «Traer lo que el collar guardó sin el celular» on
(`OfflineSync.WRITABLE`). Still one door and one `writeCharacteristic(`; still no mic gain and no
update door. `PendantLinkTest` holds the new wall.

