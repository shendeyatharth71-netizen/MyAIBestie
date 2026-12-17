package com.yourapp.assistant

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.View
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
    private lateinit var btnLang: TextView
    private lateinit var btnIncognito: TextView
    private lateinit var btnWake: TextView
    private lateinit var btnAccessibility: TextView
    private lateinit var chipRow: LinearLayout
    private lateinit var etMessage: EditText
    private lateinit var btnSend: TextView

    private var speechRecognizer: SpeechRecognizer? = null
    private var pulseAnim: ObjectAnimator? = null
    private var langIndex = 0
    private val langs = listOf(Pair("en-IN", "EN"), Pair("hi-IN", "HI"), Pair("mr-IN", "MR"))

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
        btnLang = findViewById(R.id.btnLang)
        btnIncognito = findViewById(R.id.btnIncognito)
        btnWake = findViewById(R.id.btnWake)
        btnAccessibility = findViewById(R.id.btnAccessibility)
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
                tvStatus.text = "● Ready for you"
            }
        }

        setupSpeechRecognizer()

        btnLang.setOnClickListener {
            langIndex = (langIndex + 1) % langs.size
            AssistantBrain.currentMicLang = langs[langIndex].first
            btnLang.text = langs[langIndex].second
        }
        btnIncognito.setOnClickListener {
            AssistantBrain.incognitoMode = !AssistantBrain.incognitoMode
            btnIncognito.text = if (AssistantBrain.incognitoMode) "Anon" else "Mem"
        }
        btnWake.setOnClickListener {
            val s = AssistantAccessibilityService.instance
            if (s != null) {
                val on = s.toggleWakeMode()
                btnWake.text = if (on) "Wake: ON" else "Wake"
            } else {
                Toast.makeText(this, "Enable Accessibility first (long-press Orb)", Toast.LENGTH_LONG).show()
            }
        }
        btnAccessibility.setOnLongClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            true
        }
        btnAccessibility.setOnClickListener {
            val s = AssistantAccessibilityService.instance
            if (s != null) {
                val next = !s.isBubbleVisible
                s.setBubbleVisible(next)
                btnAccessibility.text = if (next) "Orb: ON" else "Orb"
            } else {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                Toast.makeText(this, "Enable 'My AI Bestie' in Accessibility", Toast.LENGTH_LONG).show()
            }
        }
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
        listOf("Pause music", "Next song", "Remind me tomorrow 10 AM meeting", "Flirt with me").forEach { label ->
            val c = TextView(this).apply {
                text = label
                setTextColor(Color.parseColor("#FBCFE8"))
                textSize = 12f
                setBackgroundResource(R.drawable.pill_glass)
                setPadding(32, 14, 32, 14)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = 16 }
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
            setTextColor(Color.parseColor(if (isUser) "#FFFFFF" else "#FFF1F2"))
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
                if (isUser) marginStart = 90 else marginEnd = 90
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
                else { stopOrbPulse(); tvStatus.text = "● Ready for you" }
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

    override fun onDestroy() {
        super.onDestroy()
        pulseAnim?.cancel()
        speechRecognizer?.destroy()
        AssistantBrain.stopSpeaking()
    }
}
