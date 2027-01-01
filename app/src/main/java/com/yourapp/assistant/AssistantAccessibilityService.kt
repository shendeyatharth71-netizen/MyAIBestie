package com.yourapp.assistant

import android.accessibilityservice.AccessibilityService
import android.animation.ValueAnimator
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
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

class AssistantAccessibilityService : AccessibilityService() {

    companion object {
        var instance: AssistantAccessibilityService? = null
        @Volatile var pendingAutoSendUntil: Long = 0L
        @Volatile var pendingAutoPlayUntil: Long = 0L
        @Volatile var pendingAutoPlayPkg: String = ""

        fun armAutoSend(windowMs: Long = 10_000L) {
            pendingAutoSendUntil = System.currentTimeMillis() + windowMs
        }

        fun armAutoPlay(pkgName: String, windowMs: Long = 12_000L) {
            pendingAutoPlayPkg = pkgName
            pendingAutoPlayUntil = System.currentTimeMillis() + windowMs
        }

        private val BYE_WORDS = listOf(
            "bye", "goodbye", "bye bestie", "chalo bye", "hide island", "hide bubble",
            "बाय", "बाय बेस्टी", "चलो बाय", "गुडबाय"
        )
    }

    private var windowManager: WindowManager? = null
    private var islandRoot: LinearLayout? = null
    private var islandIcon: TextView? = null
    private var islandText: TextView? = null
    private var islandParams: WindowManager.LayoutParams? = null
    private var islandBg: GradientDrawable? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null
    private var density = 1f
    private var currentWidthPx = 0
    private var hideRunnable: Runnable? = null

    var isBubbleVisible = false
        private set
    var wakeMode = false
        private set

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        density = resources.displayMetrics.density
        AssistantBrain.init(this)
        showDynamicIsland()
        setupSpeechRecognizer()
    }

    private var autoSendScheduled = false
    private var autoPlayScheduled = false

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        val now = System.currentTimeMillis()

        // WhatsApp auto-send
        if (now < pendingAutoSendUntil && pkg.contains("whatsapp") && !autoSendScheduled) {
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

        // YouTube / Spotify / Music App auto-play first result
        if (now < pendingAutoPlayUntil && !autoPlayScheduled && isMusicPackageMatch(pkg)) {
            autoPlayScheduled = true
            val delays = listOf(1200L, 2200L, 3400L)
            delays.forEach { delay ->
                mainHandler.postDelayed({
                    if (System.currentTimeMillis() < pendingAutoPlayUntil && clickFirstMediaResult(pkg)) {
                        pendingAutoPlayUntil = 0L
                        pendingAutoPlayPkg = ""
                        autoPlayScheduled = false
                    } else if (delay == delays.last()) {
                        autoPlayScheduled = false
                    }
                }, delay)
            }
        }
    }

    private fun isMusicPackageMatch(pkg: String): Boolean {
        if (pendingAutoPlayPkg.isNotEmpty() && pkg.contains(pendingAutoPlayPkg)) return true
        return pkg.contains("youtube") || pkg.contains("spotify") ||
               pkg.contains("jiobeats") || pkg.contains("gaana") ||
               pkg.contains("bsbportal") || pkg.contains("amazon.mp3")
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        instance = null
        mainHandler.removeCallbacksAndMessages(null)
        try { speechRecognizer?.destroy() } catch (_: Exception) {}
        try { islandRoot?.let { windowManager?.removeView(it) } } catch (_: Exception) {}
    }

    fun setBubbleVisible(show: Boolean) {
        isBubbleVisible = show
        mainHandler.post {
            islandRoot?.visibility = if (show) View.VISIBLE else View.GONE
            if (show) collapseIsland()
        }
    }

    fun showIslandStatus(text: String, autoCollapseMs: Long = 0L) {
        hideRunnable?.let { mainHandler.removeCallbacks(it) }
        mainHandler.post {
            islandRoot?.visibility = View.VISIBLE
            isBubbleVisible = true
            expandIsland(text, "#38BDF8")
            if (autoCollapseMs > 0L) {
                val r = Runnable {
                    if (!wakeMode) collapseIsland()
                    else expandIsland("✦ ${VoiceMatchManager.getNickname(this)}", "#6366F1")
                }
                hideRunnable = r
                mainHandler.postDelayed(r, autoCollapseMs)
            }
        }
    }

    fun toggleWakeMode(): Boolean {
        wakeMode = !wakeMode
        val nick = VoiceMatchManager.getNickname(this)
        if (wakeMode) {
            setBubbleVisible(true)
            expandIsland("✦ Say 'Hey $nick'", "#6366F1")
            Toast.makeText(this, "Wake Mode ON: Say 'Hey $nick'", Toast.LENGTH_SHORT).show()
            startOverlayListening()
        } else {
            try { speechRecognizer?.cancel() } catch (_: Exception) {}
            collapseIsland()
            Toast.makeText(this, "Wake Mode OFF", Toast.LENGTH_SHORT).show()
        }
        return wakeMode
    }

    fun startOverlayListening() {
        setBubbleVisible(true)
        mainHandler.post {
            expandIsland("Listening…", "#38BDF8")
            AssistantBrain.stopSpeaking()
            try {
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, AssistantBrain.currentMicLang)
                }
                speechRecognizer?.startListening(intent)
            } catch (_: Exception) {
                collapseIsland()
            }
        }
    }

    private fun setupSpeechRecognizer() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) return
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
        speechRecognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(p: Bundle?) {
                expandIsland("Listening…", "#22D3EE")
            }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(r: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {
                expandIsland("Thinking…", "#A855F7")
            }
            override fun onError(e: Int) {
                if (wakeMode) {
                    collapseIsland()
                    mainHandler.postDelayed({ if (wakeMode) startOverlayListening() }, 900)
                } else {
                    collapseIsland()
                }
            }
            override fun onResults(results: Bundle?) {
                val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: ""
                val lower = spoken.lowercase(Locale.ROOT)
                val wakeWords = VoiceMatchManager.getWakeWords(this@AssistantAccessibilityService)

                if (spoken.isNotEmpty()) {
                    if (BYE_WORDS.any { lower == it || lower.startsWith("$it ") || lower.endsWith(" $it") }) {
                        AssistantBrain.askAndAct(this@AssistantAccessibilityService, spoken) {
                            setBubbleVisible(false)
                        }
                        return
                    }
                    val woke = !wakeMode || wakeWords.any { lower.contains(it) }
                    if (woke) {
                        setBubbleVisible(true)
                        expandIsland("Thinking…", "#A855F7")
                        AssistantBrain.askAndAct(this@AssistantAccessibilityService, spoken) {
                            collapseIsland()
                            if (wakeMode) mainHandler.postDelayed({ if (wakeMode) startOverlayListening() }, 600)
                        }
                        return
                    }
                }
                collapseIsland()
                if (wakeMode) mainHandler.postDelayed({ if (wakeMode) startOverlayListening() }, 700)
            }
            override fun onPartialResults(p: Bundle?) {}
            override fun onEvent(e: Int, p: Bundle?) {}
        })
    }

    private fun showDynamicIsland() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val idleWidth = (118 * density).toInt()
        val heightPx = (36 * density).toInt()
        currentWidthPx = idleWidth

        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 24 * density
            setColor(Color.parseColor("#EE080A0F"))
            setStroke((1.5f * density).toInt(), Color.parseColor("#886366F1"))
        }
        islandBg = bg

        val icon = TextView(this).apply {
            text = "✦"
            textSize = 14f
            setTextColor(Color.parseColor("#7DD3FC"))
            gravity = Gravity.CENTER
            setPadding(0, 0, (6 * density).toInt(), 0)
        }
        islandIcon = icon

        val label = TextView(this).apply {
            text = VoiceMatchManager.getNickname(this@AssistantAccessibilityService)
            textSize = 12f
            setTextColor(Color.parseColor("#F1F5F9"))
            gravity = Gravity.CENTER_VERTICAL
            maxLines = 1
        }
        islandText = label

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = bg
            setPadding((14 * density).toInt(), 0, (14 * density).toInt(), 0)
            visibility = View.GONE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) elevation = 18f
            addView(icon)
            addView(label)
        }

        val params = WindowManager.LayoutParams(
            idleWidth, heightPx,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = (8 * density).toInt()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        islandParams = params

        var downTime = 0L
        container.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downTime = System.currentTimeMillis()
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (System.currentTimeMillis() - downTime > 550) {
                        setBubbleVisible(false)
                    } else {
                        startOverlayListening()
                    }
                    true
                }
                else -> false
            }
        }

        islandRoot = container
        try {
            windowManager?.addView(container, params)
        } catch (_: Exception) {}
    }

    private fun expandIsland(statusText: String, strokeHex: String) {
        val root = islandRoot ?: return
        val params = islandParams ?: return
        islandText?.text = statusText.take(26)
        islandBg?.setStroke((1.8f * density).toInt(), Color.parseColor(strokeHex))
        val targetWidth = (228 * density).toInt()
        animateIslandWidth(root, params, currentWidthPx, targetWidth)
    }

    private fun collapseIsland() {
        val root = islandRoot ?: return
        val params = islandParams ?: return
        islandText?.text = VoiceMatchManager.getNickname(this)
        islandBg?.setStroke((1.2f * density).toInt(), Color.parseColor("#666366F1"))
        val targetWidth = (118 * density).toInt()
        animateIslandWidth(root, params, currentWidthPx, targetWidth)
    }

    private fun animateIslandWidth(root: View, params: WindowManager.LayoutParams, from: Int, to: Int) {
        if (from == to || root.windowToken == null) {
            currentWidthPx = to
            params.width = to
            try { windowManager?.updateViewLayout(root, params) } catch (_: Exception) {}
            return
        }
        ValueAnimator.ofInt(from, to).apply {
            duration = 220L
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { anim ->
                val w = anim.animatedValue as Int
                currentWidthPx = w
                params.width = w
                try { windowManager?.updateViewLayout(root, params) } catch (_: Exception) {}
            }
            start()
        }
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

    private fun clickFirstMediaResult(pkg: String): Boolean {
        val root = rootInActiveWindow ?: return false
        // Try explicit Play button first (works great on Spotify / YT Music)
        val playLabels = listOf("Play", "प्ले", "play button", "Play song", "Play top result")
        for (label in playLabels) {
            val playBtn = findNodeByDescription(root, label)
            if (playBtn != null && clickSelfOrParent(playBtn)) return true
        }
        // YouTube search result list item fallback
        if (pkg.contains("youtube")) {
            val ytCandidate = findFirstYouTubeResult(root)
            if (ytCandidate != null && clickSelfOrParent(ytCandidate)) return true
        }
        // Generic first clickable media row inside RecyclerView/ListView
        val listNode = findNodeByClass(root, "RecyclerView") ?: findNodeByClass(root, "ListView")
        if (listNode != null) {
            for (i in 0 until listNode.childCount) {
                val child = listNode.getChild(i) ?: continue
                val txt = collectText(child)
                if (txt.length >= 4 && !txt.contains("Filter", true) && !txt.contains("Shorts", true)) {
                    if (clickSelfOrParent(child)) return true
                }
            }
        }
        return false
    }

    private fun findFirstYouTubeResult(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val cd = node.contentDescription?.toString() ?: ""
        if (cd.length > 12 && (cd.contains("views", true) || cd.contains("minute", true) || cd.contains("seconds", true) || cd.contains("ago", true))) {
            if (node.isClickable || node.parent?.isClickable == true) return node
        }
        for (i in 0 until node.childCount) {
            val found = node.getChild(i)?.let { findFirstYouTubeResult(it) }
            if (found != null) return found
        }
        return null
    }

    private fun findNodeByClass(node: AccessibilityNodeInfo, classHint: String): AccessibilityNodeInfo? {
        if (node.className?.toString()?.contains(classHint) == true) return node
        for (i in 0 until node.childCount) {
            val found = node.getChild(i)?.let { findNodeByClass(it, classHint) }
            if (found != null) return found
        }
        return null
    }

    private fun collectText(node: AccessibilityNodeInfo, depth: Int = 0): String {
        if (depth > 3) return ""
        val sb = StringBuilder()
        node.text?.let { sb.append(it).append(' ') }
        node.contentDescription?.let { sb.append(it).append(' ') }
        for (i in 0 until minOf(node.childCount, 4)) {
            node.getChild(i)?.let { sb.append(collectText(it, depth + 1)) }
        }
        return sb.toString().trim()
    }

    private fun clickSelfOrParent(node: AccessibilityNodeInfo): Boolean {
        if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        val parent = node.parent
        if (parent != null && parent.isClickable && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        return false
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
        if (cd != null && cd.contains(desc, ignoreCase = true) && (node.isClickable || node.parent?.isClickable == true)) return node
        for (i in 0 until node.childCount) {
            val found = node.getChild(i)?.let { findNodeByDescription(it, desc) }
            if (found != null) return found
        }
        return null
    }
}
