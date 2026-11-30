# eval — choose the recognizer by measuring it on pendant audio

A model card's WER is someone else's audio. The pendant's microphone loses 2.5–4 kHz, people
talk across a room, and the speech is Mexican Spanish with English terms mixed in. So every
candidate is run on **real pendant audio** with a **reference transcript**, and scored the same way.

## Sets

| Set | Audio | Reference | Status |
|---|---|---|---|
| `ref-345` | An Omi pendant worn during a 7-speaker work stand-up (2026-11-17), 1 056 s of speech after a speech gate. Private: not distributed | The transcript of a commercial phone transcription app (ideaShell) recorded in the same room, 2 200 words, extracted with `extract_ideashell_reference.py` | ✅ |
| `family` | 20–30 min from the users' own pendants, in their everyday settings | Hand-corrected, starting from the best model's output | 📐 needs their audio |

⚠️ `ref-345`'s reference is another recognizer's output, not hand-checked text. It has errors of
its own, so read the WER as "distance from a good commercial transcript", not as absolute
truth; the gaps between candidates are what decide. `family` exists to fix that.

⚠️⚠️ **Audio and transcripts never enter git** (`eval/data/` is gitignored). They contain other
people's voices and a work meeting. Only scores and the code are committed.

## Metrics

- **WER**: lower-cased, accents folded, punctuation removed (`score.py`).
- **Terms**: recall of 28 words the meeting is about (ticket numbers, people's names, project
  nouns), in `data/<set>/terms.txt` (private, like the audio). These are the words a summary or a search depends on.
- **Cost on the phone**: wall time over audio time (RTF), peak memory (`VmHWM`), model size.

## Run

Python ≥ 3.9 (`score.py` uses built-in generics).

```bash
# Mac (quality; same weights as the phone, so quality carries over)
./run_whisper_cpp.sh <models>/ggml-<model>.bin data/ref-345/full.wav data/ref-345/out/<tag>
uv run run_sherpa.py <sherpa-model-dir> <silero_vad.onnx> data/ref-345/full.wav data/ref-345/out/<tag>
python3 score.py data/ref-345/reference.txt data/ref-345/terms.txt data/ref-345/out/*.txt

# Phone (quality of on-device-only engines + real cost): see ../spikes/stt-bench-android/
```

Results and the decision: `../docs/research/01-on-device-stt-android.md` and ADR 0002.
