package com.liveratti.digausted.sttbench

/** Thin JNI wrapper over whisper.cpp (see app/src/main/cpp). A handle is one loaded model. */
object WhisperCpp {
    init { System.loadLibrary("whispercpp_jni") }

    /** Loads a ggml model file; throws if whisper.cpp cannot read it. */
    fun load(modelPath: String): Long {
        val handle = nativeInit(modelPath)
        require(handle != 0L) { "whisper_init failed for $modelPath" }
        return handle
    }

    /** Transcribes 16 kHz mono float samples whole; whisper.cpp windows >30 s audio itself. */
    fun transcribe(handle: Long, samples: FloatArray, language: String = "es", threads: Int = 4): String {
        val text = nativeTranscribe(handle, samples, language, threads)
        check(!text.startsWith("\u0001")) { text.drop(1) }
        return text
    }

    fun release(handle: Long) = nativeFree(handle)

    private external fun nativeInit(path: String): Long
    private external fun nativeTranscribe(handle: Long, samples: FloatArray, language: String, threads: Int): String
    private external fun nativeFree(handle: Long)
}
