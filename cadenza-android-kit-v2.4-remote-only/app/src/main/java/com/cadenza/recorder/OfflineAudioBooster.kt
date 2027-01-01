package com.cadenza.recorder

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Permanently boosts quiet saved recordings into loud, crystal-clear .m4a copies.
 * Runs 100% offline on-device using MediaExtractor -> MediaCodec -> VoiceBoost DSP -> MediaMuxer.
 *
 * v2.3 fixes:
 * - One-shot encoderInputDone flag prevents repeated BUFFER_FLAG_END_OF_STREAM IllegalStateException.
 * - Tracks decoder output format changes (actual channel count / sample rate) safely.
 * - Adds fast measurePeakDb() so shared ODialer calls are only boosted when actually quiet.
 */
object OfflineAudioBooster {

    enum class ChannelMode {
        BOTH,
        LEFT_ONLY,
        RIGHT_ONLY
    }

    fun getChannelCount(inputFile: File): Int {
        if (!inputFile.exists() || inputFile.length() < 512L) return 1
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(inputFile.absolutePath)
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/") && fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                    return fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                }
            }
            1
        } catch (_: Exception) {
            1
        } finally {
            try {
                extractor.release()
            } catch (_: Exception) {
            }
        }
    }

    fun measurePeakDb(inputFile: File, maxSecondsToScan: Int = 25): Float {
        if (!inputFile.exists() || inputFile.length() < 512L) return -80f
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var peakAbs = 0f

        try {
            extractor.setDataSource(inputFile.absolutePath)
            var audioTrack = -1
            var inputFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrack = i
                    inputFormat = fmt
                    break
                }
            }
            if (audioTrack < 0 || inputFormat == null) return -80f

            extractor.selectTrack(audioTrack)
            val inputMime = inputFormat.getString(MediaFormat.KEY_MIME) ?: return -80f
            decoder = MediaCodec.createDecoderByType(inputMime)
            decoder.configure(inputFormat, null, null, 0)
            decoder.start()

            val info = MediaCodec.BufferInfo()
            val maxPtsUs = maxSecondsToScan * 1_000_000L
            var inputDone = false
            var outputDone = false
            var iterations = 0

            while (!outputDone && iterations < 1200) {
                iterations++
                if (!inputDone) {
                    val inIdx = decoder.dequeueInputBuffer(8_000L)
                    if (inIdx >= 0) {
                        val inBuf = decoder.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            val read = extractor.readSampleData(inBuf, 0)
                            val sampleTime = extractor.sampleTime
                            if (read < 0 || sampleTime > maxPtsUs) {
                                decoder.queueInputBuffer(
                                    inIdx,
                                    0,
                                    0,
                                    0L,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                )
                                inputDone = true
                            } else {
                                decoder.queueInputBuffer(
                                    inIdx,
                                    0,
                                    read,
                                    sampleTime.coerceAtLeast(0L),
                                    0
                                )
                                extractor.advance()
                            }
                        }
                    }
                }

                val outIdx = decoder.dequeueOutputBuffer(info, 8_000L)
                if (outIdx >= 0) {
                    val outBuf = decoder.getOutputBuffer(outIdx)
                    if (outBuf != null && info.size > 0) {
                        outBuf.position(info.offset)
                        outBuf.limit(info.offset + info.size)
                        outBuf.order(ByteOrder.LITTLE_ENDIAN)
                        val sb = outBuf.asShortBuffer()
                        while (sb.hasRemaining()) {
                            val v = abs(sb.get() / 32768f)
                            if (v > peakAbs) peakAbs = v
                        }
                    }
                    val isEos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    decoder.releaseOutputBuffer(outIdx, false)
                    if (isEos) outputDone = true
                }
            }
        } catch (_: Exception) {
            return -80f
        } finally {
            try {
                extractor.release()
            } catch (_: Exception) {
            }
            try {
                decoder?.stop()
            } catch (_: Exception) {
            }
            try {
                decoder?.release()
            } catch (_: Exception) {
            }
        }

        return if (peakAbs <= 0.0001f) -80f else (20.0 * log10(peakAbs.toDouble())).toFloat().coerceIn(-80f, 0f)
    }

    fun boostFileToNewCopy(
        inputFile: File,
        outputDir: File,
        maxGain: Float = 32.0f,
        channelMode: ChannelMode = ChannelMode.BOTH
    ): File? {
        if (!inputFile.exists() || inputFile.length() < 512L) return null

        val modeSuffix = when (channelMode) {
            ChannelMode.LEFT_ONLY -> "_callerL"
            ChannelMode.RIGHT_ONLY -> "_callerR"
            ChannelMode.BOTH -> "_boosted"
        }
        val stem = inputFile.nameWithoutExtension
            .removeSuffix("_boosted")
            .removeSuffix("_callerL")
            .removeSuffix("_callerR")
            .take(46)
        var outFile = File(outputDir, "${stem}${modeSuffix}.m4a")
        var idx = 2
        while (outFile.exists() && idx < 99) {
            outFile = File(outputDir, "${stem}${modeSuffix}_$idx.m4a")
            idx++
        }

        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var wroteAnySample = false

        try {
            extractor.setDataSource(inputFile.absolutePath)
            var audioTrack = -1
            var inputFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrack = i
                    inputFormat = fmt
                    break
                }
            }
            if (audioTrack < 0 || inputFormat == null) return null

            extractor.selectTrack(audioTrack)
            val inputMime = inputFormat.getString(MediaFormat.KEY_MIME) ?: return null
            val sampleRate = if (inputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceIn(8000, 48000)
            } else {
                44100
            }
            var channels = if (inputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            } else {
                1
            }

            decoder = MediaCodec.createDecoderByType(inputMime)
            decoder.configure(inputFormat, null, null, 0)
            decoder.start()

            val encFormat = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC,
                sampleRate,
                1
            ).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, if (sampleRate >= 32000) 128000 else 64000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 32768)
            }
            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            encoder.configure(encFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()

            muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            val decInfo = MediaCodec.BufferInfo()
            val encInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var decoderDone = false
            var encoderInputDone = false
            var encoderDone = false
            var muxerTrack = -1
            var totalSamplesEncoded = 0L

            // Adaptive DSP state (matches Turbo VoiceBoost v2.3)
            val hpAlpha = exp(-2.0 * PI * 120.0 / sampleRate).toFloat()
            var hpPrevX = 0f
            var hpPrevY = 0f
            var clarityPrevX = 0f
            var currentGain = 3.2f
            val targetRms = 0.28f
            val clampedMaxGain = maxGain.coerceIn(4.0f, 40.0f)

            var pending = ShortArray(16384)
            var pendingRead = 0
            var pendingWrite = 0

            fun ensureCapacity(extra: Int) {
                val available = pendingWrite - pendingRead
                if (pendingWrite + extra <= pending.size) return
                if (available + extra <= pending.size) {
                    System.arraycopy(pending, pendingRead, pending, 0, available)
                    pendingRead = 0
                    pendingWrite = available
                } else {
                    val newSize = max(pending.size * 2, available + extra)
                    val grown = ShortArray(newSize)
                    System.arraycopy(pending, pendingRead, grown, 0, available)
                    pending = grown
                    pendingRead = 0
                    pendingWrite = available
                }
            }

            while (!encoderDone) {
                // 1. Feed compressed file bytes to decoder
                if (!inputDone) {
                    val inIdx = decoder.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val inBuf = decoder.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            val readBytes = extractor.readSampleData(inBuf, 0)
                            if (readBytes < 0) {
                                decoder.queueInputBuffer(
                                    inIdx,
                                    0,
                                    0,
                                    0L,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                )
                                inputDone = true
                            } else {
                                decoder.queueInputBuffer(
                                    inIdx,
                                    0,
                                    readBytes,
                                    extractor.sampleTime.coerceAtLeast(0L),
                                    0
                                )
                                extractor.advance()
                            }
                        }
                    }
                }

                // 2. Drain decoded PCM -> downmix to mono -> Turbo VoiceBoost DSP
                if (!decoderDone) {
                    val outIdx = decoder.dequeueOutputBuffer(decInfo, 10_000L)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val outFmt = decoder.outputFormat
                            if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                channels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                            }
                        }
                        outIdx >= 0 -> {
                            val outBuf = decoder.getOutputBuffer(outIdx)
                            if (outBuf != null && decInfo.size > 0) {
                                outBuf.position(decInfo.offset)
                                outBuf.limit(decInfo.offset + decInfo.size)
                                outBuf.order(ByteOrder.LITTLE_ENDIAN)
                                val shortBuf = outBuf.asShortBuffer()
                                val totalShorts = shortBuf.remaining()
                                val frameCount = totalShorts / channels
                                if (frameCount > 0) {
                                    val mono = FloatArray(frameCount)
                                    var sumSq = 0.0
                                    for (f in 0 until frameCount) {
                                        var x = 0f
                                        if (channels >= 2 && channelMode != ChannelMode.BOTH) {
                                            val left = shortBuf.get() / 32768f
                                            val right = shortBuf.get() / 32768f
                                            for (c in 2 until channels) {
                                                shortBuf.get()
                                            }
                                            x = if (channelMode == ChannelMode.LEFT_ONLY) left else right
                                        } else {
                                            var acc = 0f
                                            for (c in 0 until channels) {
                                                acc += shortBuf.get() / 32768f
                                            }
                                            x = acc / channels
                                        }
                                        val hp = hpAlpha * (hpPrevY + x - hpPrevX)
                                        hpPrevX = x
                                        hpPrevY = hp
                                        val diff = hp - clarityPrevX
                                        clarityPrevX = hp
                                        val clearSample = hp + diff * 0.56f
                                        mono[f] = clearSample
                                        sumSq += (clearSample * clearSample).toDouble()
                                    }

                                    val rms = sqrt(sumSq / frameCount.toDouble()).toFloat()
                                    val desiredGain = when {
                                        rms < 0.00025f -> (currentGain * 0.96f).coerceAtLeast(1.8f)
                                        rms < 0.00080f -> (targetRms / max(rms, 0.00045f)).coerceIn(1.0f, clampedMaxGain * 0.85f)
                                        else -> (targetRms / rms).coerceIn(0.85f, clampedMaxGain)
                                    }
                                    val coeff = if (desiredGain < currentGain) 0.45f else 0.30f
                                    currentGain += (desiredGain - currentGain) * coeff

                                    ensureCapacity(frameCount)
                                    for (f in 0 until frameCount) {
                                        val boosted = mono[f] * currentGain
                                        val limited = tanh((boosted * 1.18f).toDouble()).toFloat() * 0.95f
                                        pending[pendingWrite++] = (limited * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                                    }
                                }
                            }
                            val isEos = (decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                            decoder.releaseOutputBuffer(outIdx, false)
                            if (isEos) decoderDone = true
                        }
                    }
                }

                // 3. Feed boosted PCM chunks to AAC encoder (send EOS strictly ONCE)
                val pendingCount = pendingWrite - pendingRead
                if (!encoderInputDone && (pendingCount > 0 || decoderDone)) {
                    val encInIdx = encoder.dequeueInputBuffer(10_000L)
                    if (encInIdx >= 0) {
                        val encInBuf = encoder.getInputBuffer(encInIdx)
                        if (encInBuf != null) {
                            encInBuf.clear()
                            if (pendingCount == 0 && decoderDone) {
                                val ptsUs = (totalSamplesEncoded * 1_000_000L) / sampleRate
                                encoder.queueInputBuffer(
                                    encInIdx,
                                    0,
                                    0,
                                    ptsUs,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                )
                                encoderInputDone = true
                            } else {
                                val maxShorts = encInBuf.remaining() / 2
                                val count = min(pendingCount, maxShorts)
                                encInBuf.order(ByteOrder.LITTLE_ENDIAN)
                                encInBuf.asShortBuffer().put(pending, pendingRead, count)
                                pendingRead += count
                                if (pendingRead == pendingWrite) {
                                    pendingRead = 0
                                    pendingWrite = 0
                                }
                                val ptsUs = (totalSamplesEncoded * 1_000_000L) / sampleRate
                                totalSamplesEncoded += count
                                encoder.queueInputBuffer(encInIdx, 0, count * 2, ptsUs, 0)
                            }
                        }
                    }
                }

                // 4. Drain encoded AAC into MP4 muxer
                val encOutIdx = encoder.dequeueOutputBuffer(encInfo, 10_000L)
                when {
                    encOutIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!muxerStarted) {
                            muxerTrack = muxer.addTrack(encoder.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                    }
                    encOutIdx >= 0 -> {
                        val encOutBuf = encoder.getOutputBuffer(encOutIdx)
                        val isConfig = (encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                        if (!isConfig && encOutBuf != null && encInfo.size > 0 && muxerStarted) {
                            encOutBuf.position(encInfo.offset)
                            encOutBuf.limit(encInfo.offset + encInfo.size)
                            muxer.writeSampleData(muxerTrack, encOutBuf, encInfo)
                            wroteAnySample = true
                        }
                        val isEos = (encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        encoder.releaseOutputBuffer(encOutIdx, false)
                        if (isEos) encoderDone = true
                    }
                }
            }

            return if (wroteAnySample && outFile.exists() && outFile.length() > 1024L) outFile else {
                outFile.delete()
                null
            }
        } catch (_: Exception) {
            outFile.delete()
            return null
        } finally {
            try {
                extractor.release()
            } catch (_: Exception) {
            }
            try {
                decoder?.stop()
            } catch (_: Exception) {
            }
            try {
                decoder?.release()
            } catch (_: Exception) {
            }
            try {
                encoder?.stop()
            } catch (_: Exception) {
            }
            try {
                encoder?.release()
            } catch (_: Exception) {
            }
            try {
                if (muxerStarted && wroteAnySample) muxer?.stop()
            } catch (_: Exception) {
            }
            try {
                muxer?.release()
            } catch (_: Exception) {
            }
        }
    }
}
