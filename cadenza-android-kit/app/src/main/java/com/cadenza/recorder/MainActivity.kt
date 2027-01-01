package com.cadenza.recorder

import android.Manifest
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.media.MediaPlayer
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.text.format.Formatter
import android.util.TypedValue
import android.view.Gravity
import android.view.View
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
    private lateinit var statusDot: View
    private lateinit var statusLabel: TextView
    private lateinit var totalCountText: TextView
    private lateinit var hdCountText: TextView
    private lateinit var recordButton: Button
    private lateinit var permissionButton: Button
    private lateinit var accessibilityButton: Button
    private lateinit var boostButton: Button
    private lateinit var playbackBoostButton: Button
    private lateinit var audioModeButton: Button
    private lateinit var testMicButton: Button
    private lateinit var listContainer: LinearLayout

    private var mediaPlayer: MediaPlayer? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var playingFilePath: String? = null
    private val uiHandler = Handler(Looper.getMainLooper())
    private var testStopRunnable: Runnable? = null

    private val AUDIO_EXTENSIONS = setOf("m4a", "mp3", "amr", "wav", "3gp", "aac", "ogg", "opus", "awb")

    private val colBg = "#09090B"
    private val colCard = "#131316"
    private val colCardGold = "#18150F"
    private val colBorder = "#26252B"
    private val colBorderGold = "#5A4A2E"
    private val colGold = "#D6B985"
    private val colGoldSoft = "#E8D3A9"
    private val colText = "#F5F1E9"
    private val colMuted = "#969084"
    private val colDim = "#6E6A62"

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        updateStatusUi()
        runAutoImport(silentIfZero = true)
    }

    private val folderPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) {
            }
            DialerImportHelper.saveFolderTreeUri(this, uri)
            Toast.makeText(this, "Dialer folder linked — syncing clear calls!", Toast.LENGTH_SHORT).show()
            runAutoImport(silentIfZero = false)
        }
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
        window.statusBarColor = Color.parseColor(colBg)
        window.navigationBarColor = Color.parseColor(colBg)

        val prefs = getSharedPreferences(CallStateReceiver.PREFS_NAME, Context.MODE_PRIVATE)

        val root = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor(colBg))
            isVerticalScrollBarEnabled = false
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val padH = dp(20)
            setPadding(padH, dp(32), padH, dp(40))
        }

        // --- Luxury Header ---
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val brandCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val brandTitle = TextView(this).apply {
            text = "Cadenza"
            setTextColor(Color.parseColor(colText))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 36f)
            typeface = Typeface.SERIF
            letterSpacing = -0.02f
        }
        val brandSub = TextView(this).apply {
            text = "Private Studio Call Vault"
            setTextColor(Color.parseColor(colMuted))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(0, dp(2), 0, 0)
        }
        brandCol.addView(brandTitle)
        brandCol.addView(brandSub)

        val versionLabel = TextView(this).apply {
            text = "v2.1 Free"
            setTextColor(Color.parseColor(colGold))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
            background = roundedBox("#171510", colBorderGold, 10)
            setPadding(dp(10), dp(5), dp(10), dp(5))
        }
        headerRow.addView(brandCol)
        headerRow.addView(versionLabel)

        // Subtle live status strip
        val statusStrip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(16), 0, dp(16))
        }
        statusDot = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply {
                rightMargin = dp(9)
            }
            background = ovalDrawable("#4ADE80")
        }
        statusLabel = TextView(this).apply {
            setTextColor(Color.parseColor(colGoldSoft))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        }
        statusStrip.addView(statusDot)
        statusStrip.addView(statusLabel)

        // --- Compact Stats Row ---
        val statsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val totalStat = createStatCard("Saved Calls", "0") { totalCountText = it }
        val hdStat = createStatCard("HD Earpiece", "0") { hdCountText = it }
        statsRow.addView(totalStat, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            rightMargin = dp(8)
        })
        statsRow.addView(hdStat, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            leftMargin = dp(8)
        })

        // --- Primary Card: Crystal-Clear Earpiece Calls (100% Free Built-In Dialer Import) ---
        val hdCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBox(colCardGold, colBorderGold, 20)
            val p = dp(18)
            setPadding(p, p, p, p)
        }
        val hdEyebrow = TextView(this).apply {
            text = "CRYSTAL-CLEAR EARPIECE · 100% FREE"
            setTextColor(Color.parseColor(colGold))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            letterSpacing = 0.08f
            typeface = Typeface.DEFAULT_BOLD
        }
        val hdHeading = TextView(this).apply {
            text = "Auto-Import Dialer HD Calls"
            setTextColor(Color.parseColor(colText))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.SERIF
            setPadding(0, dp(4), 0, dp(6))
        }
        val hdBody = TextView(this).apply {
            text = "Enable built-in Call Recording in your Phone app (captures both voices digitally on normal earpiece). Link that folder once below and every clear call appears here automatically."
            setTextColor(Color.parseColor(colMuted))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setLineSpacing(dp(3).toFloat(), 1f)
            setPadding(0, 0, 0, dp(14))
        }
        val linkFolderBtn = makeGoldButton("Link Call Recording Folder").apply {
            setOnClickListener { openFolderPicker() }
        }
        val syncNowBtn = makeGhostButton("Sync Clear Calls Now").apply {
            setOnClickListener { runAutoImport(silentIfZero = false) }
        }
        hdCard.addView(hdEyebrow)
        hdCard.addView(hdHeading)
        hdCard.addView(hdBody)
        hdCard.addView(linkFolderBtn)
        hdCard.addView(syncNowBtn, marginTop(8))

        // --- Secondary Card: Studio VoiceBoost Recorder ---
        val recorderCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBox(colCard, colBorder, 20)
            val p = dp(18)
            setPadding(p, p, p, p)
        }
        val recEyebrow = TextView(this).apply {
            text = "BUILT-IN RECORDER · VOICEBOOST DSP"
            setTextColor(Color.parseColor(colDim))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            letterSpacing = 0.08f
            typeface = Typeface.DEFAULT_BOLD
        }
        val recHeading = TextView(this).apply {
            text = "Auto Record Controls"
            setTextColor(Color.parseColor(colText))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.SERIF
            setPadding(0, dp(4), 0, dp(12))
        }

        val autoRecordSwitch = makeStyledSwitch(
            "Auto-record every call",
            prefs.getBoolean(CallStateReceiver.KEY_AUTO_RECORD, true)
        ) { checked ->
            prefs.edit().putBoolean(CallStateReceiver.KEY_AUTO_RECORD, checked).apply()
        }

        val autoSpeakerSwitch = makeStyledSwitch(
            "Auto speakerphone & max volume",
            prefs.getBoolean(CallStateReceiver.KEY_AUTO_SPEAKER, true)
        ) { checked ->
            prefs.edit().putBoolean(CallStateReceiver.KEY_AUTO_SPEAKER, checked).apply()
        }

        val autoPromptSwitch = makeStyledSwitch(
            "Call notification prompt fallback",
            prefs.getBoolean(CallStateReceiver.KEY_AUTO_PROMPT, true)
        ) { checked ->
            prefs.edit().putBoolean(CallStateReceiver.KEY_AUTO_PROMPT, checked).apply()
        }

        val divider1 = makeHairline()

        boostButton = makeSettingRowButton(boostButtonText(prefs)).apply {
            setOnClickListener { cycleBoostLevel(prefs) }
        }
        playbackBoostButton = makeSettingRowButton(playbackBoostText(prefs)).apply {
            setOnClickListener { cyclePlaybackBoost(prefs) }
        }
        audioModeButton = makeSettingRowButton(audioModeButtonText(prefs)).apply {
            setOnClickListener { cycleAudioMode(prefs) }
        }

        recordButton = makeGoldButton("Start Manual Recording").apply {
            setOnClickListener { toggleRecording() }
        }

        val quickRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        testMicButton = makeGhostButton("5s Boost Test").apply {
            setOnClickListener { runFiveSecondMicTest() }
        }
        val testNotifButton = makeGhostButton("Test Prompt").apply {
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
        quickRow.addView(testMicButton, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            rightMargin = dp(5)
        })
        quickRow.addView(testNotifButton, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            leftMargin = dp(5)
        })

        permissionButton = makeOutlineGoldButton("Grant Phone, Mic & Audio Permissions").apply {
            setOnClickListener { requestAllPermissions() }
        }
        accessibilityButton = makeOutlineGoldButton("Turn On Call Audio Helper").apply {
            setOnClickListener { openAccessibilityPrompt() }
        }

        recorderCard.addView(recEyebrow)
        recorderCard.addView(recHeading)
        recorderCard.addView(autoRecordSwitch)
        recorderCard.addView(autoSpeakerSwitch)
        recorderCard.addView(autoPromptSwitch)
        recorderCard.addView(divider1, marginTop(8))
        recorderCard.addView(boostButton, marginTop(10))
        recorderCard.addView(playbackBoostButton, marginTop(8))
        recorderCard.addView(audioModeButton, marginTop(8))
        recorderCard.addView(recordButton, marginTop(14))
        recorderCard.addView(quickRow, marginTop(8))
        recorderCard.addView(accessibilityButton, marginTop(8))
        recorderCard.addView(permissionButton, marginTop(8))

        // --- Archive Section ---
        val listHeaderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            setPadding(0, dp(28), 0, dp(12))
        }
        val listHeader = TextView(this).apply {
            text = "Saved Recordings"
            setTextColor(Color.parseColor(colText))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            typeface = Typeface.SERIF
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val refreshHint = TextView(this).apply {
            text = "Private · On Device"
            setTextColor(Color.parseColor(colDim))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        }
        listHeaderRow.addView(listHeader)
        listHeaderRow.addView(refreshHint)

        listContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        container.addView(headerRow)
        container.addView(statusStrip)
        container.addView(statsRow)
        container.addView(hdCard, marginTop(14))
        container.addView(recorderCard, marginTop(14))
        container.addView(listHeaderRow)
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
        runAutoImport(silentIfZero = true)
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
        testStopRunnable?.let { uiHandler.removeCallbacks(it) }
        stopPlayback()
        super.onDestroy()
    }

    private fun openFolderPicker() {
        AlertDialog.Builder(this)
            .setTitle("Link Phone Call Folder")
            .setMessage("Select where your phone saves built-in call recordings:\n\n• Samsung: Recordings → Call\n• Xiaomi / Redmi / POCO: MIUI → sound_recorder → call_rec\n• Realme / Oppo / OnePlus: Music → Recordings → Call Recordings\n• Vivo / iQOO: Record → Call\n\nOnce linked, Cadenza imports every clear call automatically.")
            .setPositiveButton("Choose Folder") { _, _ ->
                try {
                    folderPickerLauncher.launch(null)
                } catch (_: Exception) {
                    Toast.makeText(this, "Could not open folder picker", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun runAutoImport(silentIfZero: Boolean) {
        Thread {
            val count = DialerImportHelper.importNewRecordings(this)
            uiHandler.post {
                if (count > 0) {
                    Toast.makeText(this, "Imported $count clear call recording(s)", Toast.LENGTH_SHORT).show()
                    refreshRecordings()
                } else if (!silentIfZero) {
                    Toast.makeText(
                        this,
                        "No new dialer recordings found. Enable Call Record in your Phone app or link its folder.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }.start()
    }

    private fun runFiveSecondMicTest() {
        if (!hasPermission(Manifest.permission.RECORD_AUDIO)) {
            requestAllPermissions()
            return
        }
        if (RecordingService.isRecording) {
            Toast.makeText(this, "Stop current recording first.", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, "Speak softly for 5 seconds to test VoiceBoost…", Toast.LENGTH_LONG).show()
        val startIntent = Intent(this, RecordingService::class.java).apply {
            action = RecordingService.ACTION_START
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(startIntent)
        } else {
            startService(startIntent)
        }
        testMicButton.isEnabled = false
        testMicButton.text = "Testing (5s)…"
        val stopRun = Runnable {
            val stopIntent = Intent(this, RecordingService::class.java).apply {
                action = RecordingService.ACTION_STOP
            }
            startService(stopIntent)
            testMicButton.isEnabled = true
            testMicButton.text = "5s Boost Test"
            Toast.makeText(this, "Saved below — tap Play to hear the boost!", Toast.LENGTH_SHORT).show()
        }
        testStopRunnable = stopRun
        uiHandler.postDelayed(stopRun, 5000L)
    }

    private fun boostButtonText(prefs: android.content.SharedPreferences): String {
        val label = when (prefs.getString(CallStateReceiver.KEY_BOOST_LEVEL, CallStateReceiver.BOOST_MAX)) {
            CallStateReceiver.BOOST_NORMAL -> "Normal (+12 dB)"
            CallStateReceiver.BOOST_HIGH -> "High (+20 dB)"
            else -> "MAX (+26 dB)"
        }
        return "VoiceBoost Gain:  $label"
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

    private fun playbackBoostText(prefs: android.content.SharedPreferences): String {
        val db = prefs.getInt(KEY_PLAYBACK_GAIN_MB, 1200) / 100
        return "Playback Boost:  +${db} dB"
    }

    private fun cyclePlaybackBoost(prefs: android.content.SharedPreferences) {
        val options = listOf(1200, 800, 400, 0)
        val current = prefs.getInt(KEY_PLAYBACK_GAIN_MB, 1200)
        val next = options[(options.indexOf(current).coerceAtLeast(0) + 1) % options.size]
        prefs.edit().putInt(KEY_PLAYBACK_GAIN_MB, next).apply()
        playbackBoostButton.text = playbackBoostText(prefs)
        loudnessEnhancer?.let {
            try {
                it.setTargetGain(next)
                it.enabled = next > 0
            } catch (_: Exception) {
            }
        }
    }

    private fun audioModeButtonText(prefs: android.content.SharedPreferences): String {
        val label = when (prefs.getString(CallStateReceiver.KEY_AUDIO_MODE, CallStateReceiver.MODE_AUTO)) {
            CallStateReceiver.MODE_UNPROCESSED -> "Unprocessed"
            CallStateReceiver.MODE_VOICE_RECOGNITION -> "Speaker Mode"
            CallStateReceiver.MODE_VOICE_CALL -> "Direct Line"
            CallStateReceiver.MODE_MIC -> "Raw Mic"
            else -> "Auto (Best)"
        }
        return "Audio Source:  $label"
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
            .setTitle("Enable Call Audio Helper")
            .setMessage("Android pauses background recording on call pickup unless Call Audio Helper is ON.\n\nOpen 'Downloaded apps' and turn ON 'Cadenza Call Audio Helper'.\n\nTip: If Android says 'Restricted setting', open Phone Settings → Apps → Cadenza → ⋮ → Allow restricted settings first.")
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
            list.add(Manifest.permission.READ_MEDIA_AUDIO)
        } else {
            list.add(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        permissionLauncher.launch(list.toTypedArray())
    }

    private fun hasPermission(perm: String): Boolean {
        return ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED
    }

    private fun updateStatusUi() {
        val audioReadGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            hasPermission(Manifest.permission.READ_MEDIA_AUDIO)
        } else {
            hasPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        val permsGranted = hasPermission(Manifest.permission.READ_PHONE_STATE) &&
            hasPermission(Manifest.permission.RECORD_AUDIO) &&
            audioReadGranted &&
            (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                hasPermission(Manifest.permission.POST_NOTIFICATIONS))
        val helperEnabled = CadenzaAccessibilityService.isEnabled(this)

        permissionButton.visibility = if (permsGranted) View.GONE else View.VISIBLE
        accessibilityButton.visibility = if (helperEnabled) View.GONE else View.VISIBLE

        when {
            RecordingService.isRecording -> {
                statusDot.background = ovalDrawable("#EF4444")
                val src = if (RecordingService.lastUsedSource.isNotEmpty()) " · ${RecordingService.lastUsedSource}" else ""
                statusLabel.text = "Recording active$src"
                recordButton.text = "Stop & Save Recording"
            }
            !permsGranted -> {
                statusDot.background = ovalDrawable(colGold)
                statusLabel.text = "Action needed: grant permissions below"
                recordButton.text = "Start Manual Recording"
            }
            !helperEnabled -> {
                statusDot.background = ovalDrawable(colGold)
                statusLabel.text = "Optional: turn on Call Audio Helper for auto-start"
                recordButton.text = "Start Manual Recording"
            }
            else -> {
                statusDot.background = ovalDrawable("#4ADE80")
                statusLabel.text = "Protected & ready · Free forever"
                recordButton.text = "Start Manual Recording"
            }
        }
    }

    private fun refreshRecordings() {
        listContainer.removeAllViews()
        val dir = DialerImportHelper.getRecordingsDir(this)
        val files = dir.listFiles { f -> f.extension.lowercase() in AUDIO_EXTENSIONS }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()

        val hdCount = files.count { it.name.startsWith("dialer_", ignoreCase = true) }
        totalCountText.text = files.size.toString()
        hdCountText.text = hdCount.toString()

        if (files.isEmpty()) {
            val emptyBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = roundedBox(colCard, colBorder, 18)
                setPadding(dp(20), dp(28), dp(20), dp(28))
            }
            val emptyTitle = TextView(this).apply {
                text = "Your vault is empty"
                setTextColor(Color.parseColor(colText))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = Typeface.SERIF
            }
            val emptyHint = TextView(this).apply {
                text = "Link your phone’s Call Recording folder above or tap Start Manual Recording."
                setTextColor(Color.parseColor(colMuted))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                gravity = Gravity.CENTER
                setPadding(0, dp(4), 0, 0)
            }
            emptyBox.addView(emptyTitle)
            emptyBox.addView(emptyHint)
            listContainer.addView(emptyBox)
            return
        }

        val dateFormat = SimpleDateFormat("MMM d · hh:mm a", Locale.getDefault())

        files.forEach { file ->
            val isDialerHd = file.name.startsWith("dialer_", ignoreCase = true)
            val isThisPlaying = playingFilePath == file.absolutePath

            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBox(
                    if (isThisPlaying) "#1B1710" else colCard,
                    if (isThisPlaying || isDialerHd) colBorderGold else colBorder,
                    18
                )
                val pad = dp(16)
                setPadding(pad, pad, pad, pad)
            }

            val topRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val nameView = TextView(this).apply {
                text = if (isDialerHd) {
                    file.nameWithoutExtension.removePrefix("dialer_")
                } else {
                    file.nameWithoutExtension
                }
                setTextColor(Color.parseColor(colText))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = Typeface.DEFAULT_BOLD
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val tagView = TextView(this).apply {
                text = if (isDialerHd) "HD" else "Boost"
                setTextColor(Color.parseColor(if (isDialerHd) colGold else colMuted))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            }
            topRow.addView(nameView)
            topRow.addView(tagView, marginLeft(8))

            val sizeText = Formatter.formatShortFileSize(this, file.length())
            val metaView = TextView(this).apply {
                text = "${dateFormat.format(Date(file.lastModified()))}  ·  $sizeText"
                setTextColor(Color.parseColor(colMuted))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(0, dp(4), 0, dp(12))
            }

            val actionsRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val playBtn = makeCompactAction(if (isThisPlaying) "Stop" else "Play", primary = true).apply {
                setOnClickListener {
                    if (isThisPlaying) {
                        stopPlayback()
                        refreshRecordings()
                    } else {
                        playFile(file)
                    }
                }
            }
            val shareBtn = makeCompactAction("Share", primary = false).apply {
                setOnClickListener { shareFile(file) }
            }
            val deleteBtn = makeCompactDanger("Delete").apply {
                setOnClickListener { confirmDeleteFile(file) }
            }

            actionsRow.addView(playBtn)
            actionsRow.addView(shareBtn, marginLeft(8))
            actionsRow.addView(deleteBtn, marginLeft(8))

            card.addView(topRow)
            card.addView(metaView)
            card.addView(actionsRow)
            listContainer.addView(card, marginTop(10))
        }
    }

    private fun playFile(file: File) {
        try {
            stopPlayback()
            val prefs = getSharedPreferences(CallStateReceiver.PREFS_NAME, Context.MODE_PRIVATE)
            val gainMb = prefs.getInt(KEY_PLAYBACK_GAIN_MB, 1200)

            val mp = MediaPlayer().apply {
                setDataSource(file.absolutePath)
                setOnCompletionListener {
                    stopPlayback()
                    refreshRecordings()
                }
                prepare()
            }
            try {
                if (gainMb > 0) {
                    loudnessEnhancer = LoudnessEnhancer(mp.audioSessionId).apply {
                        setTargetGain(gainMb)
                        enabled = true
                    }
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
            .setMessage("Permanently remove ${file.nameWithoutExtension}?")
            .setPositiveButton("Delete") { _, _ ->
                if (playingFilePath == file.absolutePath) {
                    stopPlayback()
                }
                val deleted = file.delete()
                Toast.makeText(
                    this,
                    if (deleted) "Deleted" else "Could not delete file",
                    Toast.LENGTH_SHORT
                ).show()
                refreshRecordings()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun shareFile(file: File) {
        val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
        val mime = when (file.extension.lowercase()) {
            "mp3" -> "audio/mpeg"
            "wav" -> "audio/wav"
            "ogg", "opus" -> "audio/ogg"
            "amr" -> "audio/amr"
            "3gp" -> "audio/3gpp"
            else -> "audio/mp4"
        }
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(shareIntent, "Share recording"))
    }

    // --- UI Builders ---

    private fun createStatCard(label: String, value: String, bind: (TextView) -> Unit): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBox(colCard, colBorder, 16)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            val valueView = TextView(this@MainActivity).apply {
                text = value
                setTextColor(Color.parseColor(colText))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
                typeface = Typeface.SERIF
            }
            val labelView = TextView(this@MainActivity).apply {
                text = label
                setTextColor(Color.parseColor(colMuted))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setPadding(0, dp(2), 0, 0)
            }
            bind(valueView)
            addView(valueView)
            addView(labelView)
        }
    }

    private fun makeStyledSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit): SwitchCompat {
        return SwitchCompat(this).apply {
            text = label
            setTextColor(Color.parseColor(colText))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            isChecked = checked
            setPadding(0, dp(8), 0, dp(8))
            thumbTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(Color.parseColor(colGold), Color.parseColor("#8A857C"))
            )
            trackTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(Color.parseColor("#57482D"), Color.parseColor("#2A2A2F"))
            )
            setOnCheckedChangeListener { _, isChecked -> onChange(isChecked) }
        }
    }

    private fun makeGoldButton(label: String): Button {
        val bg = roundedBox(colGold, colGold, 14)
        return Button(this).apply {
            text = label
            isAllCaps = false
            setTextColor(Color.parseColor("#0B0B0C"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            background = RippleDrawable(ColorStateList.valueOf(Color.parseColor("#33000000")), bg, null)
            minimumHeight = dp(48)
            minHeight = dp(48)
        }
    }

    private fun makeGhostButton(label: String): Button {
        val bg = roundedBox("#1B1B1F", "#313038", 14)
        return Button(this).apply {
            text = label
            isAllCaps = false
            setTextColor(Color.parseColor(colText))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            background = RippleDrawable(ColorStateList.valueOf(Color.parseColor("#22FFFFFF")), bg, null)
            minimumHeight = dp(44)
            minHeight = dp(44)
        }
    }

    private fun makeOutlineGoldButton(label: String): Button {
        val bg = roundedBox("#171510", colBorderGold, 14)
        return Button(this).apply {
            text = label
            isAllCaps = false
            setTextColor(Color.parseColor(colGoldSoft))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            background = RippleDrawable(ColorStateList.valueOf(Color.parseColor("#22D6B985")), bg, null)
            minimumHeight = dp(44)
            minHeight = dp(44)
        }
    }

    private fun makeSettingRowButton(label: String): Button {
        val bg = roundedBox("#0E0E11", "#28272D", 12)
        return Button(this).apply {
            text = label
            isAllCaps = false
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setPadding(dp(14), dp(8), dp(14), dp(8))
            setTextColor(Color.parseColor(colGoldSoft))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            background = RippleDrawable(ColorStateList.valueOf(Color.parseColor("#22D6B985")), bg, null)
            minimumHeight = dp(44)
            minHeight = dp(44)
        }
    }

    private fun makeCompactAction(label: String, primary: Boolean): Button {
        val bg = if (primary) roundedBox(colGold, colGold, 10) else roundedBox("#1C1C21", "#33323B", 10)
        return Button(this).apply {
            text = label
            isAllCaps = false
            setTextColor(Color.parseColor(if (primary) "#0B0B0C" else colText))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = if (primary) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            background = RippleDrawable(ColorStateList.valueOf(Color.parseColor("#22000000")), bg, null)
            setPadding(dp(16), dp(6), dp(16), dp(6))
            minHeight = dp(38)
            minimumHeight = dp(38)
        }
    }

    private fun makeCompactDanger(label: String): Button {
        val bg = roundedBox("#221416", "#5E2B2F", 10)
        return Button(this).apply {
            text = label
            isAllCaps = false
            setTextColor(Color.parseColor("#F1A0A0"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            background = RippleDrawable(ColorStateList.valueOf(Color.parseColor("#22EF4444")), bg, null)
            setPadding(dp(14), dp(6), dp(14), dp(6))
            minHeight = dp(38)
            minimumHeight = dp(38)
        }
    }

    private fun makeHairline(): View {
        return View(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
            setBackgroundColor(Color.parseColor("#232227"))
        }
    }

    private fun ovalDrawable(fillHex: String): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor(fillHex))
        }
    }

    private fun roundedBox(fillHex: String, strokeHex: String, radiusDp: Int): GradientDrawable {
        return GradientDrawable().apply {
            setColor(Color.parseColor(fillHex))
            setStroke(dp(1), Color.parseColor(strokeHex))
            cornerRadius = dp(radiusDp).toFloat()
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

    companion object {
        private const val KEY_PLAYBACK_GAIN_MB = "playback_loudness_gain_mb"
    }
}
