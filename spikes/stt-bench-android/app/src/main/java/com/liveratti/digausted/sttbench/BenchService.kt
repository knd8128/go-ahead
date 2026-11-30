package com.liveratti.digausted.sttbench

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.audio.AudioSource
import com.google.mlkit.genai.speechrecognition.SpeechRecognition
import com.google.mlkit.genai.speechrecognition.SpeechRecognizerOptions
import com.google.mlkit.genai.speechrecognition.SpeechRecognizerRequest
import com.google.mlkit.genai.speechrecognition.SpeechRecognizerResponse
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/**
 * Developer-only speech-to-text bench, a foreground service of type mediaProcessing
 * (the same shape the product's «Transcribir ahora» will have), driven from adb so it
 * never takes the phone's screen:
 *
 *   adb shell am start-foreground-service -n com.liveratti.digausted.sttbench/.BenchService \
 *     --es engine mlkit-advanced|mlkit-basic|sherpa-transducer|whisper-cpp \
 *     --es inputs piece-000.wav,piece-001.wav --es tag <name> [--es locale es-ES] \
 *     [--es model parakeet-dir|ggml-large-v3-turbo-q5_0.bin] [--ei threads 4]
 *
 * Engines: `mlkit-*` (ML Kit GenAI, `--es locale`), `sherpa-transducer` (Parakeet, `--es model` is a
 * directory, VAD cuts <= 20 s) and `whisper-cpp` (whisper.cpp JNI, `--es model` is a ggml file,
 * default ggml-large-v3-turbo-q5_0.bin; language es, greedy, each input transcribed whole).
 *
 * Inputs and models live in the app's external files dir; results go to `out/<tag>.txt`
 * and `out/<tag>.json` there. Every input is transcribed whole (one-shot), in order.
 */
class BenchService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("bench", "Bench", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, notification("Transcribiendo…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
        intent ?: return START_NOT_STICKY
        run(intent)
        return START_NOT_STICKY
    }

    private fun notification(text: String): Notification = Notification.Builder(this, "bench")
        .setSmallIcon(android.R.drawable.ic_btn_speak_now).setContentTitle("STT bench").setContentText(text).build()

    private fun run(intent: Intent) {
        val engine = intent.getStringExtra("engine") ?: return say("Missing --es engine")
        val inputs = intent.getStringExtra("inputs")?.split(",")?.filter { it.isNotBlank() }
            ?: return say("Missing --es inputs")
        val tag = intent.getStringExtra("tag") ?: engine
        val locale = intent.getStringExtra("locale") ?: "es-ES"
        val root = getExternalFilesDir(null)!!
        val out = File(root, "out").apply { mkdirs() }
        scope.launch {
            val started = SystemClock.elapsedRealtime()
            val result = runCatching {
                withContext(Dispatchers.Default) {
                    when (engine) {
                        "mlkit-advanced", "mlkit-basic" ->
                            mlkit(engine == "mlkit-advanced", Locale.forLanguageTag(locale), inputs.map { File(root, it) })
                        "sherpa-transducer" ->
                            sherpa(File(root, intent.getStringExtra("model") ?: "parakeet"),
                                intent.getIntExtra("threads", 4), inputs.map { File(root, it) })
                        "whisper-cpp" ->
                            whisperCpp(File(root, intent.getStringExtra("model") ?: "ggml-large-v3-turbo-q5_0.bin"),
                                intent.getIntExtra("threads", 4), inputs.map { File(root, it) })
                        else -> error("Unknown engine $engine")
                    }
                }
            }
            val elapsed = (SystemClock.elapsedRealtime() - started) / 1000.0
            val audioSeconds = inputs.sumOf { wavSeconds(File(root, it)) }
            val meta = JSONObject()
                .put("engine", engine).put("locale", locale).put("tag", tag)
                .put("wall_seconds", elapsed).put("audio_seconds", audioSeconds)
                .put("rtf", if (audioSeconds > 0) elapsed / audioSeconds else JSONObject.NULL)
                .put("vm_hwm_kb", vmHwmKb()).put("device", android.os.Build.MODEL)
                .put("sdk", android.os.Build.VERSION.SDK_INT)
            result.onSuccess { (text, notes) ->
                File(out, "$tag.txt").writeText(text)
                meta.put("ok", true).put("notes", notes)
            }.onFailure { meta.put("ok", false).put("error", it.toString()).put("stack", it.stackTraceToString().take(2000)) }
            File(out, "$tag.json").writeText(meta.toString(1))
            Log.i(TAG, "BENCH_DONE $tag $meta")
            say("Listo: $tag")
            stopSelf()
        }
    }

    /** ML Kit GenAI Speech Recognition, one-shot per file. */
    private suspend fun mlkit(advanced: Boolean, locale: Locale, files: List<File>): Pair<String, String> {
        val options = SpeechRecognizerOptions.builder().apply {
            this.locale = locale
            preferredMode = if (advanced) SpeechRecognizerOptions.Mode.MODE_ADVANCED else SpeechRecognizerOptions.Mode.MODE_BASIC
        }.build()
        val recognizer = SpeechRecognition.getClient(options)
        val notes = StringBuilder()
        try {
            val feature = recognizer.checkStatus()
            notes.append("status=$feature ")
            if (feature == FeatureStatus.UNAVAILABLE) error("ML Kit speech UNAVAILABLE for $locale advanced=$advanced")
            if (feature == FeatureStatus.DOWNLOADABLE || feature == FeatureStatus.DOWNLOADING) {
                val t = SystemClock.elapsedRealtime()
                recognizer.download().collect { d ->
                    Log.i(TAG, "download $d")
                    if (d is DownloadStatus.DownloadFailed) error("download failed: $d")
                }
                notes.append("download_s=${(SystemClock.elapsedRealtime() - t) / 1000} ")
            }
            val texts = mutableListOf<String>()
            for ((i, f) in files.withIndex()) {
                withContext(Dispatchers.Main) { say("ML Kit ${i + 1}/${files.size}: ${f.name}") }
                val source = AudioSource.fromFile(f)
                try {
                    val request = SpeechRecognizerRequest.builder().apply { audioSource = source }.build()
                    recognizer.startRecognition(request).collect { r ->
                        when (r) {
                            is SpeechRecognizerResponse.FinalTextResponse -> texts += r.text.trim()
                            // A file with no speech is an empty answer, not a failure.
                            is SpeechRecognizerResponse.ErrorResponse ->
                                if ("NO_SPEECH" in r.e.toString()) notes.append("no_speech=${f.name} ")
                                else error("recognition error on ${f.name}: ${r.e}")
                            else -> Unit
                        }
                    }
                } finally {
                    source.close()
                }
            }
            return texts.filter { it.isNotEmpty() }.joinToString("\n") + "\n" to notes.toString().trim()
        } finally {
            recognizer.close()
        }
    }

    /** sherpa-onnx offline transducer (Parakeet TDT), cut at Silero VAD boundaries ≤ 20 s. */
    private suspend fun sherpa(modelDir: File, threads: Int, files: List<File>): Pair<String, String> {
        fun pick(prefix: String) = modelDir.listFiles()!!.first { it.name.startsWith(prefix) && it.name.endsWith(".onnx") }.path
        val t = SystemClock.elapsedRealtime()
        val recognizer = OfflineRecognizer(
            null,
            OfflineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
                modelConfig = OfflineModelConfig(
                    transducer = OfflineTransducerModelConfig(encoder = pick("encoder"), decoder = pick("decoder"), joiner = pick("joiner")),
                    tokens = File(modelDir, "tokens.txt").path,
                    numThreads = threads,
                    modelType = "nemo_transducer",
                ),
                decodingMethod = "greedy_search",
            ),
        )
        val loadSeconds = (SystemClock.elapsedRealtime() - t) / 1000.0
        val vad = Vad(
            null,
            VadModelConfig(
                sileroVadModelConfig = SileroVadModelConfig(
                    model = File(modelDir.parentFile, "silero_vad.onnx").path,
                    minSilenceDuration = 0.4f,
                    maxSpeechDuration = 20f,
                ),
                sampleRate = 16000,
                numThreads = 1,
            ),
        )
        val texts = mutableListOf<String>()
        fun drain() {
            while (!vad.empty()) {
                val stream = recognizer.createStream()
                stream.acceptWaveform(vad.front().samples, 16000)
                recognizer.decode(stream)
                recognizer.getResult(stream).text.trim().takeIf { it.isNotEmpty() }?.let { texts += it }
                stream.release()
                vad.pop()
            }
        }
        try {
            for ((i, f) in files.withIndex()) {
                withContext(Dispatchers.Main) { say("Parakeet ${i + 1}/${files.size}: ${f.name}") }
                val samples = readPcm16(f)
                var k = 0
                while (k < samples.size) {
                    val end = minOf(k + 512, samples.size)
                    vad.acceptWaveform(samples.copyOfRange(k, end))
                    drain()
                    k = end
                }
                vad.flush()
                drain()
                vad.reset()
            }
        } finally {
            vad.release()
            recognizer.release()
        }
        return texts.joinToString("\n") + "\n" to "load_s=$loadSeconds threads=$threads"
    }

    /** whisper.cpp via JNI, language es, greedy (same flags as eval/run_whisper_cpp.sh); each file whole. */
    private suspend fun whisperCpp(model: File, threads: Int, files: List<File>): Pair<String, String> {
        require(model.exists()) { "model not found: ${model.path}" }
        val t = SystemClock.elapsedRealtime()
        val handle = WhisperCpp.load(model.path)
        val loadSeconds = (SystemClock.elapsedRealtime() - t) / 1000.0
        val vmHwmAfterLoadKb = vmHwmKb()
        val texts = mutableListOf<String>()
        try {
            for ((i, f) in files.withIndex()) {
                withContext(Dispatchers.Main) { say("whisper.cpp ${i + 1}/${files.size}: ${f.name}") }
                val text = WhisperCpp.transcribe(handle, readPcm16(f), "es", threads).trim()
                if (text.isNotEmpty()) texts += text
            }
        } finally {
            WhisperCpp.release(handle)
        }
        return texts.joinToString("\n") + "\n" to
            "model=${model.name} load_s=$loadSeconds vm_hwm_after_load_kb=$vmHwmAfterLoadKb threads=$threads"
    }

    private fun readPcm16(f: File): FloatArray {
        val bytes = f.readBytes()
        val data = findDataChunk(bytes)
        val buf = ByteBuffer.wrap(bytes, data.first, data.second).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(data.second / 2) { buf.short / 32768f }
    }

    private fun findDataChunk(b: ByteArray): Pair<Int, Int> {
        val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        var p = 12
        while (p + 8 <= b.size) {
            val id = String(b, p, 4, Charsets.US_ASCII)
            val size = bb.getInt(p + 4)
            if (id == "data") return p + 8 to minOf(size, b.size - p - 8)
            p += 8 + size + (size and 1)
        }
        error("no data chunk")
    }

    private fun wavSeconds(f: File): Double = runCatching {
        RandomAccessFile(f, "r").use { findDataChunk(f.readBytes()).second / 32000.0 }
    }.getOrDefault(0.0)

    private fun vmHwmKb(): Long = File("/proc/self/status").readLines()
        .firstOrNull { it.startsWith("VmHWM:") }?.filter { it.isDigit() }?.toLongOrNull() ?: -1

    private fun say(text: String) {
        getSystemService(NotificationManager::class.java).notify(1, notification(text))
        Log.i(TAG, text)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object { private const val TAG = "STTBENCH" }
}
