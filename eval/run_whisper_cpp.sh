#!/bin/bash
# Transcribe one WAV with whisper.cpp (the same engine and quantised weights an
# Android build would ship). Usage: run_whisper_cpp.sh <ggml-model.bin> <in.wav> <out-prefix> [threads]
set -euo pipefail
model=$1 in=$2 out=$3 threads=${4:-4}
start=$(date +%s)
/usr/bin/time -l whisper-cli -m "$model" -f "$in" -l es -t "$threads" -bs 1 -bo 1 \
  ${WHISPER_EXTRA:-} -otxt -of "$out" -np > "$out.log" 2> "$out.time"
end=$(date +%s)
echo "{\"seconds\": $((end - start)), \"max_rss_bytes\": $(grep 'maximum resident' "$out.time" | awk '{print $1}')}" > "$out.cost.json"
