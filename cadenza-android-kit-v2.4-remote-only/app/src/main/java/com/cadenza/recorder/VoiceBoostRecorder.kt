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
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Turbo VoiceBoost v2.2 engine tuned specifically for Realme / ColorOS Android 13-15.
 *
 * Improvements over v2.1:
 * - Drops silenceFloorRms to 0.00028f so faint attenuated speakerphone speech is NOT suppressed.
 * - Raises adaptive makeup gain up to 40x (+32 dB) with smooth soft-knee tanh limiting.
 * - Streams live raw RMS/dB signal levels back to RecordingService so the UI can show
 *   real-time signal strength and detect firmware-muted call streams honestly.
 */
class VoiceBoostRecorder(
    private val outputFile: File,
    private val audioSource: Int,
    private val maxBoostGain: Float,
    private val onLevelUpdate: (rawDb: Float, boostedDb: Float) -> Unit,
    private val onFatalError: () -> Unit
) {
    @Volatile
    private var running = false
    private var workerThread: Thread? = null

    @Volatile
    private var startedSuccessfully = false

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

            running = true
            startedSuccessfully = true

            val thread = Thread({
                runCaptureLoop(record, codec, muxer, rate)
            }, "CadenzaTurboBoost")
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

    private fun rmsToDb(rms: Float): Float {
        if (rms <= 0.0001f) return -80f
        return (20.0 * log10(rms.toDouble())).toFloat().coerceIn(-80f, 0f)
    }

    private fun runCaptureLoop(
        record: AudioRecord,
        codec: MediaCodec,
        muxer: MediaMuxer,
        sampleRate: Int
    ) {
        val frameSamples = max(256, sampleRate / 50) // 20 ms speech frames
        val pcmBuffer = ShortArray(frameSamples)
        val bufferInfo = MediaCodec.BufferInfo()

        var trackIndex = -1
        var muxerStarted = false
        var totalSamplesEncoded = 0L
        var wroteAnySample = false
        var consecutiveReadErrors = 0
        var fatalOccurred = false
        var framesSinceReport = 0

        val hpAlpha = exp(-2.0 * PI * 120.0 / sampleRate).toFloat()
        var hpPrevX = 0f
        var hpPrevY = 0f
        var clarityPrevX = 0f

        var currentGain = 3.5f
        val targetRms = 0.28f
        val minGain = 0.8f
        val maxGain = maxBoostGain.coerceIn(2.0f, 40.0f)

        // Tuned specifically so ultra-quiet Realme speakerphone audio is STILL lifted strongly
        val silenceFloorRms = 0.00028f
        val faintVoiceRms = 0.00080f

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

                // Pass 1: 120 Hz high-pass filter + crisp speech presence boost
                var rawSumSq = 0.0
                for (i in 0 until read) {
                    val x = pcmBuffer[i] / 32768f

                    val hp = hpAlpha * (hpPrevY + x - hpPrevX)
                    hpPrevX = x
                    hpPrevY = hp

                    val diff = hp - clarityPrevX
                    clarityPrevX = hp
                    val clearSample = hp + diff * 0.56f

                    pcmBuffer[i] = (clearSample * 32767f).coerceIn(-32768f, 32767f).toInt().toShort()
                    rawSumSq += (clearSample * clearSample).toDouble()
                }

                val rawRms = sqrt(rawSumSq / read.toDouble()).toFloat()

                // Pass 2: Aggressive adaptive makeup gain for faint remote voices, smooth ducking for near voice
                val desiredGain = when {
                    rawRms < silenceFloorRms -> {
                        // True dead floor: ease gently toward moderate floor so pauses between soft words don't pump
                        (currentGain * 0.96f).coerceAtLeast(1.8f)
                    }
                    rawRms < faintVoiceRms -> {
                        // Faint attenuated caller audio: lift firmly up to 85% of max boost
                        (targetRms / max(rawRms, 0.00045f)).coerceIn(minGain, maxGain * 0.85f)
                    }
                    else -> {
                        // Normal or quiet speech: balance both voices smoothly
                        (targetRms / rawRms).coerceIn(minGain, maxGain)
                    }
                }

                val coeff = if (desiredGain < currentGain) 0.45f else 0.30f
                currentGain += (desiredGain - currentGain) * coeff

                // Pass 3: Apply gain + soft-knee tanh limiter
                var boostedSumSq = 0.0
                for (i in 0 until read) {
                    val x = pcmBuffer[i] / 32768f
                    val boosted = x * currentGain
                    val limited = tanh((boosted * 1.18f).toDouble()).toFloat() * 0.95f
                    pcmBuffer[i] = (limited * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                    boostedSumSq += (limited * limited).toDouble()
                }

                framesSinceReport++
                if (framesSinceReport >= 4) {
                    framesSinceReport = 0
                    val boostedRms = sqrt(boostedSumSq / read.toDouble()).toFloat()
                    onLevelUpdate(rmsToDb(rawRms), rmsToDb(boostedRms))
                }

                val inputIndex = codec.dequeueInputBuffer(15_000L)
                if (inputIndex >= 0) {
                    val inputBuf = codec.getInputBuffer(inputIndex)
                    if (inputBuf != null) {
                        inputBuf.clear()
                        val maxShorts = inputBuf.remaining() / 2
                        val toWrite = min(read, maxShorts)
                        inputBuf.order(ByteOrder.LITTLE_ENDIAN)
                        inputBuf.asShortBuffer().put(pcmBuffer, 0, toWrite)

                        val ptsUs = (totalSamplesEncoded * 1_000_000L) / sampleRate
                        totalSamplesEncoded += toWrite
                        codec.queueInputBuffer(inputIndex, 0, toWrite * 2, ptsUs, 0)
                    }
                }

                if (drainEncoder(codec, muxer, bufferInfo, endOfStream = false, trackIndex = trackIndex, muxerStarted = muxerStarted) { newTrack, started ->
                        trackIndex = newTrack
                        muxerStarted = started
                    }
                ) {
                    wroteAnySample = true
                }
            }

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
