package com.liveratti.digausted.transcription

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig

/**
 * Parakeet TDT 0.6B v3 (int8) through sherpa-onnx, with the settings measured on the phone in
 * Phase 0 (ADR 0002): greedy search, 4 threads, Silero VAD cuts of at most 20 s with 0.4 s of
 * silence to close one. Change them only with a new measurement.
 */
class Parakeet(private val models: ModelFiles, threads: Int = 4) : SpeechEngine {
    private val recognizer = OfflineRecognizer(
        null,
        OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = Transcriber.SAMPLE_RATE, featureDim = 80),
            modelConfig = OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(
                    encoder = models.file(ModelFiles.ENCODER).path,
                    decoder = models.file(ModelFiles.DECODER).path,
                    joiner = models.file(ModelFiles.JOINER).path,
                ),
                tokens = models.file(ModelFiles.TOKENS).path,
                numThreads = threads,
                modelType = "nemo_transducer",
            ),
            decodingMethod = "greedy_search",
        ),
    )

    override fun text(samples: FloatArray): String {
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(samples, Transcriber.SAMPLE_RATE)
            recognizer.decode(stream)
            return recognizer.getResult(stream).text
        } finally {
            stream.release()
        }
    }

    fun newGate(): SpeechGate = SileroGate(models)

    fun release() = recognizer.release()
}

/** Silero VAD through sherpa-onnx, the speech gate of the transcriber and of the bridge's split. */
class SileroGate(models: ModelFiles) : SpeechGate {
    private val vad = Vad(
        null,
        VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(
                model = models.file(ModelFiles.VAD).path,
                minSilenceDuration = 0.4f,
                maxSpeechDuration = 20f,
            ),
            sampleRate = Transcriber.SAMPLE_RATE,
            numThreads = 1,
        ),
    )

    override fun accept(samples: FloatArray) {
        var k = 0
        while (k < samples.size) {
            val end = minOf(k + WINDOW, samples.size)
            vad.acceptWaveform(samples.copyOfRange(k, end))
            k = end
        }
    }

    override fun inSpeech(): Boolean = vad.isSpeechDetected()

    override fun flush() = vad.flush()

    override fun poll(): SpeechGate.Cut? {
        if (vad.empty()) return null
        val s = vad.front()
        vad.pop()
        return SpeechGate.Cut(s.start, s.samples)
    }

    /** Forgets everything heard, so the next chunk starts as if through a new gate (0.12.0). */
    override fun reset() = vad.reset()

    override fun release() = vad.release()

    private companion object {
        const val WINDOW = 512
    }
}
