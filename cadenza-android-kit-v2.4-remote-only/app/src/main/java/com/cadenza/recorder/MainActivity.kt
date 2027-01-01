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
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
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
import android.widget.ProgressBar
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
    private lateinit var meterBar: ProgressBar
    private lateinit var meterText: TextView
    private lateinit var meterContainer: LinearLayout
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
    private var boostingPath: String? = null
    private val uiHandler = Handler(Looper.getMainLooper())
    private var testStopRunnable: Runnable? = null

    private val meterPollRunnable = object : Runnable {
        override fun run() {
            if (RecordingService.isRecording) {
                val rawDb = RecordingService.liveRawDb
                val boostedDb = RecordingService.liveBoostedDb
                val pct = ((boostedDb + 60f) / 60f * 100f).toInt().coerceIn(0, 100)
                meterContainer.visibility = View.VISIBLE
                meterBar.progress = pct
                val verdict = when {
                    rawDb > -22f -> "Strong signal"
                    rawDb > -48f -> "Quiet — Turbo Boost lifting"
                    else -> "Very low (firmware may mute)"
                }
                meterText.text = String.format(
                    Locale.US,
                    "In %.0f dB  →  Out %.0f dB  ·  %s",
                    rawDb,
                    boostedDb,
                    verdict
                )
                uiHandler.postDelayed(this, 120L)
            } else {
                meterContainer.visibility = View.GONE
            }
        }
    }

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
            if (RecordingService.isRecording) {
                uiHandler.removeCallbacks(meterPollRunnable)
                uiHandler.post(meterPollRunnable)
            }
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
            text = "Realme ODialer HD · Free Studio Vault"
            setTextColor(Color.parseColor(colMuted))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(0, dp(2), 0, 0)
        }
        brandCol.addView(brandTitle)
        brandCol.addView(brandSub)

        val versionLabel = TextView(this).apply {
            text = "v2.4 Free"
            setTextColor(Color.parseColor(colGold))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
            background = roundedBox("#171510", colBorderGold, 10)
            setPadding(dp(10), dp(5), dp(10), dp(5))
        }
        headerRow.addView(brandCol)
        headerRow.addView(versionLabel)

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

        // --- Primary Card: Realme / ODialer Crystal-Clear Earpiece (100% Free) ---
        val hdCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBox(colCardGold, colBorderGold, 20)
            val p = dp(18)
            setPadding(p, p, p, p)
        }
        val hdEyebrow = TextView(this).apply {
            text = "REALME EARPIECE HD · 100% FREE"
            setTextColor(Color.parseColor(colGold))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            letterSpacing = 0.08f
            typeface = Typeface.DEFAULT_BOLD
        }
        val hdHeading = TextView(this).apply {
            text = "ODialer Share → Cadenza"
            setTextColor(Color.parseColor(colText))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.SERIF
            setPadding(0, dp(4), 0, dp(6))
        }
        val hdBody = TextView(this).apply {
            text = "On Realme Android 13–15, official ODialer (free on Play Store) records BOTH callers crystal clear on normal earpiece with no announcement.\n\n1. Open ODialer → Recents\n2. Tap the contact → History\n3. Tap Share → choose Cadenza"
            setTextColor(Color.parseColor(colMuted))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setLineSpacing(dp(3).toFloat(), 1f)
            setPadding(0, 0, 0, dp(10))
        }
        val autoBoostSharedSwitch = makeStyledSwitch(
            "Smart auto-boost quiet shared calls",
            prefs.getBoolean(CallStateReceiver.KEY_AUTO_BOOST_SHARED, true)
        ) { checked ->
            prefs.edit().putBoolean(CallStateReceiver.KEY_AUTO_BOOST_SHARED, checked).apply()
        }
        val linkFolderBtn = makeGoldButton("Link Call Folder (Auto-Import)").apply {
            setOnClickListener { openFolderPicker() }
        }
        val syncNowBtn = makeGhostButton("Sync Phone Recordings Now").apply {
            setOnClickListener { runAutoImport(silentIfZero = false) }
        }
        hdCard.addView(hdEyebrow)
        hdCard.addView(hdHeading)
        hdCard.addView(hdBody)
        hdCard.addView(autoBoostSharedSwitch)
        hdCard.addView(linkFolderBtn, marginTop(10))
        hdCard.addView(syncNowBtn, marginTop(8))

        // --- Secondary Card: Turbo VoiceBoost v2.2 (+32 dB) + Live Signal Meter ---
        val recorderCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBox(colCard, colBorder, 20)
            val p = dp(18)
            setPadding(p, p, p, p)
        }
        val recEyebrow = TextView(this).apply {
            text = "TURBO VOICEBOOST v2.3 · +32 dB GAIN"
            setTextColor(Color.parseColor(colDim))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            letterSpacing = 0.08f
            typeface = Typeface.DEFAULT_BOLD
        }
        val recHeading = TextView(this).apply {
            text = "Direct Call Controls"
            setTextColor(Color.parseColor(colText))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.SERIF
            setPadding(0, dp(4), 0, dp(10))
        }

        // Live signal strength meter (visible while recording or running Live Signal Check)
        meterContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBox("#0E0E11", colBorderGold, 12)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            visibility = View.GONE
        }
        meterBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            progressTintList = ColorStateList.valueOf(Color.parseColor(colGold))
            progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor("#26252B"))
        }
        meterText = TextView(this).apply {
            text = "Measuring live signal…"
            setTextColor(Color.parseColor(colGoldSoft))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
            setPadding(0, dp(6), 0, 0)
        }
        meterContainer.addView(meterBar)
        meterContainer.addView(meterText)

        val autoRecordSwitch = makeStyledSwitch(
            "Auto-record every call",
            prefs.getBoolean(CallStateReceiver.KEY_AUTO_RECORD, true)
        ) { checked ->
            prefs.edit().putBoolean(CallStateReceiver.KEY_AUTO_RECORD, checked).apply()
        }

        val incomingOnlySwitch = makeStyledSwitch(
            "Only record incoming calls (skip dialed)",
            prefs.getBoolean(CallStateReceiver.KEY_INCOMING_ONLY, false)
        ) { checked ->
            prefs.edit().putBoolean(CallStateReceiver.KEY_INCOMING_ONLY, checked).apply()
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
        testMicButton = makeGhostButton("Live Signal Check (6s)").apply {
            setOnClickListener { runLiveSignalCheck() }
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
        quickRow.addView(testMicButton, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.3f).apply {
            rightMargin = dp(5)
        })
        quickRow.addView(testNotifButton, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.9f).apply {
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
        recorderCard.addView(meterContainer, marginTop(4))
        recorderCard.addView(autoRecordSwitch, marginTop(6))
        recorderCard.addView(incomingOnlySwitch)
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

        // --- Vault Section ---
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
            text = "Tap Boost on quiet clips"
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

        handleIncomingShareIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingShareIntent(intent)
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
        if (RecordingService.isRecording) {
            uiHandler.removeCallbacks(meterPollRunnable)
            uiHandler.post(meterPollRunnable)
        }
    }

    override fun onStop() {
        super.onStop()
        uiHandler.removeCallbacks(meterPollRunnable)
        try {
            unregisterReceiver(stateReceiver)
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        testStopRunnable?.let { uiHandler.removeCallbacks(it) }
        uiHandler.removeCallbacks(meterPollRunnable)
        stopPlayback()
        super.onDestroy()
    }

    private fun extractSharedUris(intent: Intent): List<Uri> {
        val uris = LinkedHashSet<Uri>()
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val streamUri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                if (streamUri != null) uris.add(streamUri)
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val list: ArrayList<Uri>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                }
                list?.forEach { uris.add(it) }
            }
        }
        // ColorOS / Realme UI often delivers shared URIs inside ClipData instead of EXTRA_STREAM
        intent.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i)?.uri?.let { uris.add(it) }
            }
        }
        return uris.toList()
    }

    private fun handleIncomingShareIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.action != Intent.ACTION_SEND && intent.action != Intent.ACTION_SEND_MULTIPLE) return

        val sharedUris = extractSharedUris(intent)
        if (sharedUris.isEmpty()) return

        // Clear action so rotating the screen won't re-import twice
        intent.action = Intent.ACTION_MAIN
        val autoBoost = getSharedPreferences(CallStateReceiver.PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(CallStateReceiver.KEY_AUTO_BOOST_SHARED, true)

        Toast.makeText(
            this,
            if (sharedUris.size == 1) "Importing ODialer call…" else "Importing ${sharedUris.size} calls…",
            Toast.LENGTH_SHORT
        ).show()

        Thread {
            val outDir = DialerImportHelper.getRecordingsDir(this)
            var importedCount = 0
            var boostedCount = 0

            for (uri in sharedUris) {
                val saved = DialerImportHelper.importFromSharedUri(this, uri) ?: continue
                importedCount++
                if (autoBoost) {
                    val peakDb = OfflineAudioBooster.measurePeakDb(saved)
                    if (peakDb < -18f) {
                        val boosted = OfflineAudioBooster.boostFileToNewCopy(saved, outDir, maxGain = 32.0f)
                        if (boosted != null) boostedCount++
                    }
                }
            }

            uiHandler.post {
                val msg = when {
                    importedCount == 0 -> "Could not read shared audio file — try Share again."
                    boostedCount > 0 -> "Imported $importedCount HD call(s) & auto-boosted $boostedCount quiet clip(s)!"
                    autoBoost -> "Imported $importedCount crystal-clear HD call(s) (already loud)!"
                    else -> "Imported $importedCount HD call(s) from Share!"
                }
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                refreshRecordings()
            }
        }.start()
    }

    private fun openFolderPicker() {
        AlertDialog.Builder(this)
            .setTitle("Link Phone Call Folder")
            .setMessage("On Realme UI:\n• Official ODialer saves files in a protected system folder — simply open ODialer → Call History → Share → Cadenza for instant HD import!\n\nOr pick any accessible call folder:\n• Samsung: Recordings → Call\n• Xiaomi/Redmi: MIUI → sound_recorder → call_rec\n• Older Oppo/Realme: Music → Recordings → Call Recordings")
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
                        "No new files found. On Realme ODialer, tap Share → Cadenza on any call!",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }.start()
    }

    private fun runLiveSignalCheck() {
        if (!hasPermission(Manifest.permission.RECORD_AUDIO)) {
            requestAllPermissions()
            return
        }
        if (RecordingService.isRecording) {
            Toast.makeText(this, "Stop current recording first.", Toast.LENGTH_SHORT).show()
            return
        }
        testStopRunnable?.let { uiHandler.removeCallbacks(it) }
        Toast.makeText(this, "Speak softly or play voice — watching live dB meter…", Toast.LENGTH_LONG).show()
        val startIntent = Intent(this, RecordingService::class.java).apply {
            action = RecordingService.ACTION_START
            putExtra(RecordingService.EXTRA_IS_DIAGNOSTIC, true)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(startIntent)
        } else {
            startService(startIntent)
        }
        testMicButton.isEnabled = false
        testMicButton.text = "Testing (6s)…"
        meterContainer.visibility = View.VISIBLE
        uiHandler.removeCallbacks(meterPollRunnable)
        uiHandler.postDelayed(meterPollRunnable, 200L)

        val stopRun = Runnable {
            testStopRunnable = null
            val peak = RecordingService.peakRawDb
            if (RecordingService.isRecording) {
                val stopIntent = Intent(this, RecordingService::class.java).apply {
                    action = RecordingService.ACTION_STOP
                }
                startService(stopIntent)
            }
            testMicButton.isEnabled = true
            testMicButton.text = "Live Signal Check (6s)"
            val summary = when {
                peak > -22f -> String.format(Locale.US, "Strong audio (peak %.0f dB)!", peak)
                peak > -48f -> String.format(Locale.US, "Quiet signal (%.0f dB) — Turbo Boost applied!", peak)
                else -> "Blocked or very silent! Try Audio Source → Camcorder Mic, or use ODialer → Share → Cadenza."
            }
            Toast.makeText(this, summary, Toast.LENGTH_LONG).show()
        }
        testStopRunnable = stopRun
        uiHandler.postDelayed(stopRun, 6000L)
    }

    private fun boostSavedFilePermanently(file: File) {
        if (boostingPath != null) return
        Thread {
            val ch = OfflineAudioBooster.getChannelCount(file)
            uiHandler.post {
                if (ch >= 2) {
                    val options = arrayOf(
                        "Second Person — Left Channel Only (+Boost)",
                        "Second Person — Right Channel Only (+Boost)",
                        "Boost Both Channels"
                    )
                    AlertDialog.Builder(this)
                        .setTitle("Isolate Caller Voice (Stereo File)")
                        .setItems(options) { _, which ->
                            val mode = when (which) {
                                0 -> OfflineAudioBooster.ChannelMode.LEFT_ONLY
                                1 -> OfflineAudioBooster.ChannelMode.RIGHT_ONLY
                                else -> OfflineAudioBooster.ChannelMode.BOTH
                            }
                            executeBoost(file, mode, isStereo = true)
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                } else {
                    executeBoost(file, OfflineAudioBooster.ChannelMode.BOTH, isStereo = false)
                }
            }
        }.start()
    }

    private fun executeBoost(
        file: File,
        channelMode: OfflineAudioBooster.ChannelMode,
        isStereo: Boolean
    ) {
        if (boostingPath != null) return
        boostingPath = file.absolutePath
        refreshRecordings()
        val startMsg = when (channelMode) {
            OfflineAudioBooster.ChannelMode.LEFT_ONLY -> "Saving Left channel only (+Boost)…"
            OfflineAudioBooster.ChannelMode.RIGHT_ONLY -> "Saving Right channel only (+Boost)…"
            OfflineAudioBooster.ChannelMode.BOTH -> "Boosting audio permanently…"
        }
        Toast.makeText(this, startMsg, Toast.LENGTH_SHORT).show()

        Thread {
            val outDir = DialerImportHelper.getRecordingsDir(this)
            val result = OfflineAudioBooster.boostFileToNewCopy(
                file,
                outDir,
                maxGain = 32.0f,
                channelMode = channelMode
            )
            uiHandler.post {
                boostingPath = null
                val msg = when {
                    result == null -> "Could not process this audio format."
                    channelMode != OfflineAudioBooster.ChannelMode.BOTH ->
                        "Saved isolated single-caller copy! (If that's your voice, pick the other L/R channel.)"
                    !isStereo ->
                        "Boosted copy saved! (This file is mono/mixed, so both voices share 1 track.)"
                    else ->
                        "Boosted copy saved! Tap Play on the new clip."
                }
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                refreshRecordings()
            }
        }.start()
    }

    private fun boostButtonText(prefs: android.content.SharedPreferences): String {
        val label = when (prefs.getString(CallStateReceiver.KEY_BOOST_LEVEL, CallStateReceiver.BOOST_TURBO)) {
            CallStateReceiver.BOOST_NORMAL -> "Normal (+12 dB)"
            CallStateReceiver.BOOST_HIGH -> "High (+20 dB)"
            CallStateReceiver.BOOST_MAX -> "MAX (+26 dB)"
            else -> "TURBO (+32 dB · Realme)"
        }
        return "VoiceBoost Gain:  $label"
    }

    private fun cycleBoostLevel(prefs: android.content.SharedPreferences) {
        val order = listOf(
            CallStateReceiver.BOOST_TURBO,
            CallStateReceiver.BOOST_MAX,
            CallStateReceiver.BOOST_HIGH,
            CallStateReceiver.BOOST_NORMAL
        )
        val current = prefs.getString(CallStateReceiver.KEY_BOOST_LEVEL, CallStateReceiver.BOOST_TURBO)
            ?: CallStateReceiver.BOOST_TURBO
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
            CallStateReceiver.MODE_REMOTE_ONLY -> "Second Person Only (VOICE_DOWNLINK)"
            CallStateReceiver.MODE_CAMCORDER -> "Camcorder Mic (Try on Realme)"
            CallStateReceiver.MODE_UNPROCESSED -> "Unprocessed"
            CallStateReceiver.MODE_VOICE_RECOGNITION -> "Speaker Mode (Voice Rec)"
            CallStateReceiver.MODE_VOICE_CALL -> "Direct Line (VOICE_CALL)"
            CallStateReceiver.MODE_MIC -> "Raw Mic"
            else -> "Auto (Best)"
        }
        return "Audio Source:  $label"
    }

    private fun cycleAudioMode(prefs: android.content.SharedPreferences) {
        val order = listOf(
            CallStateReceiver.MODE_AUTO,
            CallStateReceiver.MODE_REMOTE_ONLY,
            CallStateReceiver.MODE_CAMCORDER,
            CallStateReceiver.MODE_VOICE_RECOGNITION,
            CallStateReceiver.MODE_UNPROCESSED,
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
        if (RecordingService.isRecording) {
            testStopRunnable?.let { uiHandler.removeCallbacks(it) }
            testStopRunnable = null
            testMicButton.isEnabled = true
            testMicButton.text = "Live Signal Check (6s)"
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
                text = "Share any ODialer call here or run Live Signal Check (6s)."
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
            val isBoostedCopy = file.nameWithoutExtension.contains("_boosted", ignoreCase = true)
            val isThisPlaying = playingFilePath == file.absolutePath
            val isThisBoosting = boostingPath == file.absolutePath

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
            val isIsolatedCaller = file.nameWithoutExtension.contains("_callerL", ignoreCase = true) ||
                file.nameWithoutExtension.contains("_callerR", ignoreCase = true)
            val tagText = when {
                isIsolatedCaller -> "CALLER"
                isDialerHd -> "HD"
                isBoostedCopy -> "BOOST+"
                else -> "Boost"
            }
            val tagView = TextView(this).apply {
                text = tagText
                setTextColor(Color.parseColor(if (isIsolatedCaller || isDialerHd || isBoostedCopy) colGold else colMuted))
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
            val boostBtn = makeCompactAction(if (isThisBoosting) "…" else "Boost", primary = false).apply {
                isEnabled = !isThisBoosting && boostingPath == null
                setOnClickListener { boostSavedFilePermanently(file) }
            }
            val shareBtn = makeCompactAction("Share", primary = false).apply {
                setOnClickListener { shareFile(file) }
            }
            val deleteBtn = makeCompactDanger("Del").apply {
                setOnClickListener { confirmDeleteFile(file) }
            }

            actionsRow.addView(playBtn)
            actionsRow.addView(boostBtn, marginLeft(6))
            actionsRow.addView(shareBtn, marginLeft(6))
            actionsRow.addView(deleteBtn, marginLeft(6))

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
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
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
            setPadding(dp(13), dp(6), dp(13), dp(6))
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
            setPadding(dp(12), dp(6), dp(12), dp(6))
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
