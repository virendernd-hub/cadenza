package com.cadenza.recorder

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaRecorder
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class RecordingService : Service() {
    private var voiceBoostRecorder: VoiceBoostRecorder? = null
    private var fallbackRecorder: MediaRecorder? = null
    private var outputFile: File? = null
    private val handler = Handler(Looper.getMainLooper())
    private var pendingRunnable: Runnable? = null
    private val speakerReassertRunnables = mutableListOf<Runnable>()

    private var adjustedSpeaker = false
    private var previousSpeakerState = false
    private var previousVoiceVolume: Int? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                promoteToForeground()
                startRecordingNow()
            }
            ACTION_START_DELAYED -> {
                promoteToForeground()
                scheduleStartAfterCallRouting(800L)
            }
            ACTION_REFRESH_ON_ANSWER -> {
                if (isRecording) {
                    stopEnginesOnly()
                    scheduleStartAfterCallRouting(850L)
                }
            }
            ACTION_STOP -> {
                cancelPendingWork()
                stopRecording()
            }
        }
        return START_NOT_STICKY
    }

    private fun promoteToForeground() {
        NotificationHelper.cancelPrompt(this)
        val notification = NotificationHelper.buildActiveRecordingNotification(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NotificationHelper.ID_RECORDING,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NotificationHelper.ID_RECORDING, notification)
        }
    }

    private fun scheduleStartAfterCallRouting(delayMs: Long) {
        cancelPendingStart()
        isPendingStart = true
        val runnable = Runnable {
            isPendingStart = false
            pendingRunnable = null
            startRecordingNow()
        }
        pendingRunnable = runnable
        handler.postDelayed(runnable, delayMs)
    }

    private fun cancelPendingStart() {
        pendingRunnable?.let { handler.removeCallbacks(it) }
        pendingRunnable = null
        isPendingStart = false
    }

    private fun cancelSpeakerReasserts() {
        speakerReassertRunnables.forEach { handler.removeCallbacks(it) }
        speakerReassertRunnables.clear()
    }

    private fun cancelPendingWork() {
        cancelPendingStart()
        cancelSpeakerReasserts()
    }

    private fun isBluetoothHeadsetActive(audioManager: AudioManager): Boolean {
        return try {
            val devices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            devices.any {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun enableSpeakerMaxVolumeOnce() {
        val prefs = getSharedPreferences(CallStateReceiver.PREFS_NAME, Context.MODE_PRIVATE)
        val autoSpeaker = prefs.getBoolean(CallStateReceiver.KEY_AUTO_SPEAKER, true)
        if (!autoSpeaker) return

        try {
            val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (isBluetoothHeadsetActive(audioManager)) return

            if (!adjustedSpeaker) {
                previousVoiceVolume = audioManager.getStreamVolume(AudioManager.STREAM_VOICE_CALL)
                @Suppress("DEPRECATION")
                previousSpeakerState = audioManager.isSpeakerphoneOn
                adjustedSpeaker = true
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val speaker = audioManager.availableCommunicationDevices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                }
                if (speaker != null) {
                    audioManager.setCommunicationDevice(speaker)
                } else {
                    @Suppress("DEPRECATION")
                    audioManager.isSpeakerphoneOn = true
                }
            } else {
                @Suppress("DEPRECATION")
                audioManager.isSpeakerphoneOn = true
            }

            // Set call speaker volume to 100% max so remote caller voice reaches the mic clearly
            val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL)
            audioManager.setStreamVolume(AudioManager.STREAM_VOICE_CALL, maxVol, 0)
        } catch (_: Exception) {
        }
    }

    private fun enableSpeakerWithReasserts() {
        cancelSpeakerReasserts()
        enableSpeakerMaxVolumeOnce()

        // Android dialers often reset speakerphone back to earpiece ~1 second after OFFHOOK.
        // Re-assert gently twice so the remote caller stays clear and loud.
        listOf(900L, 2000L).forEach { delay ->
            val r = Runnable {
                if (isRecording) {
                    enableSpeakerMaxVolumeOnce()
                }
            }
            speakerReassertRunnables.add(r)
            handler.postDelayed(r, delay)
        }
    }

    private fun restoreAudioRouting() {
        cancelSpeakerReasserts()
        if (!adjustedSpeaker) return
        try {
            val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                audioManager.clearCommunicationDevice()
            } else {
                @Suppress("DEPRECATION")
                audioManager.isSpeakerphoneOn = previousSpeakerState
            }
            previousVoiceVolume?.let { prev ->
                audioManager.setStreamVolume(AudioManager.STREAM_VOICE_CALL, prev, 0)
            }
        } catch (_: Exception) {
        } finally {
            adjustedSpeaker = false
            previousVoiceVolume = null
        }
    }

    private fun resolveAudioSources(): List<Int> {
        val prefs = getSharedPreferences(CallStateReceiver.PREFS_NAME, Context.MODE_PRIVATE)
        val mode = prefs.getString(CallStateReceiver.KEY_AUDIO_MODE, CallStateReceiver.MODE_AUTO)
            ?: CallStateReceiver.MODE_AUTO

        val list = mutableListOf<Int>()
        when (mode) {
            CallStateReceiver.MODE_VOICE_CALL -> {
                list.add(MediaRecorder.AudioSource.VOICE_CALL)
                list.add(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                list.add(MediaRecorder.AudioSource.MIC)
            }
            CallStateReceiver.MODE_UNPROCESSED -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    list.add(MediaRecorder.AudioSource.UNPROCESSED)
                }
                list.add(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                list.add(MediaRecorder.AudioSource.MIC)
            }
            CallStateReceiver.MODE_VOICE_RECOGNITION -> {
                list.add(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                list.add(MediaRecorder.AudioSource.MIC)
            }
            CallStateReceiver.MODE_MIC -> {
                list.add(MediaRecorder.AudioSource.MIC)
                list.add(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            }
            else -> {
                // VOICE_RECOGNITION & UNPROCESSED are tuned for clear far-field voice capture
                // without aggressive near-field noise gating that buries the other caller.
                list.add(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    list.add(MediaRecorder.AudioSource.UNPROCESSED)
                }
                list.add(MediaRecorder.AudioSource.MIC)
                list.add(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
            }
        }
        return list
    }

    private fun resolveMaxBoostGain(): Float {
        val prefs = getSharedPreferences(CallStateReceiver.PREFS_NAME, Context.MODE_PRIVATE)
        return when (prefs.getString(CallStateReceiver.KEY_BOOST_LEVEL, CallStateReceiver.BOOST_MAX)) {
            CallStateReceiver.BOOST_NORMAL -> 4.0f   // +12 dB
            CallStateReceiver.BOOST_HIGH -> 10.0f    // +20 dB
            else -> 20.0f                            // +26 dB (clear & loud for normal voice)
        }
    }

    private fun startRecordingNow() {
        if (isRecording) return

        val prefs = getSharedPreferences(CallStateReceiver.PREFS_NAME, Context.MODE_PRIVATE)
        val mode = prefs.getString(CallStateReceiver.KEY_AUDIO_MODE, CallStateReceiver.MODE_AUTO)
        if (mode != CallStateReceiver.MODE_VOICE_CALL) {
            enableSpeakerWithReasserts()
        }

        val dir = File(
            getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: filesDir,
            "CadenzaRecordings"
        ).apply { mkdirs() }

        val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date())
        val target = File(dir, "call_$stamp.m4a")
        outputFile = target

        val sources = resolveAudioSources()
        val maxBoost = resolveMaxBoostGain()
        var started = false

        // Primary engine: AudioRecord + real-time VoiceBoost DSP + AAC encoder
        for (source in sources) {
            val boostEngine = VoiceBoostRecorder(
                outputFile = target,
                audioSource = source,
                maxBoostGain = maxBoost,
                onFatalError = {
                    handler.post {
                        if (isRecording) {
                            stopEnginesOnly()
                            scheduleStartAfterCallRouting(600L)
                        }
                    }
                }
            )
            if (boostEngine.start()) {
                voiceBoostRecorder = boostEngine
                lastUsedSource = "${sourceName(source)} + Boost"
                started = true
                break
            }
        }

        // Secondary fallback: MediaRecorder if AudioRecord/MediaCodec fails on an unusual device
        if (!started) {
            for (source in sources) {
                if (tryStartFallbackMediaRecorder(target, source)) {
                    lastUsedSource = sourceName(source)
                    started = true
                    break
                }
            }
        }

        if (started) {
            isRecording = true
            sendBroadcast(Intent(ACTION_STATE_CHANGED).setPackage(packageName))
            Toast.makeText(this, "Recording started ($lastUsedSource)", Toast.LENGTH_SHORT).show()
        } else {
            restoreAudioRouting()
            target.delete()
            outputFile = null
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            Toast.makeText(this, "Unable to access microphone during call", Toast.LENGTH_LONG).show()
        }
    }

    private fun tryStartFallbackMediaRecorder(target: File, audioSource: Int): Boolean {
        val candidate = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(this)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }
        return try {
            candidate.setAudioSource(audioSource)
            candidate.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            candidate.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            candidate.setAudioChannels(1)
            candidate.setAudioSamplingRate(44100)
            candidate.setAudioEncodingBitRate(128000)
            candidate.setOutputFile(target.absolutePath)
            candidate.setOnErrorListener { _, _, _ ->
                handler.post {
                    if (isRecording) {
                        stopEnginesOnly()
                        scheduleStartAfterCallRouting(600L)
                    }
                }
            }
            candidate.prepare()
            candidate.start()
            fallbackRecorder = candidate
            true
        } catch (_: Exception) {
            try {
                candidate.release()
            } catch (_: Exception) {
            }
            false
        }
    }

    private fun sourceName(source: Int): String {
        return when (source) {
            MediaRecorder.AudioSource.VOICE_CALL -> "Direct Line"
            MediaRecorder.AudioSource.VOICE_RECOGNITION -> "Voice Rec"
            MediaRecorder.AudioSource.UNPROCESSED -> "Unprocessed"
            MediaRecorder.AudioSource.MIC -> "Raw Mic"
            MediaRecorder.AudioSource.VOICE_COMMUNICATION -> "VoIP"
            else -> "Audio"
        }
    }

    private fun stopEnginesOnly() {
        voiceBoostRecorder?.stopAndJoin()
        voiceBoostRecorder = null

        fallbackRecorder?.let { rec ->
            try {
                rec.stop()
            } catch (_: Exception) {
                val file = outputFile
                if (file != null && file.length() < 1024L) {
                    file.delete()
                }
            } finally {
                try {
                    rec.release()
                } catch (_: Exception) {
                }
            }
        }
        fallbackRecorder = null
        isRecording = false
        outputFile = null
    }

    private fun stopRecording() {
        val hadRecording = isRecording
        stopEnginesOnly()
        if (hadRecording) {
            Toast.makeText(this, "Call recording saved in Cadenza", Toast.LENGTH_SHORT).show()
        }
        restoreAudioRouting()
        sendBroadcast(Intent(ACTION_STATE_CHANGED).setPackage(packageName))
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        cancelPendingWork()
        if (isRecording) {
            stopRecording()
        } else {
            restoreAudioRouting()
        }
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.cadenza.recorder.ACTION_START_RECORDING"
        const val ACTION_START_DELAYED = "com.cadenza.recorder.ACTION_START_DELAYED"
        const val ACTION_REFRESH_ON_ANSWER = "com.cadenza.recorder.ACTION_REFRESH_ON_ANSWER"
        const val ACTION_STOP = "com.cadenza.recorder.ACTION_STOP_RECORDING"
        const val ACTION_STATE_CHANGED = "com.cadenza.recorder.ACTION_STATE_CHANGED"

        @Volatile
        var isRecording: Boolean = false
            private set

        @Volatile
        var isPendingStart: Boolean = false
            private set

        @Volatile
        var lastUsedSource: String = ""
            private set
    }
}
