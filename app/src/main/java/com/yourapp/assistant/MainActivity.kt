package com.yourapp.assistant

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.app.Dialog
import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    companion object {
        private const val REQ_PERMS = 101
    }

    private lateinit var tvStatus: TextView
    private lateinit var chatContainer: LinearLayout
    private lateinit var chatScroll: ScrollView
    private lateinit var btnTalk: TextView
    private lateinit var orbRing: View
    private lateinit var btnHdVoice: TextView
    private lateinit var btnSettings: TextView
    private lateinit var chipRow: LinearLayout
    private lateinit var etMessage: EditText
    private lateinit var btnSend: TextView

    private var speechRecognizer: SpeechRecognizer? = null
    private var pulseAnim: ObjectAnimator? = null
    private var langIndex = 0
    private val langs = listOf(
        Pair("en-IN", "English (IN)"),
        Pair("hi-IN", "Hindi (IN)"),
        Pair("mr-IN", "Marathi (IN)")
    )
    private val speedOptions = listOf(0.85f, 1.0f, 1.15f, 1.3f)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        chatContainer = findViewById(R.id.chatContainer)
        chatScroll = findViewById(R.id.chatScroll)
        btnTalk = findViewById(R.id.btnTalk)
        orbRing = findViewById(R.id.orbRing)
        btnHdVoice = findViewById(R.id.btnHdVoice)
        btnSettings = findViewById(R.id.btnSettings)
        chipRow = findViewById(R.id.chipRow)
        etMessage = findViewById(R.id.etMessage)
        btnSend = findViewById(R.id.btnSend)

        requestNeededPermissions()
        setupChips()

        AssistantBrain.init(this)
        langIndex = langs.indexOfFirst { it.first == AssistantBrain.currentMicLang }.coerceAtLeast(0)

        AssistantBrain.onLogUpdate = { line ->
            runOnUiThread {
                val nick = VoiceMatchManager.getNickname(this)
                val isUser = line.startsWith("You:")
                val clean = line.removePrefix("You:").removePrefix("$nick:").removePrefix("Bestie:").trim()
                if (clean.isNotEmpty()) addBubble(isUser, clean)
            }
        }
        AssistantBrain.onSpeakDone = {
            runOnUiThread {
                stopOrbPulse()
                tvStatus.text = "● Ready"
            }
        }

        setupSpeechRecognizer()
        refreshHdButton()

        btnHdVoice.setOnClickListener {
            val langKey = OfflineVoiceEngine.normalizeLang(AssistantBrain.currentMicLang)
            if (OfflineVoiceEngine.isModelInstalled(this, langKey)) {
                val sample = if (langKey == "hi") "नमस्ते! मेरी नई एचडी आवाज़ अब चालू है।" else "Hey! My HD neural voice is active."
                OfflineVoiceEngine.speak(this, sample, langKey, AssistantBrain.voiceSpeed) {}
                Toast.makeText(this, "HD Voice is active!", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (OfflineVoiceEngine.isDownloading) {
                Toast.makeText(this, "HD Voice is downloading...", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            btnHdVoice.text = "Downloading…"
            tvStatus.text = "Downloading HD voice..."
            OfflineVoiceEngine.downloadVoice(
                context = this,
                langKey = langKey,
                onProgress = { msg -> tvStatus.text = msg },
                onComplete = { ok, msg ->
                    refreshHdButton()
                    tvStatus.text = if (ok) "● HD Voice ready" else "● Ready"
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                    if (ok) {
                        val sample = if (langKey == "hi") "नमस्ते! अब मैं अपनी नई आवाज़ में बोल रही हूँ।" else "Hey bestie! My new HD voice is ready."
                        OfflineVoiceEngine.speak(this, sample, langKey, AssistantBrain.voiceSpeed) {}
                    }
                }
            )
        }

        btnSettings.setOnClickListener { showSettingsDialog() }

        btnTalk.setOnClickListener {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                requestNeededPermissions()
            } else {
                startListening()
            }
        }
        btnSend.setOnClickListener { sendTypedMessage() }
        etMessage.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) { sendTypedMessage(); true } else false
        }

        handleIncomingIntent(intent)
    }

    private fun showSettingsDialog() {
        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val outerScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.dialog_surface)
            setPadding(44, 40, 44, 34)
        }

        val title = TextView(this).apply {
            text = "${VoiceMatchManager.getNickname(this@MainActivity)} Settings"
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 18f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, 0, 0, 20)
        }
        container.addView(title)

        fun addRow(labelText: String, valueText: String, onClick: (TextView) -> Unit) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.pill_glass)
                setPadding(34, 22, 34, 22)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 14 }
            }
            val label = TextView(this).apply {
                text = labelText
                setTextColor(Color.parseColor("#E2E8F0"))
                textSize = 14f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val value = TextView(this).apply {
                text = valueText
                setTextColor(Color.parseColor("#7DD3FC"))
                textSize = 13f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            }
            row.addView(label)
            row.addView(value)
            row.setOnClickListener { onClick(value) }
            container.addView(row)
        }

        // 1. Custom Nickname
        addRow("Assistant Nickname", VoiceMatchManager.getNickname(this)) { valueView ->
            showNicknameDialog { newNick ->
                valueView.text = newNick
                title.text = "$newNick Settings"
                AssistantAccessibilityService.instance?.showIslandStatus("✦ $newNick", 1600L)
            }
        }

        // 2. Persona / Vibe
        addRow("Persona / Vibe", AssistantBrain.personaName) { valueView ->
            val idx = AssistantBrain.PERSONAS.indexOfFirst { it.first == AssistantBrain.personaName }.coerceAtLeast(0)
            val next = AssistantBrain.PERSONAS[(idx + 1) % AssistantBrain.PERSONAS.size].first
            AssistantBrain.setPersona(this, next)
            valueView.text = next
        }

        // 3. Language
        addRow("Language", langs[langIndex].second) { valueView ->
            langIndex = (langIndex + 1) % langs.size
            AssistantBrain.setLanguage(this, langs[langIndex].first)
            valueView.text = langs[langIndex].second
            refreshHdButton()
            Toast.makeText(this, "Language: ${langs[langIndex].second}", Toast.LENGTH_SHORT).show()
        }

        // 4. Voice Mode (HD Neural vs Instant TTS)
        addRow("Voice Mode", if (AssistantBrain.useHdVoice) "HD Neural" else "Instant TTS") { valueView ->
            val next = !AssistantBrain.useHdVoice
            AssistantBrain.setUseHdVoice(this, next)
            valueView.text = if (next) "HD Neural" else "Instant TTS"
        }

        // 5. Voice Speed
        addRow("Voice Speed", "${AssistantBrain.voiceSpeed}x") { valueView ->
            val idx = speedOptions.indexOfFirst { it == AssistantBrain.voiceSpeed }.coerceAtLeast(1)
            val next = speedOptions[(idx + 1) % speedOptions.size]
            AssistantBrain.setVoiceSpeed(this, next)
            valueView.text = "${next}x"
        }

        // 6. Wake Mode
        val wakeNow = AssistantAccessibilityService.instance?.wakeMode == true
        val nickNow = VoiceMatchManager.getNickname(this)
        addRow("Wake Mode ('Hey $nickNow')", if (wakeNow) "ON" else "OFF") { valueView ->
            val s = AssistantAccessibilityService.instance
            if (s != null) {
                val on = s.toggleWakeMode()
                valueView.text = if (on) "ON" else "OFF"
            } else {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                Toast.makeText(this, "Enable 'My AI Bestie' in Accessibility first", Toast.LENGTH_LONG).show()
            }
        }

        // 7. Voice Match
        val vmNow = VoiceMatchManager.isEnrolled(this)
        addRow("Voice Match", if (vmNow) "Enrolled ✓" else "Tap to Setup") {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                requestNeededPermissions()
                return@addRow
            }
            dialog.dismiss()
            val nick = VoiceMatchManager.getNickname(this)
            if (!VoiceMatchManager.isEnrolled(this)) {
                tvStatus.text = "Speak 'Hey $nick' (2.6s)..."
                VoiceMatchManager.enroll(this) { ok, msg ->
                    tvStatus.text = if (ok) "● Voice Match ON" else "● Ready"
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                }
            } else {
                tvStatus.text = "Testing Voice Match (1.8s)..."
                VoiceMatchManager.verifyNow(this) { matched, pct, msg ->
                    tvStatus.text = if (matched) "● Matched ($pct%)" else "● No match ($pct%)"
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                }
            }
        }

        // 8. Dynamic Island Overlay
        val islandNow = AssistantAccessibilityService.instance?.isBubbleVisible == true
        addRow("Dynamic Island", if (islandNow) "ON" else "OFF") { valueView ->
            val s = AssistantAccessibilityService.instance
            if (s != null) {
                val next = !s.isBubbleVisible
                s.setBubbleVisible(next)
                valueView.text = if (next) "ON" else "OFF"
            } else {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                Toast.makeText(this, "Enable 'My AI Bestie' in Accessibility", Toast.LENGTH_LONG).show()
            }
        }

        // 9. Saved Reminders List
        val remCount = ReminderScheduler.getAll(this).size
        addRow("Saved Reminders", "$remCount active ↗") {
            showRemindersDialog()
        }

        // 10. Default Digital Assistant
        addRow("Default Assistant", "Open ↗") {
            try {
                startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
            }
        }

        // 11. Accessibility Permissions
        addRow("Accessibility Service", "Open ↗") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        // 12. Memory / Incognito
        addRow("Memory", if (AssistantBrain.incognitoMode) "Incognito" else "ON") { valueView ->
            AssistantBrain.incognitoMode = !AssistantBrain.incognitoMode
            valueView.text = if (AssistantBrain.incognitoMode) "Incognito" else "ON"
        }

        val closeBtn = TextView(this).apply {
            text = "Close"
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 14f
            setPadding(0, 14, 0, 2)
            setOnClickListener { dialog.dismiss() }
        }
        container.addView(closeBtn)

        outerScroll.addView(container)
        dialog.setContentView(outerScroll)
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.90).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        dialog.show()
    }

    private fun showNicknameDialog(onSaved: (String) -> Unit) {
        val d = Dialog(this)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        d.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.dialog_surface)
            setPadding(44, 38, 44, 32)
        }
        val title = TextView(this).apply {
            text = "Set Assistant Nickname"
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 16f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, 0, 0, 18)
        }
        val input = EditText(this).apply {
            setText(VoiceMatchManager.getNickname(this@MainActivity))
            hint = "e.g. Bestie, Maya, Jarvis"
            setTextColor(Color.parseColor("#F8FAFC"))
            setHintTextColor(Color.parseColor("#64748B"))
            setBackgroundResource(R.drawable.pill_glass)
            setPadding(32, 22, 32, 22)
        }
        val saveBtn = TextView(this).apply {
            text = "Save Nickname"
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#0D0F14"))
            textSize = 14f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setBackgroundResource(R.drawable.btn_send_circle)
            setPadding(0, 22, 0, 22)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 20 }
            setOnClickListener {
                val chosen = input.text.toString().trim().ifEmpty { "Bestie" }
                VoiceMatchManager.setNickname(this@MainActivity, chosen)
                onSaved(chosen)
                Toast.makeText(this@MainActivity, "Wake name set to 'Hey $chosen'", Toast.LENGTH_SHORT).show()
                d.dismiss()
            }
        }
        box.addView(title)
        box.addView(input)
        box.addView(saveBtn)
        d.setContentView(box)
        d.window?.setLayout((resources.displayMetrics.widthPixels * 0.86).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
        d.show()
    }

    private fun showRemindersDialog() {
        val d = Dialog(this)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        d.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.dialog_surface)
            setPadding(44, 38, 44, 32)
        }
        val title = TextView(this).apply {
            text = "Saved Reminders"
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 16f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, 0, 0, 18)
        }
        box.addView(title)

        val listContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun populate() {
            listContainer.removeAllViews()
            val items = ReminderScheduler.getAll(this)
            if (items.isEmpty()) {
                val empty = TextView(this).apply {
                    text = "No upcoming reminders yet."
                    setTextColor(Color.parseColor("#94A3B8"))
                    textSize = 13f
                    setPadding(0, 12, 0, 12)
                }
                listContainer.addView(empty)
            } else {
                for (item in items) {
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setBackgroundResource(R.drawable.pill_glass)
                        setPadding(28, 20, 24, 20)
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = 12 }
                    }
                    val info = TextView(this).apply {
                        text = "${item.timeLabel}\n${item.message}"
                        setTextColor(Color.parseColor("#E2E8F0"))
                        textSize = 13f
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    }
                    val del = TextView(this).apply {
                        text = "Delete"
                        setTextColor(Color.parseColor("#FCA5A5"))
                        textSize = 12f
                        setTypeface(typeface, android.graphics.Typeface.BOLD)
                        setPadding(20, 10, 8, 10)
                        setOnClickListener {
                            ReminderScheduler.delete(this@MainActivity, item.id)
                            populate()
                        }
                    }
                    row.addView(info)
                    row.addView(del)
                    listContainer.addView(row)
                }
            }
        }
        populate()
        box.addView(listContainer)

        val close = TextView(this).apply {
            text = "Close"
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 14f
            setPadding(0, 16, 0, 2)
            setOnClickListener { d.dismiss() }
        }
        box.addView(close)

        d.setContentView(box)
        d.window?.setLayout((resources.displayMetrics.widthPixels * 0.88).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
        d.show()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent?.getBooleanExtra("unlock_and_run", false) == true) {
            intent.removeExtra("unlock_and_run")
            val km = getSystemService(KEYGUARD_SERVICE) as? KeyguardManager
            if (km != null && km.isKeyguardLocked && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                    override fun onDismissSucceeded() {
                        AppLauncher.runPendingUnlockAction()
                    }
                })
            } else {
                AppLauncher.runPendingUnlockAction()
            }
            return
        }
        if (intent?.action == Intent.ACTION_ASSIST) {
            val s = AssistantAccessibilityService.instance
            if (s != null) {
                s.startOverlayListening()
                moveTaskToBack(true)
            } else {
                btnTalk.postDelayed({ btnTalk.performClick() }, 300)
            }
        }
    }

    private fun requestNeededPermissions() {
        val perms = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.CALL_PHONE
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), REQ_PERMS)
        }
    }

    private fun setupChips() {
        listOf("Morning briefing", "Flashlight on", "Play Kesariya on YouTube", "Battery check", "Flirt with me").forEach { label ->
            val c = TextView(this).apply {
                text = label
                setTextColor(Color.parseColor("#CBD5E1"))
                textSize = 12f
                setBackgroundResource(R.drawable.pill_glass)
                setPadding(32, 14, 32, 14)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = 14 }
                setOnClickListener {
                    tvStatus.text = "Thinking..."
                    startOrbPulse()
                    AssistantBrain.askAndAct(this@MainActivity, label)
                }
            }
            chipRow.addView(c)
        }
    }

    private fun sendTypedMessage() {
        val text = etMessage.text.toString().trim()
        if (text.isEmpty()) return
        etMessage.setText("")
        tvStatus.text = "Thinking..."
        startOrbPulse()
        AssistantBrain.askAndAct(this, text)
    }

    private fun addBubble(isUser: Boolean, text: String) {
        val tv = TextView(this).apply {
            this.text = text
            setTextColor(Color.parseColor(if (isUser) "#F8FAFC" else "#E2E8F0"))
            textSize = 14f
            setBackgroundResource(if (isUser) R.drawable.bubble_user else R.drawable.bubble_bestie)
            setPadding(36, 24, 36, 24)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = if (isUser) Gravity.END else Gravity.START
                topMargin = 10
                bottomMargin = 6
                if (isUser) marginStart = 84 else marginEnd = 84
            }
        }
        chatContainer.addView(tv)
        chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun startOrbPulse() {
        if (pulseAnim == null) {
            pulseAnim = ObjectAnimator.ofPropertyValuesHolder(
                orbRing,
                PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.25f),
                PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.25f),
                PropertyValuesHolder.ofFloat(View.ALPHA, 0.9f, 0.25f)
            ).apply {
                duration = 750
                repeatCount = ObjectAnimator.INFINITE
                repeatMode = ObjectAnimator.REVERSE
            }
        }
        if (pulseAnim?.isRunning != true) pulseAnim?.start()
    }

    private fun stopOrbPulse() {
        pulseAnim?.cancel()
        orbRing.scaleX = 1f; orbRing.scaleY = 1f; orbRing.alpha = 0.8f
    }

    private fun setupSpeechRecognizer() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) return
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
        speechRecognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(p: Bundle?) { tvStatus.text = "Listening..."; startOrbPulse() }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(r: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() { tvStatus.text = "Thinking..." }
            override fun onError(e: Int) { stopOrbPulse(); tvStatus.text = "Tap mic again!" }
            override fun onResults(results: Bundle?) {
                val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (!spoken.isNullOrEmpty()) AssistantBrain.askAndAct(this@MainActivity, spoken)
                else { stopOrbPulse(); tvStatus.text = "● Ready" }
            }
            override fun onPartialResults(p: Bundle?) {}
            override fun onEvent(e: Int, p: Bundle?) {}
        })
    }

    private fun startListening() {
        AssistantBrain.stopSpeaking()
        try {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, AssistantBrain.currentMicLang)
            }
            speechRecognizer?.startListening(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "Speech recognition unavailable", Toast.LENGTH_SHORT).show()
        }
    }

    private fun refreshHdButton() {
        val langKey = OfflineVoiceEngine.normalizeLang(AssistantBrain.currentMicLang)
        val installed = OfflineVoiceEngine.isModelInstalled(this, langKey)
        if (installed) {
            btnHdVoice.text = "HD Voice ✓"
            btnHdVoice.setTextColor(Color.parseColor("#6EE7B7"))
        } else {
            btnHdVoice.text = "HD Voice ↓"
            btnHdVoice.setTextColor(Color.parseColor("#7DD3FC"))
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        pulseAnim?.cancel()
        try { speechRecognizer?.destroy() } catch (_: Exception) {}
        AssistantBrain.stopSpeaking()
    }
}
