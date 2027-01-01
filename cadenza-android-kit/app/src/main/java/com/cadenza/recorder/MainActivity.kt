package com.cadenza.recorder

import android.Manifest
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaPlayer
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.text.format.Formatter
import android.util.TypedValue
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {
    private lateinit var statusLabel: TextView
    private lateinit var recordButton: Button
    private lateinit var permissionButton: Button
    private lateinit var accessibilityButton: Button
    private lateinit var boostButton: Button
    private lateinit var audioModeButton: Button
    private lateinit var listContainer: LinearLayout
    private var mediaPlayer: MediaPlayer? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var playingFilePath: String? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        updateStatusUi()
    }

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            updateStatusUi()
            refreshRecordings()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        NotificationHelper.ensureChannels(this)
        window.statusBarColor = Color.parseColor("#0B0B0C")
        window.navigationBarColor = Color.parseColor("#0B0B0C")

        val prefs = getSharedPreferences(CallStateReceiver.PREFS_NAME, Context.MODE_PRIVATE)

        val root = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0B0B0C"))
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(20)
            setPadding(pad, dp(28), pad, dp(32))
        }

        val title = TextView(this).apply {
            text = "Cadenza"
            setTextColor(Color.parseColor("#F3EFE7"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 34f)
            typeface = Typeface.SERIF
        }
        val subtitle = TextView(this).apply {
            text = "v2.0 · Clear Two-Way Call Recorder with real-time voice boost."
            setTextColor(Color.parseColor("#8F897E"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, dp(4), 0, dp(20))
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBox("#141416", "#2E2920")
            val pad = dp(18)
            setPadding(pad, pad, pad, pad)
        }

        statusLabel = TextView(this).apply {
            setTextColor(Color.parseColor("#D6B985"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, 0, 0, dp(12))
        }

        val autoRecordSwitch = SwitchCompat(this).apply {
            text = "Auto-record every call automatically"
            setTextColor(Color.parseColor("#F3EFE7"))
            isChecked = prefs.getBoolean(CallStateReceiver.KEY_AUTO_RECORD, true)
            setPadding(0, dp(4), 0, dp(8))
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean(CallStateReceiver.KEY_AUTO_RECORD, checked).apply()
                Toast.makeText(
                    this@MainActivity,
                    if (checked) "Automatic call recording enabled" else "Automatic call recording paused",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        val autoSpeakerSwitch = SwitchCompat(this).apply {
            text = "Auto speakerphone & 100% call volume (clear other voice)"
            setTextColor(Color.parseColor("#E4CCA0"))
            isChecked = prefs.getBoolean(CallStateReceiver.KEY_AUTO_SPEAKER, true)
            setPadding(0, dp(4), 0, dp(8))
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean(CallStateReceiver.KEY_AUTO_SPEAKER, checked).apply()
                Toast.makeText(
                    this@MainActivity,
                    if (checked) "Speakerphone & max volume boost enabled" else "Auto speakerphone turned off",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        val autoPromptSwitch = SwitchCompat(this).apply {
            text = "Show notification prompt if auto-record is off"
            setTextColor(Color.parseColor("#C6BFB3"))
            isChecked = prefs.getBoolean(CallStateReceiver.KEY_AUTO_PROMPT, true)
            setPadding(0, dp(4), 0, dp(10))
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean(CallStateReceiver.KEY_AUTO_PROMPT, checked).apply()
            }
        }

        boostButton = makeSecondaryButton(boostButtonText(prefs)).apply {
            setOnClickListener { cycleBoostLevel(prefs) }
        }

        audioModeButton = makeSecondaryButton(audioModeButtonText(prefs)).apply {
            setOnClickListener { cycleAudioMode(prefs) }
        }

        val twoWayNote = TextView(this).apply {
            text = "v2.0 automatically disables echo cancellation and boosts quiet remote voices up to +26 dB while keeping your normal voice clean. Keep Auto Speakerphone ON, or try Direct Line (VOICE_CALL) if your phone supports it."
            setTextColor(Color.parseColor("#8F897E"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(0, dp(8), 0, dp(6))
        }

        permissionButton = makeSecondaryButton("Grant Phone, Mic & Notification Permissions").apply {
            setOnClickListener { requestAllPermissions() }
        }

        accessibilityButton = makeSecondaryButton("Enable Call Audio Helper (Fixes Call Pickup Stop)").apply {
            setOnClickListener { openAccessibilityPrompt() }
        }

        recordButton = makeGoldButton("Start Manual Recording").apply {
            setOnClickListener { toggleRecording() }
        }

        val testNotifButton = makeSecondaryButton("Test Incoming Call Notification").apply {
            setOnClickListener {
                if (hasPermission(Manifest.permission.POST_NOTIFICATIONS) || Build.VERSION.SDK_INT < 33) {
                    NotificationHelper.showPrompt(
                        this@MainActivity,
                        "Incoming Call",
                        "Record this call? Tap Start Recording to begin."
                    )
                } else {
                    requestAllPermissions()
                }
            }
        }

        card.addView(statusLabel)
        card.addView(autoRecordSwitch)
        card.addView(autoSpeakerSwitch)
        card.addView(autoPromptSwitch)
        card.addView(boostButton, marginTop(4))
        card.addView(audioModeButton, marginTop(8))
        card.addView(twoWayNote)
        card.addView(recordButton, marginTop(8))
        card.addView(accessibilityButton, marginTop(10))
        card.addView(permissionButton, marginTop(10))
        card.addView(testNotifButton, marginTop(10))

        val listHeader = TextView(this).apply {
            text = "Saved Recordings"
            setTextColor(Color.parseColor("#F3EFE7"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            typeface = Typeface.SERIF
            setPadding(0, dp(26), 0, dp(10))
        }

        listContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        container.addView(title)
        container.addView(subtitle)
        container.addView(card)
        container.addView(listHeader)
        container.addView(listContainer)
        root.addView(container)
        setContentView(root)
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(RecordingService.ACTION_STATE_CHANGED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(stateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(stateReceiver, filter)
        }
        updateStatusUi()
        refreshRecordings()
    }

    override fun onStop() {
        super.onStop()
        try {
            unregisterReceiver(stateReceiver)
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        stopPlayback()
        super.onDestroy()
    }

    private fun boostButtonText(prefs: android.content.SharedPreferences): String {
        val label = when (prefs.getString(CallStateReceiver.KEY_BOOST_LEVEL, CallStateReceiver.BOOST_MAX)) {
            CallStateReceiver.BOOST_NORMAL -> "Normal (+12 dB)"
            CallStateReceiver.BOOST_HIGH -> "High (+20 dB)"
            else -> "MAX (+26 dB · Best for Other Voice)"
        }
        return "Other Voice Boost: $label"
    }

    private fun cycleBoostLevel(prefs: android.content.SharedPreferences) {
        val order = listOf(
            CallStateReceiver.BOOST_MAX,
            CallStateReceiver.BOOST_HIGH,
            CallStateReceiver.BOOST_NORMAL
        )
        val current = prefs.getString(CallStateReceiver.KEY_BOOST_LEVEL, CallStateReceiver.BOOST_MAX)
            ?: CallStateReceiver.BOOST_MAX
        val next = order[(order.indexOf(current) + 1) % order.size]
        prefs.edit().putString(CallStateReceiver.KEY_BOOST_LEVEL, next).apply()
        boostButton.text = boostButtonText(prefs)
    }

    private fun audioModeButtonText(prefs: android.content.SharedPreferences): String {
        val label = when (prefs.getString(CallStateReceiver.KEY_AUDIO_MODE, CallStateReceiver.MODE_AUTO)) {
            CallStateReceiver.MODE_UNPROCESSED -> "Unprocessed (No Echo Cancel)"
            CallStateReceiver.MODE_VOICE_RECOGNITION -> "Speaker Mode (VOICE_RECOGNITION)"
            CallStateReceiver.MODE_VOICE_CALL -> "Direct Line (VOICE_CALL)"
            CallStateReceiver.MODE_MIC -> "Raw Mic (MIC)"
            else -> "Auto (Best Both-Side)"
        }
        return "Audio Source: $label"
    }

    private fun cycleAudioMode(prefs: android.content.SharedPreferences) {
        val order = listOf(
            CallStateReceiver.MODE_AUTO,
            CallStateReceiver.MODE_UNPROCESSED,
            CallStateReceiver.MODE_VOICE_RECOGNITION,
            CallStateReceiver.MODE_VOICE_CALL,
            CallStateReceiver.MODE_MIC
        )
        val current = prefs.getString(CallStateReceiver.KEY_AUDIO_MODE, CallStateReceiver.MODE_AUTO)
            ?: CallStateReceiver.MODE_AUTO
        val next = order[(order.indexOf(current) + 1) % order.size]
        prefs.edit().putString(CallStateReceiver.KEY_AUDIO_MODE, next).apply()
        audioModeButton.text = audioModeButtonText(prefs)
    }

    private fun openAccessibilityPrompt() {
        AlertDialog.Builder(this)
            .setTitle("Enable Cadenza Call Audio Helper")
            .setMessage("Android stops background recording when a call is answered unless Call Audio Helper is enabled.\n\nOn the next screen, open 'Downloaded apps' (or 'Installed services') and turn ON 'Cadenza Call Audio Helper'.\n\nTip: If Android shows 'Restricted setting', open Phone Settings → Apps → Cadenza → 3 dots (⋮) → Allow restricted settings first.")
            .setPositiveButton("Open Settings") { _, _ ->
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun toggleRecording() {
        if (!hasPermission(Manifest.permission.RECORD_AUDIO)) {
            requestAllPermissions()
            return
        }
        val intent = Intent(this, RecordingService::class.java).apply {
            action = if (RecordingService.isRecording) RecordingService.ACTION_STOP else RecordingService.ACTION_START
        }
        if (RecordingService.isRecording) {
            startService(intent)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
    }

    private fun requestAllPermissions() {
        val list = mutableListOf(
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.RECORD_AUDIO
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            list.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        permissionLauncher.launch(list.toTypedArray())
    }

    private fun hasPermission(perm: String): Boolean {
        return ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED
    }

    private fun updateStatusUi() {
        val permsGranted = hasPermission(Manifest.permission.READ_PHONE_STATE) &&
            hasPermission(Manifest.permission.RECORD_AUDIO) &&
            (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                hasPermission(Manifest.permission.POST_NOTIFICATIONS))
        val helperEnabled = CadenzaAccessibilityService.isEnabled(this)

        permissionButton.visibility = if (permsGranted) Button.GONE else Button.VISIBLE
        accessibilityButton.visibility = if (helperEnabled) Button.GONE else Button.VISIBLE

        when {
            RecordingService.isRecording -> {
                val src = if (RecordingService.lastUsedSource.isNotEmpty()) {
                    " (${RecordingService.lastUsedSource})"
                } else ""
                statusLabel.text = "Recording active$src — saves on hang-up"
                recordButton.text = "Stop & Save Recording"
            }
            !permsGranted -> {
                statusLabel.text = "Step 1: Grant Phone, Mic & Notification permissions below"
                recordButton.text = "Start Manual Recording"
            }
            !helperEnabled -> {
                statusLabel.text = "Step 2: Turn on Call Audio Helper so Android won't stop on answer"
                recordButton.text = "Start Manual Recording"
            }
            else -> {
                statusLabel.text = "Ready — Clear Voice Boost active for both callers"
                recordButton.text = "Start Manual Recording"
            }
        }
    }

    private fun refreshRecordings() {
        listContainer.removeAllViews()
        val dir = File(
            getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: filesDir,
            "CadenzaRecordings"
        )
        val files = dir.listFiles { f -> f.extension.equals("m4a", ignoreCase = true) }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()

        if (files.isEmpty()) {
            val empty = TextView(this).apply {
                text = "No call recordings saved yet."
                setTextColor(Color.parseColor("#8F897E"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding(0, dp(8), 0, dp(8))
            }
            listContainer.addView(empty)
            return
        }

        val dateFormat = SimpleDateFormat("MMM d, hh:mm a", Locale.getDefault())

        files.forEach { file ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBox("#141416", "#25221C")
                val pad = dp(14)
                setPadding(pad, pad, pad, pad)
            }

            val nameView = TextView(this).apply {
                text = file.nameWithoutExtension
                setTextColor(Color.parseColor("#F3EFE7"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.DEFAULT_BOLD
            }

            val sizeText = Formatter.formatShortFileSize(this, file.length())
            val metaView = TextView(this).apply {
                text = "${dateFormat.format(Date(file.lastModified()))} · $sizeText"
                setTextColor(Color.parseColor("#8F897E"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(0, dp(2), 0, dp(10))
            }

            val actionsRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.START
            }

            val isThisPlaying = playingFilePath == file.absolutePath
            val playBtn = makeCompactButton(if (isThisPlaying) "Stop" else "Play").apply {
                setOnClickListener {
                    if (playingFilePath == file.absolutePath) {
                        stopPlayback()
                        refreshRecordings()
                    } else {
                        playFile(file)
                    }
                }
            }
            val shareBtn = makeCompactButton("Share").apply {
                setOnClickListener { shareFile(file) }
            }
            val deleteBtn = makeDangerCompactButton("Delete").apply {
                setOnClickListener { confirmDeleteFile(file) }
            }

            actionsRow.addView(playBtn)
            actionsRow.addView(shareBtn, marginLeft(8))
            actionsRow.addView(deleteBtn, marginLeft(8))

            card.addView(nameView)
            card.addView(metaView)
            card.addView(actionsRow)
            listContainer.addView(card, marginTop(10))
        }
    }

    private fun playFile(file: File) {
        try {
            stopPlayback()
            val mp = MediaPlayer().apply {
                setDataSource(file.absolutePath)
                setOnCompletionListener {
                    stopPlayback()
                    refreshRecordings()
                }
                prepare()
            }
            // Add +8 dB clarity boost during in-app playback
            try {
                loudnessEnhancer = LoudnessEnhancer(mp.audioSessionId).apply {
                    setTargetGain(800)
                    enabled = true
                }
            } catch (_: Exception) {
            }
            mp.start()
            mediaPlayer = mp
            playingFilePath = file.absolutePath
            refreshRecordings()
        } catch (_: Exception) {
            stopPlayback()
            Toast.makeText(this, "Unable to play this file", Toast.LENGTH_SHORT).show()
        }
    }

    private fun stopPlayback() {
        try {
            loudnessEnhancer?.release()
        } catch (_: Exception) {
        }
        loudnessEnhancer = null
        try {
            mediaPlayer?.stop()
        } catch (_: Exception) {
        }
        try {
            mediaPlayer?.release()
        } catch (_: Exception) {
        }
        mediaPlayer = null
        playingFilePath = null
    }

    private fun confirmDeleteFile(file: File) {
        AlertDialog.Builder(this)
            .setTitle("Delete recording?")
            .setMessage("Permanently delete ${file.nameWithoutExtension}?")
            .setPositiveButton("Delete") { _, _ ->
                if (playingFilePath == file.absolutePath) {
                    stopPlayback()
                }
                val deleted = file.delete()
                Toast.makeText(
                    this,
                    if (deleted) "Recording deleted" else "Could not delete file",
                    Toast.LENGTH_SHORT
                ).show()
                refreshRecordings()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun shareFile(file: File) {
        val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "audio/mp4"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(shareIntent, "Share recording"))
    }

    private fun makeGoldButton(label: String): Button {
        return Button(this).apply {
            text = label
            isAllCaps = false
            setTextColor(Color.parseColor("#0B0B0C"))
            typeface = Typeface.DEFAULT_BOLD
            background = roundedBox("#D6B985", "#D6B985")
            minimumHeight = dp(48)
        }
    }

    private fun makeSecondaryButton(label: String): Button {
        return Button(this).apply {
            text = label
            isAllCaps = false
            setTextColor(Color.parseColor("#E4CCA0"))
            background = roundedBox("#1C1A16", "#4A402E")
            minimumHeight = dp(44)
        }
    }

    private fun makeCompactButton(label: String): Button {
        return Button(this).apply {
            text = label
            isAllCaps = false
            setTextColor(Color.parseColor("#E4CCA0"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            background = roundedBox("#1E1C18", "#4A402E")
            setPadding(dp(14), dp(6), dp(14), dp(6))
            minHeight = dp(38)
            minimumHeight = dp(38)
        }
    }

    private fun makeDangerCompactButton(label: String): Button {
        return Button(this).apply {
            text = label
            isAllCaps = false
            setTextColor(Color.parseColor("#F09A9A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            background = roundedBox("#261517", "#6E2E32")
            setPadding(dp(14), dp(6), dp(14), dp(6))
            minHeight = dp(38)
            minimumHeight = dp(38)
        }
    }

    private fun roundedBox(fillHex: String, strokeHex: String): GradientDrawable {
        return GradientDrawable().apply {
            setColor(Color.parseColor(fillHex))
            setStroke(dp(1), Color.parseColor(strokeHex))
            cornerRadius = dp(14).toFloat()
        }
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    private fun marginTop(dpValue: Int): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(dpValue) }
    }

    private fun marginLeft(dpValue: Int): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { leftMargin = dp(dpValue) }
    }
}
