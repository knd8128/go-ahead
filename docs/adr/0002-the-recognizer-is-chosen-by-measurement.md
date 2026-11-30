# 0002. The recognizer is chosen by measurement on pendant audio

- **Status:** proposed
- **Date:** 2026-11-30
- **Deciders:** maintainer
- **Related:** [0001](0001-everything-stays-on-the-phone.md), `eval/README.md`, `docs/research/01-on-device-stt-android.md`

## Context

Everything the app is worth rests on the transcript, and ADR 0001 forbids a server, so the
recognizer must run on the phone. Its quality has to be evaluated before it is chosen,
including whether Android's native on-device AI (ML Kit) would do.

## Decision

1. No recognizer ships without a row in `docs/research/01-on-device-stt-android.md`: WER and key
   terms on `ref-345` and on the `family` set, plus RTF and peak memory on a real phone.
2. Proposed default, on today's numbers: **Parakeet TDT 0.6B v3 int8 through sherpa-onnx**.
   It is 2.6–4.6 WER points behind whisper large-v3-turbo (19.0 % vs 14.4–16.4 %) and one key
   term behind (20 vs 21 of 28), and it is 13× cheaper to run (RTF 0.04 vs 0.50 on the same CPU).
   On a phone that difference is a transcript in minutes versus one that takes as long as the
   audio and empties the battery.
3. whisper large-v3-turbo stays the reference and the candidate for an opt-in «mejor calidad,
   más lenta» mode if the phone numbers allow it.
4. ML Kit GenAI Speech (advanced mode) is used where it exists **only if** it measures at least
   as well as the default on `ref-345`. It is alpha, `es-ES` only, and limited to a short device
   list, so it can never be the only engine.
5. Whisper below `small` is out (`base`: 54.1 % WER); `small` is out (24.6 %, no ticket number right).

## Alternatives considered

- **Pick by model card.** Rejected: model cards measure clean read speech, not a pendant across a room.
- **ML Kit only, ship no model.** Rejected until it is measured, and because most phones lack
  advanced mode; basic mode is the older on-device recognizer.

## Consequences

- The APK or a first-run download carries a ~670 MB model; storage and first launch need care.
- The eval harness is part of the product: any model or parameter change re-runs it.

## Verification

- 2026-11-30, `ref-345` on the Mac: turbo 14.4–16.4 %, Parakeet 19.0 %, small 24.6 %, base 54.1 %.
- 2026-11-30, Pixel 11 Pro: Parakeet 20.9 %, 18/28, RTF 0.055 (1 h ≈ 3.5 min), 2.0 GB peak;
  ML Kit advanced es-ES 25.2 %, 21/28, RTF 0.23, 0.2 GB. ML Kit advanced does not beat the
  default, so by rule 4 it is not used where Parakeet fits.
- 2026-11-30 (evening), Pixel 11 Pro, whisper.cpp v1.9.5 built WITHOUT i8mm, 4 threads, on
  `piece-001` (264.6 s): small q5_1 388.7 s (RTF 1.47), 0.6 GB peak, 17.6 mAh by batterystats'
  power model (≈ 240 mAh per hour of audio); turbo q5_0 did not finish in 19 min (RTF > 4.3),
  ~0.95 GB. Neither is usable for «Transcribir ahora»; Parakeet stays the default.
- 2026-11-30 (night): small with i8mm 439.5 s (RTF 1.66, no gain). Parakeet on `piece-001`:
  RTF 0.064, 1.7 GB, ≈ 48 mAh per hour of audio (~1 % of 5 025 mAh) against ≈ 240 mAh for small.
  whisper.cpp is out on the phone.
- Pending: ML Kit basic (Google's pack still not delivered); `family`. Accept this ADR when those rows exist.
