package com.gemini.explorer.util

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

object Wav {
    /** Wraps 16-bit mono little-endian PCM in a WAV container. */
    fun fromPcm16(pcm: ByteArray, sampleRate: Int): ByteArray {
        val out = ByteArray(44 + pcm.size)
        val bb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray(Charsets.US_ASCII))
        bb.putInt(36 + pcm.size)
        bb.put("WAVE".toByteArray(Charsets.US_ASCII))
        bb.put("fmt ".toByteArray(Charsets.US_ASCII))
        bb.putInt(16)
        bb.putShort(1)
        bb.putShort(1)
        bb.putInt(sampleRate)
        bb.putInt(sampleRate * 2)
        bb.putShort(2)
        bb.putShort(16)
        bb.put("data".toByteArray(Charsets.US_ASCII))
        bb.putInt(pcm.size)
        bb.put(pcm)
        return out
    }

    /** Generates a sine tone as 16-bit mono little-endian PCM. */
    fun sine(seconds: Int, sampleRate: Int, hz: Double): ByteArray {
        val n = seconds * sampleRate
        val out = ByteArray(n * 2)
        for (i in 0 until n) {
            val v = (sin(2.0 * PI * hz * i / sampleRate) * 0.4 * Short.MAX_VALUE).toInt()
            out[2 * i] = (v and 0xFF).toByte()
            out[2 * i + 1] = ((v shr 8) and 0xFF).toByte()
        }
        return out
    }
}

/** Plays 16-bit mono PCM through the speaker. No permission is needed for playback. */
class PcmPlayer {
    private var track: AudioTrack? = null

    @Synchronized
    fun play(pcm: ByteArray, sampleRate: Int): Boolean {
        stop()
        val length = pcm.size - pcm.size % 2
        if (length < 2) return false
        return try {
            val t = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(length)
                .build()
            t.write(pcm, 0, length)
            t.play()
            track = t
            true
        } catch (e: Exception) {
            false
        }
    }

    @Synchronized
    fun stop() {
        val t = track
        if (t != null) {
            try {
                t.stop()
            } catch (e: Exception) {
                // already stopped
            }
            t.release()
        }
        track = null
    }
}