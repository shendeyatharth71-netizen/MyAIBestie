package com.yourapp.assistant

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

class AssistantAccessibilityService : AccessibilityService() {

    companion object {
        var instance: AssistantAccessibilityService? = null
        @Volatile var pendingAutoSendUntil: Long = 0L
        fun armAutoSend(windowMs: Long = 10_000L) {
            pendingAutoSendUntil = System.currentTimeMillis() + windowMs
        }
        private val WAKE_WORDS = listOf("hey bestie", "bestie", "ok bestie", "suno", "हे बेस्टी", "बेस्टी", "ओके बेस्टी", "सुनो", "हे बेस्टि")
        private val BYE_WORDS = listOf("bye", "goodbye", "bye bestie", "chalo bye", "hide bubble", "बाय", "बाय बेस्टी", "चलो बाय", "गुडबाय")
    }

    private var windowManager: WindowManager? = null
    private var bubbleView: TextView? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null
    var isBubbleVisible = false
        private set
    var wakeMode = false
        private set

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        AssistantBrain.init(this)
        showFloatingBubble()
        setupSpeechRecognizer()
    }

    private var autoSendScheduled = false

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        if (System.currentTimeMillis() < pendingAutoSendUntil && pkg.contains("whatsapp") && !autoSendScheduled) {
            autoSendScheduled = true
            val delays = listOf(700L, 1400L, 2200L, 3200L)
            delays.forEach { delay ->
                mainHandler.postDelayed({
                    if (System.currentTimeMillis() < pendingAutoSendUntil && clickWhatsAppSend()) {
                        pendingAutoSendUntil = 0L
                        autoSendScheduled = false
                    } else if (delay == delays.last()) {
                        autoSendScheduled = false
                    }
                }, delay)
            }
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        instance = null
        speechRecognizer?.destroy()
        bubbleView?.let { windowManager?.removeView(it) }
    }

    fun setBubbleVisible(show: Boolean) {
        isBubbleVisible = show
        mainHandler.post { bubbleView?.visibility = if (show) View.VISIBLE else View.GONE }
    }

    fun toggleWakeMode(): Boolean {
        wakeMode = !wakeMode
        if (wakeMode) {
            Toast.makeText(this, "Wake Mode ON: Say 'Hey Bestie'", Toast.LENGTH_SHORT).show()
            startOverlayListening()
        } else {
            speechRecognizer?.cancel()
            Toast.makeText(this, "Wake Mode OFF", Toast.LENGTH_SHORT).show()
        }
        return wakeMode
    }

    fun startOverlayListening() {
        setBubbleVisible(true)
        mainHandler.post {
            bubbleView?.text = "🎙"
            AssistantBrain.stopSpeaking()
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, AssistantBrain.currentMicLang)
            }
            speechRecognizer?.startListening(intent)
        }
    }

    private fun setupSpeechRecognizer() {
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
        speechRecognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(p: Bundle?) { bubbleView?.text = "●" }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(r: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() { bubbleView?.text = "✦" }
            override fun onError(e: Int) {
                bubbleView?.text = "✦"
                if (wakeMode) mainHandler.postDelayed({ if (wakeMode) startOverlayListening() }, 900)
            }
            override fun onResults(results: Bundle?) {
                val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: ""
                val lower = spoken.lowercase(Locale.ROOT)
                if (spoken.isNotEmpty()) {
                    if (BYE_WORDS.any { lower == it || lower.startsWith("$it ") || lower.endsWith(" $it") }) {
                        AssistantBrain.askAndAct(this@AssistantAccessibilityService, spoken) {
                            setBubbleVisible(false)
                        }
                        return
                    }
                    if (!wakeMode || WAKE_WORDS.any { lower.contains(it) }) {
                        setBubbleVisible(true)
                        AssistantBrain.askAndAct(this@AssistantAccessibilityService, spoken) {
                            if (wakeMode) mainHandler.postDelayed({ if (wakeMode) startOverlayListening() }, 600)
                        }
                        return
                    }
                }
                if (wakeMode) mainHandler.postDelayed({ if (wakeMode) startOverlayListening() }, 700)
            }
            override fun onPartialResults(p: Bundle?) {}
            override fun onEvent(e: Int, p: Bundle?) {}
        })
    }

    private fun showFloatingBubble() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val density = resources.displayMetrics.density
        val sizePx = (56 * density).toInt()

        val orbBg = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(Color.parseColor("#38BDF8"), Color.parseColor("#6366F1"), Color.parseColor("#A855F7"))
        ).apply {
            shape = GradientDrawable.OVAL
            setStroke((2 * density).toInt(), Color.parseColor("#CCFFFFFF"))
        }

        val orb = TextView(this).apply {
            text = "✦"
            textSize = 22f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = orbBg
            visibility = View.GONE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) elevation = 14f
        }

        val params = WindowManager.LayoutParams(
            sizePx, sizePx,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = (16 * density).toInt()
            y = (220 * density).toInt()
        }

        var initialX = 0; var initialY = 0; var touchX = 0f; var touchY = 0f
        var moved = false; var downTime = 0L

        orb.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x; initialY = params.y
                    touchX = event.rawX; touchY = event.rawY
                    moved = false; downTime = System.currentTimeMillis(); true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (touchX - event.rawX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (kotlin.math.abs(dx) > 10 || kotlin.math.abs(dy) > 10) moved = true
                    params.x = initialX + dx; params.y = initialY + dy
                    windowManager?.updateViewLayout(orb, params); true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        if (System.currentTimeMillis() - downTime > 550) setBubbleVisible(false)
                        else startOverlayListening()
                    }
                    true
                }
                else -> false
            }
        }

        bubbleView = orb
        windowManager?.addView(orb, params)
    }

    fun typeTextInActiveField(textToType: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val targetNode = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: findFirstEditableNode(root) ?: return false
        if (root.packageName?.toString() == packageName || targetNode.isPassword) return false
        targetNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, textToType) }
        return targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun clickWhatsAppSend(): Boolean {
        val root = rootInActiveWindow ?: return false
        val btn = root.findAccessibilityNodeInfosByViewId("com.whatsapp:id/send").firstOrNull()
            ?: root.findAccessibilityNodeInfosByViewId("com.whatsapp.w4b:id/send").firstOrNull()
            ?: findNodeByDescription(root, "Send")
            ?: findNodeByDescription(root, "भेजें")
            ?: findNodeByDescription(root, "पाठवा")
            ?: return false
        if (btn.isClickable && btn.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        val parent = btn.parent
        if (parent != null && parent.isClickable && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        return btn.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun findFirstEditableNode(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if ((node.isEditable || node.className?.toString()?.contains("EditText") == true) && !node.isPassword) return node
        for (i in 0 until node.childCount) {
            val found = node.getChild(i)?.let { findFirstEditableNode(it) }
            if (found != null) return found
        }
        return null
    }

    private fun findNodeByDescription(node: AccessibilityNodeInfo, desc: String): AccessibilityNodeInfo? {
        val cd = node.contentDescription?.toString()
        if (cd != null && cd.equals(desc, ignoreCase = true) && (node.isClickable || node.parent?.isClickable == true)) return node
        for (i in 0 until node.childCount) {
            val found = node.getChild(i)?.let { findNodeByDescription(it, desc) }
            if (found != null) return found
        }
        return null
    }
}
