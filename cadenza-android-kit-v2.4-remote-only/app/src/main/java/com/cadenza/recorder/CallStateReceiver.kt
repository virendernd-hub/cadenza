package com.cadenza.recorder

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat

class CallStateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_DISMISS_PROMPT) {
            NotificationHelper.cancelPrompt(context)
            return
        }

        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val autoRecordEnabled = prefs.getBoolean(KEY_AUTO_RECORD, true)
        val autoPromptEnabled = prefs.getBoolean(KEY_AUTO_PROMPT, true)

        val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return
        when (state) {
            TelephonyManager.EXTRA_STATE_RINGING -> {
                prefs.edit().putBoolean(KEY_LAST_CALL_INCOMING, true).apply()
                if (!autoRecordEnabled && autoPromptEnabled && canPostNotification(context)) {
                    NotificationHelper.showPrompt(
                        context,
                        "Incoming Call",
                        "Record this call? Tap Start Recording to begin."
                    )
                }
            }

            TelephonyManager.EXTRA_STATE_OFFHOOK -> {
                val incomingOnly = prefs.getBoolean(KEY_INCOMING_ONLY, false)
                val wasIncoming = prefs.getBoolean(KEY_LAST_CALL_INCOMING, false)
                if (incomingOnly && !wasIncoming) {
                    return
                }

                if (RecordingService.isRecording) {
                    val refreshIntent = Intent(context, RecordingService::class.java).apply {
                        action = RecordingService.ACTION_REFRESH_ON_ANSWER
                    }
                    try {
                        context.startService(refreshIntent)
                    } catch (_: Exception) {
                    }
                    return
                }

                if (autoRecordEnabled && hasMicPermission(context)) {
                    val startIntent = Intent(context, RecordingService::class.java).apply {
                        action = RecordingService.ACTION_START_DELAYED
                    }
                    try {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            context.startForegroundService(startIntent)
                        } else {
                            context.startService(startIntent)
                        }
                    } catch (_: Exception) {
                        if (canPostNotification(context)) {
                            NotificationHelper.showPrompt(
                                context,
                                "Call Connected",
                                "Tap Start Recording (or enable Call Audio Helper in Cadenza)."
                            )
                        }
                    }
                } else if (autoPromptEnabled && canPostNotification(context)) {
                    NotificationHelper.showPrompt(
                        context,
                        "Call Connected",
                        "Would you like to record this call?"
                    )
                }
            }

            TelephonyManager.EXTRA_STATE_IDLE -> {
                prefs.edit().putBoolean(KEY_LAST_CALL_INCOMING, false).apply()
                NotificationHelper.cancelPrompt(context)
                if (RecordingService.isRecording || RecordingService.isPendingStart) {
                    val stopIntent = Intent(context, RecordingService::class.java).apply {
                        action = RecordingService.ACTION_STOP
                    }
                    try {
                        context.startService(stopIntent)
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    private fun hasMicPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun canPostNotification(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    companion object {
        const val ACTION_DISMISS_PROMPT = "com.cadenza.recorder.ACTION_DISMISS_PROMPT"
        const val PREFS_NAME = "cadenza_prefs_v2"
        const val KEY_AUTO_RECORD = "auto_record_calls"
        const val KEY_AUTO_PROMPT = "auto_prompt_calls"
        const val KEY_AUTO_SPEAKER = "auto_speakerphone"
        const val KEY_INCOMING_ONLY = "incoming_calls_only"
        const val KEY_LAST_CALL_INCOMING = "last_call_was_incoming"
        const val KEY_AUDIO_MODE = "audio_source_mode"
        const val KEY_BOOST_LEVEL = "remote_voice_boost_level"
        const val KEY_AUTO_BOOST_SHARED = "auto_boost_shared_calls"

        const val MODE_AUTO = "auto"
        const val MODE_REMOTE_ONLY = "voice_downlink"
        const val MODE_CAMCORDER = "camcorder"
        const val MODE_UNPROCESSED = "unprocessed"
        const val MODE_VOICE_RECOGNITION = "voice_recognition"
        const val MODE_VOICE_CALL = "voice_call"
        const val MODE_MIC = "mic"

        const val BOOST_TURBO = "turbo"   // Up to 40x (+32 dB) adaptive lift for faint Realme speaker audio
        const val BOOST_MAX = "max"       // Up to 20x (+26 dB) adaptive lift
        const val BOOST_HIGH = "high"     // Up to 10x (+20 dB) adaptive lift
        const val BOOST_NORMAL = "normal" // Up to 4x (+12 dB) adaptive lift
    }
}
