package com.cadenza.recorder

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import java.io.File
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Real-time two-way call voice recorder with custom DSP leveling.
 *
 * Why this solves quiet remote caller voice:
 * 1) Disables hardware AcousticEchoCanceler (AEC), which normally erases the other
 *    person's voice coming out of the speakerphone.
 * 2) Runs a real-time high-pass filter, speech clarity emphasis, adaptive AGC
 *    (up to +26 dB boost on quiet remote speech while ducking your close mic voice),
 *    and a soft tanh limiter so neither side clips or gets distorted.
 * 3) Encodes clean AAC-LC mono directly into an .m4a file with exact timestamps.
 */
class VoiceBoostRecorder(
    private val outputFile: File,
    private val audioSource: Int,
    private val maxBoostGain: Float,
    private val onFatalError: () -> Unit
) {
    @Volatile
    private var running = false
    private var workerThread: Thread? = null

    @Volatile
    private var startedSuccessfully = false

    @Volatile
    private var activeSampleRate = 44100

    private var aec: AcousticEchoCanceler? = null
    private var ns: NoiseSuppressor? = null
    private var agc: AutomaticGainControl? = null

    fun start(): Boolean {
        val sampleRates = intArrayOf(44100, 16000)
        for (rate in sampleRates) {
            val minBuf = AudioRecord.getMinBufferSize(
                rate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuf <= 0) continue

            val record = createAudioRecord(audioSource, rate, max(minBuf * 2, rate / 5 * 2))
                ?: continue

            val codec = createAacEncoder(rate)
            if (codec == null) {
                try {
                    record.release()
                } catch (_: Exception) {
                }
                continue
            }

            val muxer = try {
                MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            } catch (_: Exception) {
                try {
                    codec.release()
                } catch (_: Exception) {
                }
                try {
                    record.release()
                } catch (_: Exception) {
                }
                return false
            }

            // Disable built-in call echo cancellation / noise suppression that strips the other caller
            disableSystemAudioEffects(record.audioSessionId)

            try {
                codec.start()
                record.startRecording()
            } catch (_: Exception) {
                releaseEffects()
                try {
                    codec.release()
                } catch (_: Exception) {
                }
                try {
                    record.release()
                } catch (_: Exception) {
                }
                try {
                    muxer.release()
                } catch (_: Exception) {
                }
                continue
            }

            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                releaseEffects()
                try {
                    codec.stop()
                } catch (_: Exception) {
                }
                try {
                    codec.release()
                } catch (_: Exception) {
                }
                try {
                    record.release()
                } catch (_: Exception) {
                }
                try {
                    muxer.release()
                } catch (_: Exception) {
                }
                continue
            }

            activeSampleRate = rate
            running = true
            startedSuccessfully = true

            val thread = Thread({
                runCaptureLoop(record, codec, muxer, rate)
            }, "CadenzaVoiceBoost")
            workerThread = thread
            thread.start()
            return true
        }
        return false
    }

    fun stopAndJoin() {
        running = false
        try {
            workerThread?.join(1500L)
        } catch (_: InterruptedException) {
        }
        workerThread = null
        startedSuccessfully = false
    }

    fun isActive(): Boolean = running && startedSuccessfully

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(source: Int, sampleRate: Int, bufferBytes: Int): AudioRecord? {
        return try {
            val ar = AudioRecord(
                source,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferBytes
            )
            if (ar.state == AudioRecord.STATE_INITIALIZED) {
                ar
            } else {
                ar.release()
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun createAacEncoder(sampleRate: Int): MediaCodec? {
        return try {
            val bitRate = if (sampleRate >= 44100) 128000 else 64000
            val format = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC,
                sampleRate,
                1
            ).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            }
            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec
        } catch (_: Exception) {
            null
        }
    }

    private fun disableSystemAudioEffects(sessionId: Int) {
        try {
            if (AcousticEchoCanceler.isAvailable()) {
                aec = AcousticEchoCanceler.create(sessionId)?.apply {
                    enabled = false
                }
            }
        } catch (_: Exception) {
        }
        try {
            if (NoiseSuppressor.isAvailable()) {
                ns = NoiseSuppressor.create(sessionId)?.apply {
                    enabled = false
                }
            }
        } catch (_: Exception) {
        }
        try {
            if (AutomaticGainControl.isAvailable()) {
                agc = AutomaticGainControl.create(sessionId)?.apply {
                    enabled = false
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseEffects() {
        try {
            aec?.release()
        } catch (_: Exception) {
        }
        try {
            ns?.release()
        } catch (_: Exception) {
        }
        try {
            agc?.release()
        } catch (_: Exception) {
        }
        aec = null
        ns = null
        agc = null
    }

    private fun runCaptureLoop(
        record: AudioRecord,
        codec: MediaCodec,
        muxer: MediaMuxer,
        sampleRate: Int
    ) {
        // 20 ms speech frames for fast, natural adaptive voice leveling
        val frameSamples = max(256, sampleRate / 50)
        val pcmBuffer = ShortArray(frameSamples)
        val bufferInfo = MediaCodec.BufferInfo()

        var trackIndex = -1
        var muxerStarted = false
        var totalSamplesEncoded = 0L
        var wroteAnySample = false
        var consecutiveReadErrors = 0
        var fatalOccurred = false

        // DSP state: high-pass filter (~110 Hz), gentle clarity emphasis, adaptive AGC
        val hpAlpha = exp(-2.0 * PI * 110.0 / sampleRate).toFloat()
        var hpPrevX = 0f
        var hpPrevY = 0f
        var clarityPrevX = 0f

        var currentGain = 2.0f
        val targetRms = 0.25f
        val minGain = 0.85f
        val maxGain = maxBoostGain.coerceIn(2.0f, 22.0f)

        // Thresholds tuned so normal/quiet remote speakerphone speech gets lifted cleanly
        val silenceFloorRms = 0.0014f
        val speechActiveRms = 0.0026f

        try {
            while (running) {
                val read = record.read(pcmBuffer, 0, pcmBuffer.size, AudioRecord.READ_BLOCKING)
                if (read <= 0) {
                    consecutiveReadErrors++
                    if (consecutiveReadErrors > 40) {
                        fatalOccurred = true
                        break
                    }
                    continue
                }
                consecutiveReadErrors = 0

                // Pass 1: high-pass filter (remove rumble/wind) + gentle treble presence boost
                var sumSq = 0.0
                for (i in 0 until read) {
                    val x = pcmBuffer[i] / 32768f

                    // 1-pole high-pass (~110 Hz)
                    val hp = hpAlpha * (hpPrevY + x - hpPrevX)
                    hpPrevX = x
                    hpPrevY = hp

                    // Mild presence shelf (lifts crisp speech consonants from speaker/earpiece)
                    val diff = hp - clarityPrevX
                    clarityPrevX = hp
                    val clearSample = hp + diff * 0.48f

                    val clampedInt = (clearSample * 32767f).coerceIn(-32768f, 32767f)
                    pcmBuffer[i] = clampedInt.toInt().toShort()

                    val norm = clearSample
                    sumSq += (norm * norm).toDouble()
                }

                // Pass 2: smooth adaptive gain controller (lifts quiet remote voice, ducks loud near voice)
                val rms = sqrt(sumSq / read.toDouble()).toFloat()
                val desiredGain = when {
                    rms < silenceFloorRms -> {
                        // Dead silence: keep gentle idle gain so hiss stays low
                        min(currentGain, 2.0f)
                    }
                    rms < speechActiveRms -> {
                        // Soft tail / very quiet distant voice: moderate boost
                        (targetRms / max(rms, 0.006f)).coerceIn(minGain, maxGain * 0.72f)
                    }
                    else -> {
                        // Active speech: lift quiet remote caller strongly; duck loud near caller cleanly
                        (targetRms / rms).coerceIn(minGain, maxGain)
                    }
                }

                // Fast ducking when you talk loudly (prevents clipping); quick rise when remote caller starts
                val coeff = if (desiredGain < currentGain) 0.42f else 0.22f
                currentGain += (desiredGain - currentGain) * coeff

                // Pass 3: apply smoothed gain + soft tanh limiter for crystal-clear loud audio
                var sampleGain = currentGain
                val stepGain = if (read > 0) (desiredGain - currentGain) * 0.08f / read else 0f
                for (i in 0 until read) {
                    val x = pcmBuffer[i] / 32768f
                    val boosted = x * sampleGain
                    // Soft-knee saturation prevents harsh clipping while preserving loud speech energy
                    val limited = tanh((boosted * 1.12f).toDouble()).toFloat() * 0.94f
                    pcmBuffer[i] = (limited * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                    sampleGain += stepGain
                }

                // Feed PCM into MediaCodec AAC encoder
                val inputIndex = codec.dequeueInputBuffer(15_000L)
                if (inputIndex >= 0) {
                    val inputBuf = codec.getInputBuffer(inputIndex)
                    if (inputBuf != null) {
                        inputBuf.clear()
                        val maxShorts = inputBuf.remaining() / 2
                        val toWrite = min(read, maxShorts)
                        inputBuf.order(ByteOrder.LITTLE_ENDIAN)
                        val shortView = inputBuf.asShortBuffer()
                        shortView.put(pcmBuffer, 0, toWrite)

                        val ptsUs = (totalSamplesEncoded * 1_000_000L) / sampleRate
                        totalSamplesEncoded += toWrite
                        codec.queueInputBuffer(inputIndex, 0, toWrite * 2, ptsUs, 0)
                    }
                }

                // Drain encoded AAC packets into MP4 muxer
                var drained = drainEncoder(codec, muxer, bufferInfo, endOfStream = false, trackIndex = trackIndex, muxerStarted = muxerStarted) { newTrack, started ->
                    trackIndex = newTrack
                    muxerStarted = started
                }
                if (drained) {
                    wroteAnySample = true
                }
            }

            // Signal end of stream and flush remaining encoded audio
            val eosIndex = codec.dequeueInputBuffer(15_000L)
            if (eosIndex >= 0) {
                val ptsUs = (totalSamplesEncoded * 1_000_000L) / sampleRate
                codec.queueInputBuffer(
                    eosIndex,
                    0,
                    0,
                    ptsUs,
                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                )
            }
            if (drainEncoder(codec, muxer, bufferInfo, endOfStream = true, trackIndex = trackIndex, muxerStarted = muxerStarted) { newTrack, started ->
                    trackIndex = newTrack
                    muxerStarted = started
                }
            ) {
                wroteAnySample = true
            }
        } catch (_: Exception) {
            fatalOccurred = true
        } finally {
            running = false
            releaseEffects()
            try {
                record.stop()
            } catch (_: Exception) {
            }
            try {
                record.release()
            } catch (_: Exception) {
            }
            try {
                codec.stop()
            } catch (_: Exception) {
            }
            try {
                codec.release()
            } catch (_: Exception) {
            }
            try {
                if (muxerStarted && wroteAnySample) {
                    muxer.stop()
                }
            } catch (_: Exception) {
            }
            try {
                muxer.release()
            } catch (_: Exception) {
            }
            if (!wroteAnySample || outputFile.length() < 1024L) {
                outputFile.delete()
            }
            if (fatalOccurred) {
                onFatalError()
            }
        }
    }

    private fun drainEncoder(
        codec: MediaCodec,
        muxer: MediaMuxer,
        bufferInfo: MediaCodec.BufferInfo,
        endOfStream: Boolean,
        trackIndex: Int,
        muxerStarted: Boolean,
        onMuxerUpdate: (trackIndex: Int, started: Boolean) -> Unit
    ): Boolean {
        var localTrack = trackIndex
        var localStarted = muxerStarted
        var wroteSample = false
        val deadlineMs = System.currentTimeMillis() + if (endOfStream) 700L else 50L

        while (true) {
            val outIndex = codec.dequeueOutputBuffer(bufferInfo, if (endOfStream) 15_000L else 0L)
            when {
                outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!endOfStream || System.currentTimeMillis() > deadlineMs) {
                        break
                    }
                }
                outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    if (!localStarted) {
                        localTrack = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        localStarted = true
                        onMuxerUpdate(localTrack, true)
                    }
                }
                outIndex >= 0 -> {
                    val outBuf = codec.getOutputBuffer(outIndex)
                    val isConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                    if (!isConfig && outBuf != null && bufferInfo.size > 0 && localStarted) {
                        outBuf.position(bufferInfo.offset)
                        outBuf.limit(bufferInfo.offset + bufferInfo.size)
                        muxer.writeSampleData(localTrack, outBuf, bufferInfo)
                        wroteSample = true
                    }
                    codec.releaseOutputBuffer(outIndex, false)
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        break
                    }
                }
                else -> break
            }
        }
        return wroteSample
    }
}
