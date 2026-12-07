package com.liveratti.digausted.transcription

import android.content.Context
import java.io.File
import java.io.FileOutputStream

/**
 * The speech model on this phone (ADR 0004): Parakeet TDT 0.6B v3 int8 and Silero VAD, about
 * 670 MB, in `noBackupFilesDir/models`. sherpa-onnx loads a model from a file path, so the copy
 * the APK carries in its assets is copied there once, the first time it is needed; a phone that
 * already has the files (put there by `adb` while developing) skips the copy.
 */
class ModelFiles(private val context: Context) {
    val dir = File(context.noBackupFilesDir, "models")

    fun file(name: String) = File(dir, name)

    /** Every file is in place and the copy that put it there finished. */
    fun ready(): Boolean = ALL.all { file(it).length() > 0 } && (file(COMPLETE).exists() || !bundled())

    /** The APK carries the model in its assets. */
    fun bundled(): Boolean = try {
        context.assets.open("$ASSETS/$VAD").use { true }
    } catch (_: Exception) {
        false
    }

    /**
     * Only the speech gate (≈ 2 MB), for a phone that keeps the audio without transcribing it:
     * the bridge's split by speech needs Silero and nothing of Parakeet (2026-12-06).
     */
    fun installGate(): Boolean {
        val target = file(VAD)
        if (target.length() > 0) return true
        if (!bundled()) return false
        dir.mkdirs()
        val tmp = File(dir, ".$VAD.tmp")
        return try {
            context.assets.open("$ASSETS/$VAD").use { input -> FileOutputStream(tmp).use { input.copyTo(it); it.fd.sync() } }
            tmp.renameTo(target)
        } catch (_: Exception) {
            tmp.delete()
            false
        }
    }

    /** Copies the bundled model into place, reporting the fraction done. False if the APK has none. */
    fun install(progress: (Float) -> Unit): Boolean {
        if (ready()) return true
        if (!bundled()) return false
        dir.mkdirs()
        file(COMPLETE).delete()
        val sizes = ALL.associateWith { name -> context.assets.openFd("$ASSETS/$name").use { it.length } }
        val total = sizes.values.sum().toFloat()
        var done = 0L
        for (name in ALL) {
            val target = file(name)
            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile, ".${target.name}.tmp")
            context.assets.open("$ASSETS/$name").use { input ->
                FileOutputStream(tmp).use { out ->
                    val buf = ByteArray(1 shl 20)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        progress(done / total)
                    }
                    out.fd.sync()
                }
            }
            if (!tmp.renameTo(target)) error("could not place $name")
        }
        file(COMPLETE).writeText("ok")
        return true
    }

    companion object {
        /** Where the build puts the model inside the APK (`android/model-assets/models/`). */
        const val ASSETS = "models"
        private const val PARAKEET = "parakeet-tdt-0.6b-v3-int8"
        const val ENCODER = "$PARAKEET/encoder.int8.onnx"
        const val DECODER = "$PARAKEET/decoder.int8.onnx"
        const val JOINER = "$PARAKEET/joiner.int8.onnx"
        const val TOKENS = "$PARAKEET/tokens.txt"
        const val VAD = "silero_vad.onnx"
        private const val COMPLETE = ".complete"
        val ALL = listOf(VAD, TOKENS, DECODER, JOINER, ENCODER)
    }
}
