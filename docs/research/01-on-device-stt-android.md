# On-device speech-to-text on Android: the options, and what they scored on pendant audio

Date: 2026-11-30. Set: `ref-345` (`eval/README.md`): 1 056 s of Omi pendant audio, Mexican
Spanish, 7 speakers, against a 2 200-word reference. Scored with `eval/score.py`.

## 1. The options

| Engine | What it is | Spanish | Runs on | Notes |
|---|---|---|---|---|
| **ML Kit GenAI Speech Recognition, advanced mode** | Google's on-device GenAI recognizer (Gemini Nano family) behind AICore | `es-ES` (no `es-MX` listed) | **Only** Pixel 10/11 and Gemini Nano chipsets (Snapdragon SM8750+, Dimensity MT6991+, Exynos 2600: Galaxy S26, Z Flip8/Fold8…); not on unlocked bootloaders | `1.0.0-alpha2` (2026-10-26), no SLA, may break; needs Kotlin ≥ 2.3; no model to ship |
| **ML Kit GenAI Speech Recognition, basic mode** | The classic on-device Android recognizer, same API | `es-ES` (beta) | Most devices with API ≥ 31 | Same alpha artifact |
| Platform `SpeechRecognizer` (`createOnDeviceSpeechRecognizer`) | The OS recognizer | depends on the device's language packs | API ≥ 31 | Built for the microphone; feeding a file (`EXTRA_AUDIO_SOURCE`, API 33) is thinly documented and reported ignored on some builds. ML Kit basic mode is the same model with a file API, so it stands in for this row |
| **whisper.cpp** (`ggml` weights) | OpenAI Whisper in C++ via JNI; what Omi's own app uses on Android (with `tiny`) | yes, and English in the same model | any arm64 phone | We ship the weights: base 60 MB, small 190 MB, large-v3-turbo q5_0 574 MB |
| **sherpa-onnx + NVIDIA Parakeet TDT 0.6B v3** (int8) | Transducer, 25 European languages, punctuation | yes | any arm64 phone | Ship ~670 MB |

⚠️ ML Kit is Google's, not Apple's. On iOS the native equivalent is Apple's Speech framework
(`SpeechAnalyzer` on iOS 26). On Android the native equivalent is ML Kit GenAI Speech.

## 2. Results

Quality does not depend on the hardware for the same weights, so whisper.cpp and Parakeet were
scored on the Mac; ML Kit only exists on a phone, so it is scored on a Pixel 11 Pro.

| Engine | WER | Key terms (of 28) | Model size | Mac M3 Pro time for 17.6 min, 4 CPU threads (RTF) | Mac peak RAM |
|---|---|---|---|---|---|
| whisper large-v3-turbo q5_0 | **14.4–16.4 %** | **21** | 574 MB | 531 s (0.50) | 1.26 GB |
| Parakeet TDT 0.6B v3 int8 | 19.0 % | 20 | 670 MB | **41 s (0.04)** | 1.33 GB |
| whisper small q5_1 | 24.6 % | 14 | 190 MB | not run on CPU (34 s on the GPU) | 0.53 GB |
| whisper base q5_1 | 54.1 % | 11 | 60 MB | not run on CPU (14 s on the GPU) | 0.39 GB |
| ML Kit advanced, es-ES (Pixel 11 Pro) | 25.2 % | **21** | 0 (system) | phone: 246 s (0.23) | phone: 0.20 GB |
| ML Kit basic, es-ES (Pixel 11 Pro) | not measured: its Spanish pack never finished downloading («will be retried automatically», two days running) | — | system pack | — | — |

On the phone (Pixel 11 Pro, Tensor, 4 threads, foreground service, screen in use by its owner):

| Engine | WER | Key terms | Time for 17.6 min (RTF) | Peak RAM (`VmHWM`) |
|---|---|---|---|---|
| Parakeet TDT 0.6B v3 int8 (sherpa-onnx 2.0.3) | 20.9 % | 18 | **58 s (0.055)**, load 2.3 s | 2.0 GB |
| ML Kit advanced, es-ES | 25.2 % | 21 | 246 s (0.23) | 0.20 GB |

Parakeet on the phone scored 1.9 points worse than on the Mac with the same weights: the phone
run read the five pieces separately (VAD reset between them), the Mac read them as one file. The
cut points differ; the model does not.

Turbo was run twice on the same bytes (Metal GPU: 16.4 %, CPU: 14.4 %); Whisper is not
deterministic at the window level, so its row is a range. A phone has no Metal, so the CPU time
is the honest one for it.

Sanity check: an independent pipeline measured the same meeting with whisper large-v3-turbo
(CTranslate2 and MLX) at 14.0–15.6 % WER; this harness gives 16.4 % with q5_0 weights and greedy decoding. The harness
agrees with an independent pipeline to within the quantisation.

What the numbers say so far:

- **Below `small`, Whisper is not usable on this audio.** `base` gets one word in two wrong; `tiny`
  (Omi's own on-device choice) is smaller still and was not worth running.
- **`small` misses every ticket number** (four four-digit numbers) and is 8 points behind `turbo`.
- **Turbo and Parakeet are the two real candidates**, 2.6–4.6 points apart, one key term apart.
- **Parakeet is 13× cheaper to run** (RTF 0.04 vs 0.50 on the same CPU), because a transducer has
  no autoregressive decoder. On the phone the gap is larger still (§4.2).

## 3. Reading

- **ML Kit advanced is not the native shortcut it looks like.** It keeps the key terms (21, like
  turbo) but makes the most errors of the three serious engines (25.2 %, 214 insertions), it is
  alpha, `es-ES` only, and only on a short phone list. It is the lightest by far (0.2 GB, no model
  to ship), so it stays a fallback for phones without room for a model.
- **Parakeet on the phone is fast enough to make «Transcribir ahora» real**: a 1 h conversation in
  minutes, not an hour.

## 4. What is still unmeasured

1. ✅ **ML Kit on the phone** (advanced done; basic waits on its language pack). Findings:
   it refuses a file without the `RECORD_AUDIO` permission (`ERROR_TYPE_INSUFFICIENT_PERMISSION`),
   and a file with no speech comes back as an error (`ERROR_TYPE_NO_SPEECH_DETECTED`), not an
   empty result. The full run was cut twice: by a back gesture on the phone (the bench was an
   activity; it is now a foreground service of type `mediaProcessing`) and by the phone leaving
   wireless debugging.
2. **Speed on a phone**: ✅ Parakeet, an hour of audio in ≈ 3.5 min. ✅ whisper.cpp
   (2026-11-30, no i8mm, 4 threads, `piece-001` = 264.6 s): small RTF 1.47, 0.6 GB, ≈ 240 mAh per
   hour of audio (batterystats power model, not a fuel-gauge reading); turbo RTF > 4.3 (cut after
   19 min on one piece). On this phone whisper is 25–80× slower than Parakeet. With i8mm small
   was 1.66 (no gain for q5_1). ✅ Battery per hour of audio: Parakeet ≈ 48 mAh (~1 %), small
   ≈ 240 mAh (~5 %).
3. **The `family` set**: their voices, their places.
4. **The users' phones**: one is a **Galaxy S24 Ultra SM-S928U1** (Snapdragon 8 Gen 3, SM8650,
   12 GB). SM8650 is not on ML Kit's advanced-mode list, so Parakeet is its only engine; 12 GB
   fits it. The other phone is not known yet.
