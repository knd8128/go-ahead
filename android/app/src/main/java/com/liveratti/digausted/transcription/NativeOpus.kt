package com.liveratti.digausted.transcription

import com.liveratti.digausted.recording.OggReader
import java.io.File

/**
 * A chunk decoded by libopus itself, straight to 16 kHz (ADR 0007). It is what the speech gate
 * hears all day, on every 30 s of audio, with transcription on or off: MediaCodec hands each
 * 20 ms packet to another process and back, 1 500 times per chunk, and was the largest part of
 * that work (measured 2026-12-24, `docs/WORKLOG.md`).
 *
 * The transcriber keeps [OpusDecoder], the path its accuracy was measured on. Where the library
 * does not load, the gate falls back to it too.
 */
object NativeOpus : PcmSource {
    private val loaded: Boolean = try {
        System.loadLibrary("goaheadopus")
        true
    } catch (_: Throwable) {
        false
    }

    private val fallback by lazy { OpusDecoder() }

    override fun pcm16k(file: File): FloatArray {
        if (!loaded) return fallback.pcm16k(file)
        val packets = OggReader.audioPackets(file.readBytes())
        val all = ByteArray(packets.sumOf { it.size })
        val sizes = IntArray(packets.size)
        var at = 0
        packets.forEachIndexed { i, p ->
            p.copyInto(all, at)
            sizes[i] = p.size
            at += p.size
        }
        return decode16k(all, sizes) ?: fallback.pcm16k(file)
    }

    private external fun decode16k(packets: ByteArray, sizes: IntArray): FloatArray?
}
