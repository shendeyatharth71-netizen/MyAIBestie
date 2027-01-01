package com.yourapp.assistant

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.app.Dialog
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
        AssistantBrain.onLogUpdate = { line ->
            runOnUiThread {
                val isUser = line.startsWith("You:")
                val clean = line.removePrefix("You:").removePrefix("Bestie:").trim()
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
                OfflineVoiceEngine.speak(this, sample, langKey) {}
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
                        OfflineVoiceEngine.speak(this, sample, langKey) {}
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

        handleAssistIntent(intent)
    }

    private fun showSettingsDialog() {
        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.dialog_surface)
            setPadding(48, 44, 48, 40)
        }

        val title = TextView(this).apply {
            text = "Bestie Settings"
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 18f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, 0, 0, 24)
        }
        container.addView(title)

        fun addRow(labelText: String, valueText: String, onClick: (TextView) -> Unit) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.pill_glass)
                setPadding(36, 26, 36, 26)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 16 }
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

        // 1. Language
        addRow("Language", langs[langIndex].second) { valueView ->
            langIndex = (langIndex + 1) % langs.size
            AssistantBrain.currentMicLang = langs[langIndex].first
            valueView.text = langs[langIndex].second
            refreshHdButton()
            Toast.makeText(this, "Language: ${langs[langIndex].second}", Toast.LENGTH_SHORT).show()
        }

        // 2. Wake Mode (Hey Bestie)
        val wakeNow = AssistantAccessibilityService.instance?.wakeMode == true
        addRow("Wake Mode ('Hey Bestie')", if (wakeNow) "ON" else "OFF") { valueView ->
            val s = AssistantAccessibilityService.instance
            if (s != null) {
                val on = s.toggleWakeMode()
                valueView.text = if (on) "ON" else "OFF"
            } else {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                Toast.makeText(this, "Enable 'My AI Bestie' in Accessibility first", Toast.LENGTH_LONG).show()
            }
        }

        // 3. Voice Match
        val vmNow = VoiceMatchManager.isEnrolled(this)
        addRow("Voice Match", if (vmNow) "Enrolled ✓" else "Tap to Setup") { valueView ->
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                requestNeededPermissions()
                return@addRow
            }
            dialog.dismiss()
            if (!VoiceMatchManager.isEnrolled(this)) {
                tvStatus.text = "Speak 'Hey Bestie' (2.6s)..."
                VoiceMatchManager.enroll(this) { ok, msg ->
                    tvStatus.text = if (ok) "● Voice Match ON" else "● Ready"
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                }
            } else {
                tvStatus.text = "Testing Voice Match (2.2s)..."
                VoiceMatchManager.verifyNow(this) { matched, pct, msg ->
                    tvStatus.text = if (matched) "● Matched ($pct%)" else "● No match ($pct%)"
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                }
            }
        }

        // 4. Floating Orb
        val orbNow = AssistantAccessibilityService.instance?.isBubbleVisible == true
        addRow("Floating Orb", if (orbNow) "ON" else "OFF") { valueView ->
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

        // 5. Default Digital Assistant
        addRow("Default Assistant", "Open ↗") {
            try {
                startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
            }
        }

        // 6. Accessibility Permissions
        addRow("Accessibility Service", "Open ↗") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        // 7. Memory / Incognito
        addRow("Memory", if (AssistantBrain.incognitoMode) "Incognito" else "ON") { valueView ->
            AssistantBrain.incognitoMode = !AssistantBrain.incognitoMode
            valueView.text = if (AssistantBrain.incognitoMode) "Incognito" else "ON"
        }

        val closeBtn = TextView(this).apply {
            text = "Close"
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 14f
            setPadding(0, 18, 0, 4)
            setOnClickListener { dialog.dismiss() }
        }
        container.addView(closeBtn)

        dialog.setContentView(container)
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.90).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        dialog.show()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleAssistIntent(intent)
    }

    private fun handleAssistIntent(intent: Intent?) {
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
        listOf("Pause music", "Next song", "Remind me 10 AM meeting", "Flirt with me").forEach { label ->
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
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, AssistantBrain.currentMicLang)
        }
        speechRecognizer?.startListening(intent)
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
        speechRecognizer?.destroy()
        AssistantBrain.stopSpeaking()
    }
}
