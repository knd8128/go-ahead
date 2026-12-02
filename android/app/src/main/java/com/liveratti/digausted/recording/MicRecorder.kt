package com.liveratti.digausted.recording

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaRecorder
import android.util.Log
import com.liveratti.digausted.pendant.ChunkCutter

/**
 * The phone's own microphone as a second source of audio (asked for on 2026-12-01: the pendant
 * must not be the only way in). It makes exactly what the pendant makes — 20 ms Opus packets,
 * cut into ~30 s chunks by [ChunkCutter] — so everything downstream (the store, the
 * transcriber, the player, the export, the Drive copy) works on it without knowing where it
 * came from.
 *
 * ⚠️ The phone records at 48 kHz, the pendant at 16 kHz. Both are Opus and both decode at
 * 48 kHz, and OpusHead's input rate is metadata a decoder ignores (RFC 7845 §5.1), so a day
 * that mixes the two still joins into one file that plays and transcribes.
 *
 * Audio is timed by the packets themselves ([OggOpus.samples48k]), not by the clock on each
 * read: a chunk's stamp must be the moment its first sample was heard.
 */
class MicRecorder(private val onChunk: (ChunkCutter.Chunk) -> Unit) {
    private val cutter = ChunkCutter()
    private var thread: Thread? = null
    @Volatile private var stopping = false

    /** Milliseconds of audio taken in so far, for the screen's clock. */
    @Volatile var heardMs: Long = 0L
        private set

    @Volatile var running: Boolean = false
        private set

    /** Starts recording on its own thread. False if the phone would not open the microphone. */
    @Synchronized
    fun start(): Boolean {
        if (running) return true
        if (!encoderAvailable()) {
            Log.w(TAG, "this phone has no Opus encoder")
            return false
        }
        val record = open() ?: return false
        val codec = try {
            encoder()
        } catch (e: Exception) {
            Log.w(TAG, "the Opus encoder did not start", e)
            release(record)
            return false
        }
        stopping = false
        heardMs = 0
        running = true
        thread = Thread({ loop(record, codec) }, "digausted.mic").apply { priority = Thread.NORM_PRIORITY; start() }
        return true
    }

    /** Stops and waits for the last chunk to be handed over, so nothing heard is lost. */
    @Synchronized
    fun stop() {
        if (!running) return
        stopping = true
        thread?.join(STOP_WAIT_MS)
        thread = null
        running = false
    }

    private fun loop(record: AudioRecord, codec: MediaCodec) {
        val pcm = ByteArray(FRAME_BYTES)
        val info = MediaCodec.BufferInfo()
        var startedAt = 0.0
        var elapsedMs = 0L
        try {
            record.startRecording()
            while (!stopping) {
                if (!read(record, pcm)) break
                val index = codec.dequeueInputBuffer(TIMEOUT_US)
                if (index >= 0) {
                    val buffer = codec.getInputBuffer(index)!!
                    buffer.clear()
                    buffer.put(pcm)
                    codec.queueInputBuffer(index, 0, pcm.size, elapsedMs * 1000, 0)
                }
                if (startedAt == 0.0) startedAt = System.currentTimeMillis() / 1000.0 - FRAME_MS / 1000.0
                elapsedMs = drain(codec, info, startedAt, elapsedMs)
            }
            // Tell the encoder the speech is over and take what it still holds.
            val index = codec.dequeueInputBuffer(TIMEOUT_US)
            if (index >= 0) codec.queueInputBuffer(index, 0, 0, elapsedMs * 1000, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            val until = System.currentTimeMillis() + DRAIN_MS
            while (System.currentTimeMillis() < until) {
                val before = elapsedMs
                elapsedMs = drain(codec, info, startedAt, elapsedMs)
                if (elapsedMs == before) break
            }
        } catch (e: Exception) {
            Log.w(TAG, "the microphone stopped", e)
        } finally {
            cutter.cut()?.let(onChunk)
            release(record)
            try { codec.stop() } catch (_: Exception) {}
            codec.release()
            running = false
        }
    }

    /** One whole 20 ms frame, or false when the microphone gave up. */
    private fun read(record: AudioRecord, pcm: ByteArray): Boolean {
        var got = 0
        while (got < pcm.size) {
            val n = record.read(pcm, got, pcm.size - got)
            if (n <= 0) return false
            got += n
            if (stopping && got < pcm.size) return false
        }
        return true
    }

    /** Hands every finished packet to the cutter, timed by the audio heard before it. */
    private fun drain(codec: MediaCodec, info: MediaCodec.BufferInfo, startedAt: Double, elapsedMs: Long): Long {
        var at = elapsedMs
        while (true) {
            val out = codec.dequeueOutputBuffer(info, 0)
            if (out < 0) return at
            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                val packet = ByteArray(info.size)
                codec.getOutputBuffer(out)!!.apply { position(info.offset); limit(info.offset + info.size) }.get(packet)
                cutter.append(packet, startedAt + at / 1000.0)?.let(onChunk)
                at += OggOpus.samples48k(packet) / 48
                heardMs = at
            }
            codec.releaseOutputBuffer(out, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return at
        }
    }

    private fun open(): AudioRecord? {
        val size = maxOf(AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), FRAME_BYTES * 8)
        for (source in listOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)) {
            val record = try {
                AudioRecord(source, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size * 2)
            } catch (e: Exception) {
                Log.w(TAG, "the microphone did not open", e)
                null
            }
            if (record != null && record.state == AudioRecord.STATE_INITIALIZED) return record
            record?.release()
        }
        return null
    }

    private fun encoder(): MediaCodec {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, RATE, 1).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, FRAME_BYTES)
            setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            setInteger(MediaFormat.KEY_CHANNEL_COUNT, 1)
            setInteger(MediaFormat.KEY_COMPLEXITY, 5)
        }
        val name = MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(format)
            ?: MediaCodecList(MediaCodecList.ALL_CODECS).findEncoderForFormat(format)
            ?: error("no Opus encoder")
        return MediaCodec.createByCodecName(name).apply {
            configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            start()
        }
    }

    private fun release(record: AudioRecord) {
        try { record.stop() } catch (_: Exception) {}
        record.release()
    }

    companion object {
        private const val TAG = "digausted.mic"
        const val RATE = 48_000
        const val FRAME_MS = 20
        /** 20 ms of 48 kHz mono 16-bit audio. */
        const val FRAME_BYTES = RATE / 1000 * FRAME_MS * 2
        private const val BIT_RATE = 24_000
        private const val TIMEOUT_US = 10_000L
        private const val DRAIN_MS = 500L
        private const val STOP_WAIT_MS = 3_000L

        /** Whether this phone can encode Opus at all; without it there is nothing to record into. */
        fun encoderAvailable(): Boolean = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
            info.isEncoder && info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_AUDIO_OPUS, ignoreCase = true) }
        }
    }
}
