package com.offride.audio

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import kotlinx.coroutines.*
import kotlin.math.sqrt

private const val SAMPLE_RATE = 16_000
private const val CHUNK_SAMPLES = 640      // 40 ms at 16 kHz
private const val CHUNK_BYTES = CHUNK_SAMPLES * 2

// Lower threshold = more sensitive mic (transmits quieter voices).
// Raise it if wind/engine noise bleeds through while riding.
private const val VAD_THRESHOLD = 300.0

/**
 * Captures microphone audio and fires [onAudioReady] when voice is detected.
 *
 * Audio effects applied (if the device supports them):
 *   - AcousticEchoCanceler (AEC): removes speaker output from the captured
 *     signal — prevents the host hearing their own voice echoed back.
 *   - NoiseSuppressor (NS): reduces wind and engine noise.
 *   - AutomaticGainControl (AGC): keeps voice level consistent regardless
 *     of how loud the rider is speaking.
 */
class AudioCapturer(
    private val onAudioReady: (ByteArray, Int) -> Unit
) {
    private var record: AudioRecord? = null
    private var aec: AcousticEchoCanceler? = null
    private var ns: NoiseSuppressor? = null
    private var agc: AutomaticGainControl? = null
    private var job: Job? = null

    // Volatile so the write from the main thread is immediately visible
    // to the IO coroutine reading it in the capture loop.
    @Volatile private var muted = false

    fun setMuted(muted: Boolean) { this.muted = muted }

    fun start(scope: CoroutineScope) {
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBuf, CHUNK_BYTES * 4)
        )

        // Check initialisation BEFORE accessing any AudioRecord fields.
        // If the mic is in use or permission was denied, AudioRecord silently
        // creates an object in ERROR state — !! on it would throw NPE/ISE.
        if (record?.state != AudioRecord.STATE_INITIALIZED) {
            record?.release()
            record = null
            return
        }

        // Safe null-coalesce: STATE_INITIALIZED check above guarantees record is
        // non-null here, but ?: return is safer if the check ever changes.
        val sessionId = record?.audioSessionId ?: return

        // Echo cancellation — the most important effect for open-mic use.
        // Without this, the host hears their own voice bounced back from
        // the peer's speaker into the peer's mic.
        if (AcousticEchoCanceler.isAvailable()) {
            aec = AcousticEchoCanceler.create(sessionId)?.also { it.enabled = true }
        }

        // Noise suppression — helps in windy / engine-noise environments.
        if (NoiseSuppressor.isAvailable()) {
            ns = NoiseSuppressor.create(sessionId)?.also { it.enabled = true }
        }

        // Automatic gain control — keeps volume consistent.
        if (AutomaticGainControl.isAvailable()) {
            agc = AutomaticGainControl.create(sessionId)?.also { it.enabled = true }
        }

        // startRecording() throws IllegalStateException if the AudioRecord state
        // changed unexpectedly between our check and this call (rare but possible
        // if another component grabs the mic at exactly the wrong moment).
        try {
            record?.startRecording()
        } catch (e: IllegalStateException) {
            // Release all audio effects tied to this session before the record object.
            // Without this they would be orphaned — stop() won't be called since
            // start() returns early and job is never assigned.
            aec?.release(); aec = null
            ns?.release();  ns  = null
            agc?.release(); agc = null
            record?.release()
            record = null
            return
        }

        job = scope.launch(Dispatchers.IO) {
            val buffer = ByteArray(CHUNK_BYTES)
            while (isActive) {
                val read = record?.read(buffer, 0, buffer.size) ?: break
                // Any negative return value is an error (ERROR_DEAD_OBJECT,
                // ERROR_INVALID_OPERATION, ERROR, ERROR_BAD_VALUE …).
                // None are recoverable — break immediately rather than spinning
                // on errors and burning 100 % CPU.
                if (read < 0) break
                if (!muted && read > 0 && rms(buffer, read) > VAD_THRESHOLD) {
                    onAudioReady(buffer.copyOf(read), read)
                }
            }
        }
    }

    private fun rms(buffer: ByteArray, length: Int): Double {
        var sum = 0.0
        val samples = length / 2
        for (i in 0 until samples) {
            val lo = buffer[i * 2].toInt() and 0xFF
            val hi = buffer[i * 2 + 1].toInt()
            val sample = (hi shl 8) or lo
            sum += sample.toDouble() * sample.toDouble()
        }
        return sqrt(sum / samples)
    }

    fun stop() {
        job?.cancel()
        // Stop and release AudioRecord BEFORE releasing its attached effects.
        // AEC/NS/AGC are tied to the AudioRecord session — releasing them while
        // recording is still active is undefined behaviour on some devices.
        record?.stop()
        aec?.release()
        ns?.release()
        agc?.release()
        record?.release()
        record = null
    }
}
