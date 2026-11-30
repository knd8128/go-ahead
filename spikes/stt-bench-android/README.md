# stt-bench-android — measure on-device recognizers on a real phone

A developer-only foreground service (type `mediaProcessing`, the shape «Transcribir ahora» will
have) that transcribes WAV files already on the phone and writes `out/<tag>.txt` + `out/<tag>.json`
(wall time, RTF, peak memory `VmHWM`, device) in its external files dir.

Engines: `mlkit-advanced`, `mlkit-basic` (ML Kit GenAI Speech Recognition `1.0.0-alpha2`) and
`sherpa-transducer` (sherpa-onnx 2.0.3, e.g. Parakeet TDT v3, cut at Silero VAD ≤ 20 s) and
`whisper-cpp` (whisper.cpp v1.9.5 through JNI; each file transcribed whole, language `es`, greedy
decoding, the same settings as `eval/run_whisper_cpp.sh`).

Build prerequisites for `whisper-cpp`: Android NDK `29.0.14206865` and CMake `3.31.6`
(`sdkmanager "ndk;29.0.14206865" "cmake;3.31.6"`; cmdline-tools in `~/Library/Android/sdk/cmdline-tools/latest`).
The first build clones whisper.cpp at the pinned tag into `third_party/` (gitignored) via CMake
FetchContent, so it needs network once. The tag lives in `app/src/main/cpp/CMakeLists.txt`.

```bash
cp <path>/sherpa-onnx-2.0.3.aar libs/   # from the sherpa-onnx v2.0.3 release; not in git
./gradlew assembleDebug
adb -s <serial> install -r app/build/outputs/apk/debug/app-debug.apk
adb -s <serial> shell pm grant com.liveratti.digausted.sttbench android.permission.RECORD_AUDIO
adb -s <serial> shell pm grant com.liveratti.digausted.sttbench android.permission.POST_NOTIFICATIONS
R=/sdcard/Android/data/com.liveratti.digausted.sttbench/files
adb -s <serial> push ../../eval/data/ref-345/piece-00*.wav $R/
# from the repo root:
spikes/stt-bench-android/run-on-device.sh <serial> mlkit-advanced pixel11-mlkit-advanced-es-ES \
  piece-000.wav,piece-001.wav,piece-002.wav,piece-003.wav,piece-004.wav --es locale es-ES
# Parakeet: push the model dir as $R/parakeet/ and silero_vad.onnx as $R/silero_vad.onnx, then
spikes/stt-bench-android/run-on-device.sh <serial> sherpa-transducer pixel11-parakeet-v3 piece-001.wav,... --ei threads 4
# whisper.cpp: push a ggml model (name it with --es model, default ggml-large-v3-turbo-q5_0.bin), then
adb -s <serial> push <models>/ggml-large-v3-turbo-q5_0.bin $R/
spikes/stt-bench-android/run-on-device.sh <serial> whisper-cpp pixel11-whisper-turbo-q5 piece-001.wav,... --ei threads 4
#   other sizes: push ggml-small-q5_1.bin / ggml-base-q5_1.bin and add --es model <file>.
#   result json notes carry model, load_s and vm_hwm_after_load_kb; vm_hwm_kb is the peak.
# when done, take the audio off the phone:
adb -s <serial> uninstall com.liveratti.digausted.sttbench
```

Findings (2026-11-30): ML Kit refuses a file without `RECORD_AUDIO`
(`ERROR_TYPE_INSUFFICIENT_PERMISSION`); a file with no speech returns
`ERROR_TYPE_NO_SPEECH_DETECTED` instead of an empty result; a bench as an activity gets killed
by a back gesture on a phone in use, hence the service.
