package com.offride.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.*
import java.util.concurrent.ConcurrentLinkedQueue

private const val SAMPLE_RATE = 16_000
private const val CHUNK_SAMPLES = 640
private const val CHUNK_BYTES = CHUNK_SAMPLES * 2

// Accumulate audio for this many ms before mixing and writing to AudioTrack.
// This window catches simultaneous packets from multiple riders so their
// voices overlap instead of playing back-to-back.
// 20 ms adds ≤ 20 ms latency while reliably covering normal P2P jitter.
private const val MIX_INTERVAL_MS = 20L

/**
 * Plays incoming PCM audio, mixing simultaneous streams from multiple riders
 * so voices overlap rather than play sequentially.
 *
 * [queueAudio] is thread-safe; call it from any thread/dispatcher.
 * The mixing coroutine drains the queue every [MIX_INTERVAL_MS] ms, sums all
 * pending short samples (with clipping to prevent distortion), and writes the
 * result to AudioTrack.
 */
class AudioPlayer {
    @Volatile private var track: AudioTrack? = null
    private val queue = ConcurrentLinkedQueue<ShortArray>()
    private var mixJob: Job? = null

    fun start(scope: CoroutineScope) {
        val minBuf = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
            )
            .setBufferSizeInBytes(minBuf * 4)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        track?.play()

        mixJob = scope.launch(Dispatchers.IO) {
            val mixBuf = ShortArray(CHUNK_SAMPLES)
            val outBuf = ByteArray(CHUNK_BYTES)
            while (isActive) {
                delay(MIX_INTERVAL_MS)

                // Drain all chunks accumulated in this interval
                val chunks = mutableListOf<ShortArray>()
                var next = queue.poll()
                while (next != null) {
                    chunks.add(next)
                    next = queue.poll()
                }
                if (chunks.isEmpty()) continue

                // Sum samples from every chunk; clamp to [-32768, 32767] to
                // prevent wraparound clipping when multiple voices overlap.
                mixBuf.fill(0)
                for (src in chunks) {
                    val len = minOf(src.size, CHUNK_SAMPLES)
                    for (i in 0 until len) {
                        mixBuf[i] = (mixBuf[i].toInt() + src[i].toInt())
                            .coerceIn(-32768, 32767).toShort()
                    }
                }

                // Convert ShortArray → little-endian PCM 16-bit ByteArray
                for (i in 0 until CHUNK_SAMPLES) {
                    outBuf[i * 2]     = (mixBuf[i].toInt() and 0xFF).toByte()
                    outBuf[i * 2 + 1] = (mixBuf[i].toInt() ushr 8).toByte()
                }
                track?.write(outBuf, 0, CHUNK_BYTES)
            }
        }
    }

    /** Queue a PCM chunk received from a remote rider. Thread-safe. */
    fun queueAudio(data: ByteArray, length: Int) {
        val samples = ShortArray(length / 2)
        for (i in samples.indices) {
            val lo = data[i * 2].toInt() and 0xFF
            val hi = data[i * 2 + 1].toInt()
            samples[i] = ((hi shl 8) or lo).toShort()
        }
        queue.offer(samples)
    }

    fun stop() {
        mixJob?.cancel()
        queue.clear()
        track?.stop()
        track?.release()
        track = null
    }
}
