#!/usr/bin/env bash
# Puts the speech model (ADR 0004) where the build bundles it: android/model-assets/models/.
#   ./fetch-model.sh                 # downloads the sherpa-onnx release files (~640 MB)
#   ./fetch-model.sh --from <dir>    # copies from a local dir holding
#                                    #   sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/ and silero_vad.onnx
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
dest="$here/model-assets/models"
name=sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8
base=https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models
mkdir -p "$dest/parakeet-tdt-0.6b-v3-int8"
if [[ "${1:-}" == "--from" ]]; then
  src="$2"
  cp "$src/silero_vad.onnx" "$dest/"
  for f in encoder.int8.onnx decoder.int8.onnx joiner.int8.onnx tokens.txt; do
    cp "$src/$name/$f" "$dest/parakeet-tdt-0.6b-v3-int8/"
  done
else
  tmp="$(mktemp -d)"
  trap 'rm -rf "$tmp"' EXIT
  curl -fL --retry 3 -m 3600 -o "$dest/silero_vad.onnx" "$base/silero_vad.onnx"
  curl -fL --retry 3 -m 3600 -o "$tmp/$name.tar.bz2" "$base/$name.tar.bz2"
  tar -xjf "$tmp/$name.tar.bz2" -C "$tmp"
  for f in encoder.int8.onnx decoder.int8.onnx joiner.int8.onnx tokens.txt; do
    mv "$tmp/$name/$f" "$dest/parakeet-tdt-0.6b-v3-int8/"
  done
fi
du -sh "$dest"
