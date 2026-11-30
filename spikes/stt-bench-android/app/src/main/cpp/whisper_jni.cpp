// Minimal JNI bridge to whisper.cpp for the STT bench: load a ggml model, transcribe one
// 16 kHz mono float buffer, free. Decoding mirrors eval/run_whisper_cpp.sh on the desktop:
// `whisper-cli -l es -t N -bs 1 -bo 1 -np` (greedy, best_of 1, everything else default).
#include <jni.h>
#include <android/log.h>
#include <string>
#include "whisper.h"

#define TAG "STTBENCH"
#define JNI(name) Java_com_liveratti_digausted_sttbench_WhisperCpp_##name

extern "C" {

JNIEXPORT jlong JNICALL JNI(nativeInit)(JNIEnv *env, jobject, jstring path) {
    const char *p = env->GetStringUTFChars(path, nullptr);
    whisper_context_params cparams = whisper_context_default_params();
    cparams.use_gpu = false;
    whisper_context *ctx = whisper_init_from_file_with_params(p, cparams);
    env->ReleaseStringUTFChars(path, p);
    return reinterpret_cast<jlong>(ctx);
}

// Returns the text, or a string starting with \x01 when whisper_full failed.
JNIEXPORT jstring JNICALL JNI(nativeTranscribe)(
        JNIEnv *env, jobject, jlong handle, jfloatArray samples, jstring language, jint threads) {
    auto *ctx = reinterpret_cast<whisper_context *>(handle);
    if (ctx == nullptr) return env->NewStringUTF("\x01null context");
    const char *lang = env->GetStringUTFChars(language, nullptr);
    jsize n = env->GetArrayLength(samples);
    jfloat *data = env->GetFloatArrayElements(samples, nullptr);

    whisper_full_params params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    params.language = lang;
    params.n_threads = threads;
    params.greedy.best_of = 1;
    params.translate = false;
    params.print_realtime = false;
    params.print_progress = false;
    params.print_timestamps = false;
    params.print_special = false;

    std::string text;
    if (whisper_full(ctx, params, data, n) == 0) {
        int segments = whisper_full_n_segments(ctx);
        for (int i = 0; i < segments; i++) {
            std::string t = whisper_full_get_segment_text(ctx, i);
            // whisper emits a leading space per segment; one segment per line, like the CLI's txt.
            size_t b = t.find_first_not_of(' ');
            text += (b == std::string::npos ? std::string() : t.substr(b)) + "\n";
        }
    } else {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "whisper_full failed");
        text = "\x01whisper_full failed";
    }
    env->ReleaseFloatArrayElements(samples, data, JNI_ABORT);
    env->ReleaseStringUTFChars(language, lang);
    return env->NewStringUTF(text.c_str());
}

JNIEXPORT void JNICALL JNI(nativeFree)(JNIEnv *, jobject, jlong handle) {
    whisper_free(reinterpret_cast<whisper_context *>(handle));
}

}  // extern "C"
