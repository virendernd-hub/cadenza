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
    private var recorder: MediaRecorder? = null
    private var outputFile: File? = null
    private val handler = Handler(Looper.getMainLooper())
    private var pendingRunnable: Runnable? = null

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
                scheduleStartAfterCallRouting(850L)
            }
            ACTION_REFRESH_ON_ANSWER -> {
                if (isRecording) {
                    stopRecorderInstanceOnly()
                    scheduleStartAfterCallRouting(850L)
                }
            }
            ACTION_STOP -> {
                cancelPendingStart()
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

    private fun enableSpeakerBoostIfRequested() {
        val prefs = getSharedPreferences(CallStateReceiver.PREFS_NAME, Context.MODE_PRIVATE)
        val autoSpeaker = prefs.getBoolean(CallStateReceiver.KEY_AUTO_SPEAKER, true)
        if (!autoSpeaker) return

        try {
            val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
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

            val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL)
            val targetVol = (maxVol * 0.9f).toInt().coerceAtLeast(1)
            val currentVol = audioManager.getStreamVolume(AudioManager.STREAM_VOICE_CALL)
            if (currentVol < targetVol) {
                audioManager.setStreamVolume(AudioManager.STREAM_VOICE_CALL, targetVol, 0)
            }
        } catch (_: Exception) {
            // Device policy prevented audio routing change
        }
    }

    private fun restoreAudioRouting() {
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
            CallStateReceiver.MODE_VOICE_RECOGNITION -> {
                list.add(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                list.add(MediaRecorder.AudioSource.MIC)
            }
            CallStateReceiver.MODE_MIC -> {
                list.add(MediaRecorder.AudioSource.MIC)
                list.add(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            }
            else -> {
                // VOICE_RECOGNITION & UNPROCESSED avoid aggressive echo cancellation that strips
                // out the remote caller's voice from speakerphone on Android 10-15.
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

    private fun startRecordingNow() {
        if (isRecording) return

        // Only turn on speakerphone when not using direct VOICE_CALL mode
        val prefs = getSharedPreferences(CallStateReceiver.PREFS_NAME, Context.MODE_PRIVATE)
        val mode = prefs.getString(CallStateReceiver.KEY_AUDIO_MODE, CallStateReceiver.MODE_AUTO)
        if (mode != CallStateReceiver.MODE_VOICE_CALL) {
            enableSpeakerBoostIfRequested()
        }

        val dir = File(
            getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: filesDir,
            "CadenzaRecordings"
        ).apply { mkdirs() }

        val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date())
        val target = File(dir, "call_$stamp.m4a")
        outputFile = target

        val sources = resolveAudioSources()
        var started = false
        for (source in sources) {
            if (tryStartWithSource(target, source)) {
                started = true
                lastUsedSource = sourceName(source)
                break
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

    private fun tryStartWithSource(target: File, audioSource: Int): Boolean {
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
            // Mono avoids phase cancellation when capturing loudspeaker voice
            candidate.setAudioChannels(1)
            candidate.setAudioSamplingRate(44100)
            candidate.setAudioEncodingBitRate(128000)
            candidate.setOutputFile(target.absolutePath)
            candidate.setOnErrorListener { _, _, _ ->
                handler.post {
                    if (isRecording) {
                        stopRecorderInstanceOnly()
                        scheduleStartAfterCallRouting(600L)
                    }
                }
            }
            candidate.prepare()
            candidate.start()
            recorder = candidate
            true
        } catch (_: Exception) {
            try {
                candidate.release()
            } catch (_: Exception) {
            }
            false
        }
    }

    private fun stopRecorderInstanceOnly() {
        if (!isRecording) return
        try {
            recorder?.stop()
        } catch (_: Exception) {
            val file = outputFile
            if (file != null && file.length() < 1024L) {
                file.delete()
            }
        } finally {
            try {
                recorder?.release()
            } catch (_: Exception) {
            }
            recorder = null
            isRecording = false
            outputFile = null
        }
    }

    private fun stopRecording() {
        val hadRecording = isRecording
        if (isRecording) {
            try {
                recorder?.stop()
            } catch (_: Exception) {
                val file = outputFile
                if (file != null && file.length() < 1024L) {
                    file.delete()
                }
            } finally {
                try {
                    recorder?.release()
                } catch (_: Exception) {
                }
                recorder = null
                isRecording = false
                outputFile = null
            }
            if (hadRecording) {
                Toast.makeText(this, "Call recording saved in Cadenza", Toast.LENGTH_SHORT).show()
            }
        }

        restoreAudioRouting()
        sendBroadcast(Intent(ACTION_STATE_CHANGED).setPackage(packageName))
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        cancelPendingStart()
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
