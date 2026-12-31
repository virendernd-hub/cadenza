package com.cadenza.recorder

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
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
                    // Answering a call switches audio routing to MODE_IN_CALL and can cut off an existing recorder.
                    // Cleanly finish the pre-call segment and start a fresh call recording once routing settles.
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

    private fun startRecordingNow() {
        if (isRecording) return

        val dir = File(
            getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: filesDir,
            "CadenzaRecordings"
        ).apply { mkdirs() }

        val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date())
        val target = File(dir, "call_$stamp.m4a")
        outputFile = target

        val started = tryStartWithSource(target, MediaRecorder.AudioSource.VOICE_RECOGNITION) ||
            tryStartWithSource(target, MediaRecorder.AudioSource.VOICE_COMMUNICATION) ||
            tryStartWithSource(target, MediaRecorder.AudioSource.MIC)

        if (started) {
            isRecording = true
            sendBroadcast(Intent(ACTION_STATE_CHANGED).setPackage(packageName))
            Toast.makeText(this, "Cadenza recording started", Toast.LENGTH_SHORT).show()
        } else {
            target.delete()
            outputFile = null
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            Toast.makeText(this, "Unable to access microphone during call", Toast.LENGTH_LONG).show()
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
            candidate.setAudioSamplingRate(44100)
            candidate.setAudioEncodingBitRate(128000)
            candidate.setOutputFile(target.absolutePath)
            candidate.setOnErrorListener { _, _, _ ->
                if (isRecording) {
                    stopRecorderInstanceOnly()
                    scheduleStartAfterCallRouting(600L)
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

        sendBroadcast(Intent(ACTION_STATE_CHANGED).setPackage(packageName))
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        cancelPendingStart()
        if (isRecording) {
            stopRecording()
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
    }
}
