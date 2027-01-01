package com.yourapp.assistant

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.KeyEvent
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class BrainResponse(
    val reply: String,
    val language: String = "en-IN",
    val action: String = "none",
    val query: String = "",
    val textToType: String = "",
    val memoryToSave: String = ""
)

class MemoryDbHelper(context: Context) : SQLiteOpenHelper(context, "bestie_mem.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS facts (id INTEGER PRIMARY KEY AUTOINCREMENT, fact TEXT, ts INTEGER)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldV: Int, newV: Int) {}
    fun saveFact(fact: String) {
        if (fact.isBlank()) return
        val cv = ContentValues().apply { put("fact", fact.trim()); put("ts", System.currentTimeMillis()) }
        writableDatabase.insert("facts", null, cv)
    }
    fun getRecentFacts(): String {
        val list = mutableListOf<String>()
        readableDatabase.rawQuery("SELECT fact FROM facts ORDER BY id DESC LIMIT 12", null).use {
            while (it.moveToNext()) list.add(it.getString(0))
        }
        return if (list.isEmpty()) "None yet." else list.joinToString("; ")
    }
}

object AssistantBrain {
    private const val WORKER_URL = "https://bestie-proxy.shendeyatharth71.workers.dev"

    private var appContext: Context? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var memoryDb: MemoryDbHelper? = null
    private val history = mutableListOf<Pair<String, String>>()
    private val mainHandler = Handler(Looper.getMainLooper())

    var incognitoMode = false
    var currentMicLang = "en-IN"
    var onLogUpdate: ((String) -> Unit)? = null
    var onSpeakDone: (() -> Unit)? = null

    fun init(context: Context) {
        appContext = context.applicationContext
        if (memoryDb == null) memoryDb = MemoryDbHelper(context.applicationContext)
        if (tts != null) return
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                ttsReady = true
                tts?.language = Locale("en", "IN")
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    override fun onDone(id: String?) { mainHandler.post { onSpeakDone?.invoke() } }
                    override fun onError(id: String?) { mainHandler.post { onSpeakDone?.invoke() } }
                })
            }
        }
    }

    fun stopSpeaking() {
        OfflineVoiceEngine.stop()
        if (ttsReady) tts?.stop()
    }

    private fun redactSensitive(input: String): String {
        return input
            .replace(Regex("\\b\\d{4}[ -]?\\d{4}[ -]?\\d{4}\\b"), "[ID_REDACTED]")
            .replace(Regex("\\b\\d{10,16}\\b"), "[NUM_REDACTED]")
            .replace(Regex("\\b(?:otp|pin)\\s*\\d{4,6}\\b", RegexOption.IGNORE_CASE), "[SECRET_REDACTED]")
    }

    fun askAndAct(context: Context, rawUserText: String, onDone: () -> Unit = {}) {
        onLogUpdate?.invoke("You: $rawUserText")
        val safeText = redactSensitive(rawUserText)
        Thread {
            val response = callWorker(safeText)
            if (!incognitoMode && response.memoryToSave.isNotBlank()) {
                memoryDb?.saveFact(response.memoryToSave)
            }
            mainHandler.post {
                onLogUpdate?.invoke("Bestie: ${response.reply}")
                executeAction(context, response)
                speakResponse(response, onDone)
            }
        }.start()
    }

    private fun callWorker(userText: String): BrainResponse {
        val nowStr = SimpleDateFormat("yyyy-MM-dd HH:mm (EEEE)", Locale.US).format(Date())
        val memories = if (incognitoMode) "Incognito active" else (memoryDb?.getRecentFacts() ?: "None")
        val systemPrompt = """
            You are My AI Bestie, the user's personal AI companion on Android.
            Current local date/time: $nowStr
            Personality: Deeply affectionate, teasing, charming, and playfully flirty — like a real caring best friend.
            Voice style: Short spoken replies (1 to 2 natural sentences). No bullets, markdown, or emojis.
            Active language: $currentMicLang. ALWAYS reply in this selected language (en-IN = English, hi-IN = Hindi Devanagari, mr-IN = Marathi Devanagari).
            Known user facts: $memories

            Respond ONLY in valid JSON with these exact keys:
            {
              "reply": "what you say aloud",
              "language": "$currentMicLang",
              "action": "none | open_app | make_call | whatsapp_auto_send | type_text | play_youtube | play_spotify | media_play_pause | media_pause | media_play | media_next | media_prev | set_alarm | set_reminder", (Always use whatsapp_auto_send when user asks to send a WhatsApp message.)
              "query": "app name for open_app, contact name for make_call/whatsapp_send/whatsapp_auto_send, song name for play_youtube/play_spotify, HH:MM for set_alarm, YYYY-MM-DD HH:MM for set_reminder, else empty",
              "text_to_type": "exact message for whatsapp/type_text, or reminder text for set_reminder, else empty",
              "memory_to_save": "short enduring fact about user if shared, else empty"
            }
        """.trimIndent()

        if (!incognitoMode) {
            history.add("user" to userText)
            if (history.size > 10) history.removeAt(0)
        }

        return try {
            val contents = JSONArray()
            val msgs = if (incognitoMode) listOf("user" to userText) else history
            for ((role, text) in msgs) {
                contents.put(JSONObject().apply {
                    put("role", role)
                    put("parts", JSONArray().put(JSONObject().put("text", text)))
                })
            }
            val payload = JSONObject().apply {
                put("system_instruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))))
                put("contents", contents)
                put("generationConfig", JSONObject().put("responseMimeType", "application/json"))
            }

            val conn = (URL(WORKER_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 30000
                readTimeout = 30000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                outputStream.use { it.write(payload.toString().toByteArray()) }
            }

            val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
            val body = stream.bufferedReader().readText()
            if (conn.responseCode !in 200..299) {
                val msg = if (conn.responseCode == 429) "Too many requests, wait 5 seconds." else "Server error ${conn.responseCode}. Try again."
                return BrainResponse(msg, currentMicLang, "none")
            }

            val rawJson = JSONObject(body)
                .getJSONArray("candidates").getJSONObject(0)
                .getJSONObject("content").getJSONArray("parts").getJSONObject(0)
                .getString("text")
                .replace("```json", "").replace("```", "").trim()

            val obj = JSONObject(rawJson)
            val reply = obj.optString("reply", "I'm right here!")
            if (!incognitoMode) history.add("model" to reply)

            BrainResponse(
                reply = reply,
                language = obj.optString("language", currentMicLang),
                action = obj.optString("action", "none"),
                query = obj.optString("query", ""),
                textToType = obj.optString("text_to_type", ""),
                memoryToSave = obj.optString("memory_to_save", "")
            )
        } catch (e: Exception) {
            BrainResponse("Oops, my connection hiccuped. Try again?", currentMicLang, "none")
        }
    }

    fun speakDirect(context: Context, text: String, onDone: () -> Unit = {}) {
        val langKey = OfflineVoiceEngine.normalizeLang(currentMicLang)
        if (OfflineVoiceEngine.speak(context, text, langKey, onDone)) return
        if (!ttsReady) { onDone(); return }
        tts?.setPitch(1.12f)
        tts?.setSpeechRate(0.95f)
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "direct_speak")
    }

    private fun speakResponse(response: BrainResponse, onDone: () -> Unit) {
        val ctx = appContext
        val langKey = OfflineVoiceEngine.normalizeLang(response.language)
        if (ctx != null && !response.language.startsWith("mr") && OfflineVoiceEngine.speak(ctx, response.reply, langKey) {
                onSpeakDone?.invoke()
                onDone()
            }) {
            return
        }
        if (!ttsReady) {
            onSpeakDone?.invoke()
            onDone()
            return
        }
        val parts = response.language.split("-")
        tts?.language = if (parts.size == 2) Locale(parts[0], parts[1]) else Locale("en", "IN")
        tts?.setPitch(1.12f)
        tts?.setSpeechRate(0.95f)
        tts?.speak(response.reply, TextToSpeech.QUEUE_FLUSH, null, "assistant_reply")
        mainHandler.postDelayed({ onDone() }, 1800L)
    }

    private fun executeAction(context: Context, response: BrainResponse) {
        when (response.action) {
            "open_app" -> AppLauncher.openApp(context, response.query)
            "make_call" -> AppLauncher.callContact(context, response.query)
            "play_youtube" -> AppLauncher.playYouTube(context, response.query)
            "play_spotify" -> AppLauncher.playSpotify(context, response.query)
            "media_play_pause" -> AppLauncher.controlMedia(context, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            "media_play" -> AppLauncher.controlMedia(context, KeyEvent.KEYCODE_MEDIA_PLAY)
            "media_pause" -> AppLauncher.controlMedia(context, KeyEvent.KEYCODE_MEDIA_PAUSE)
            "media_next" -> AppLauncher.controlMedia(context, KeyEvent.KEYCODE_MEDIA_NEXT)
            "media_prev" -> AppLauncher.controlMedia(context, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            "set_reminder" -> {
                val ok = ReminderScheduler.schedule(context, response.query, response.textToType.ifBlank { response.reply })
                if (!ok) Toast.makeText(context, "Couldn't set reminder time: ${response.query}", Toast.LENGTH_SHORT).show()
            }
            "set_alarm" -> {
                val parts = response.query.split(":")
                if (parts.size == 2) {
                    val intent = android.content.Intent(AlarmClock.ACTION_SET_ALARM).apply {
                        putExtra(AlarmClock.EXTRA_HOUR, parts[0].toIntOrNull() ?: 7)
                        putExtra(AlarmClock.EXTRA_MINUTES, parts[1].toIntOrNull() ?: 0)
                        addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    try {
                        context.startActivity(intent)
                    } catch (_: Exception) {
                        Toast.makeText(context, "Couldn't open Clock app.", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            "whatsapp_auto_send" -> {
                AppLauncher.sendWhatsApp(context, response.textToType, response.query, autoSend = true)
            }
            "whatsapp_send" -> {
                AppLauncher.sendWhatsApp(context, response.textToType, response.query, autoSend = true)
            }
            "type_text" -> {
                val typed = AssistantAccessibilityService.instance?.typeTextInActiveField(response.textToType) ?: false
                if (!typed) {
                    Toast.makeText(context, "Tap an input box first to type.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
