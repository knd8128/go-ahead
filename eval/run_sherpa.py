# /// script
# requires-python = ">=3.10"
# dependencies = ["sherpa-onnx>=1.12", "numpy", "soundfile"]
# ///
"""Transcribe one WAV with a sherpa-onnx offline transducer (e.g. Parakeet TDT v3),
cutting at Silero VAD speech boundaries (≤ 20 s), as an Android build would.
Usage: uv run run_sherpa.py <model-dir> <silero_vad.onnx> <in.wav> <out-prefix> [threads]
"""
import json, resource, sys, time
from pathlib import Path
import numpy as np, sherpa_onnx, soundfile as sf

model_dir, vad_path, wav, out = Path(sys.argv[1]), sys.argv[2], sys.argv[3], sys.argv[4]
threads = int(sys.argv[5]) if len(sys.argv) > 5 else 4
t0 = time.time()
rec = sherpa_onnx.OfflineRecognizer.from_transducer(
    encoder=str(next(model_dir.glob("encoder*.onnx"))), decoder=str(next(model_dir.glob("decoder*.onnx"))),
    joiner=str(next(model_dir.glob("joiner*.onnx"))), tokens=str(model_dir / "tokens.txt"),
    num_threads=threads, model_type="nemo_transducer", decoding_method="greedy_search")
cfg = sherpa_onnx.VadModelConfig()
cfg.silero_vad.model = vad_path
cfg.silero_vad.min_silence_duration = 0.4
cfg.silero_vad.max_speech_duration = 20
cfg.sample_rate = 16000
vad = sherpa_onnx.VoiceActivityDetector(cfg, buffer_size_in_seconds=60)
audio, sr = sf.read(wav, dtype="float32")
assert sr == 16000
texts = []
def drain():
    while not vad.empty():
        s = rec.create_stream(); s.accept_waveform(16000, vad.front.samples); rec.decode_stream(s)
        texts.append(s.result.text.strip()); vad.pop()
for i in range(0, len(audio), 512):
    vad.accept_waveform(audio[i:i + 512]); drain()
vad.flush(); drain()
Path(out + ".txt").write_text("\n".join(t for t in texts if t) + "\n", encoding="utf-8")
Path(out + ".cost.json").write_text(json.dumps({"seconds": round(time.time() - t0, 1),
    "max_rss_bytes": resource.getrusage(resource.RUSAGE_SELF).ru_maxrss}))
