package com.yourapp.assistant

import android.Manifest
import android.app.Activity
import android.app.KeyguardManager
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.view.KeyEvent
import android.widget.Toast
import androidx.core.content.ContextCompat
import java.util.Locale

object AppLauncher {

    private fun safeStart(context: Context, intent: Intent): Boolean {
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun toast(context: Context, msg: String) {
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
    }

    fun controlMedia(context: Context, keyCode: Int) {
        try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val now = SystemClock.uptimeMillis()
            am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
            am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
        } catch (_: Exception) {
            toast(context, "Couldn't control media right now.")
        }
    }

    fun callContact(context: Context, contactName: String) {
        runAfterUnlock(context) {
            val phone = findPhoneNumber(context, contactName.trim())
            if (phone == null) {
                toast(context, "Contact not found: $contactName")
                return@runAfterUnlock
            }
            val hasCall = ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
            val action = if (hasCall) Intent.ACTION_CALL else Intent.ACTION_DIAL
            val ok = safeStart(context, Intent(action, Uri.parse("tel:+$phone")))
            if (!ok) toast(context, "Couldn't open Phone app.")
        }
    }

    fun playYouTube(context: Context, query: String) {
        val clean = query.trim().ifEmpty { "trending music" }
        runAfterUnlock(context) {
            val ytMusic = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
                setPackage("com.google.android.apps.youtube.music")
                putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
                putExtra(SearchManager.QUERY, clean)
            }
            val yt = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
                setPackage("com.google.android.youtube")
                putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
                putExtra(SearchManager.QUERY, clean)
            }
            val ytWeb = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(clean)}")
            )
            if (safeStart(context, ytMusic)) return@runAfterUnlock
            if (safeStart(context, yt)) return@runAfterUnlock
            if (!safeStart(context, ytWeb)) {
                toast(context, "Couldn't open YouTube for: $clean")
            }
        }
    }

    fun playSpotify(context: Context, query: String) {
        val clean = query.trim().ifEmpty { "top hits" }
        runAfterUnlock(context) {
            val playSearch = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
                setPackage("com.spotify.music")
                putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
                putExtra(SearchManager.QUERY, clean)
                putExtra(SearchManager.USER_QUERY, clean)
            }
            if (safeStart(context, playSearch)) return@runAfterUnlock

            val spotifyDeepLink = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("spotify:search:${Uri.encode(clean)}")
            ).apply {
                setPackage("com.spotify.music")
            }
            if (safeStart(context, spotifyDeepLink)) return@runAfterUnlock

            val spotifyWeb = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://open.spotify.com/search/${Uri.encode(clean)}")
            )
            if (safeStart(context, spotifyWeb)) return@runAfterUnlock

            // Final safe fallback to YouTube so the app never crashes
            playYouTube(context, clean)
        }
    }

    fun sendWhatsApp(context: Context, text: String, contactName: String = "", autoSend: Boolean = true) {
        runAfterUnlock(context) {
            val cleanName = contactName.trim()
            val phone = if (cleanName.isNotEmpty()) findPhoneNumber(context, cleanName) else null
            val url = if (phone != null) {
                "whatsapp://send?phone=$phone&text=${Uri.encode(text)}"
            } else {
                if (cleanName.isNotEmpty()) {
                    toast(context, "Contact '$cleanName' not found — pick chat")
                }
                "whatsapp://send?text=${Uri.encode(text)}"
            }
            if (autoSend && phone != null) {
                AssistantAccessibilityService.armAutoSend()
            }
            val waIntent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                setPackage("com.whatsapp")
            }
            if (safeStart(context, waIntent)) return@runAfterUnlock

            val w4bIntent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                setPackage("com.whatsapp.w4b")
            }
            if (safeStart(context, w4bIntent)) return@runAfterUnlock

            val anyWa = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            if (!safeStart(context, anyWa)) {
                openApp(context, "whatsapp")
            }
        }
    }

    private fun findPhoneNumber(context: Context, nameQuery: String): String? {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return null
        }
        val target = nameQuery.lowercase(Locale.ROOT)
        val cursor = context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
            null, null, null
        ) ?: return null

        cursor.use {
            while (it.moveToNext()) {
                val name = it.getString(0)?.lowercase(Locale.ROOT) ?: continue
                if (name.contains(target)) {
                    var digits = it.getString(1)?.replace(Regex("[^0-9]"), "") ?: ""
                    if (digits.length == 10) digits = "91$digits"
                    if (digits.length >= 10) return digits
                }
            }
        }
        return null
    }

    fun openApp(context: Context, rawName: String) {
        val target = rawName.trim().lowercase(Locale.ROOT)
        if (target.isEmpty()) return

        runAfterUnlock(context) {
            val pm = context.packageManager
            var launchIntent: Intent? = null
            val apps = pm.getInstalledApplications(PackageManager.GET_META_DATA)

            for (app in apps) {
                val label = pm.getApplicationLabel(app).toString().lowercase(Locale.ROOT)
                if (label == target) {
                    launchIntent = pm.getLaunchIntentForPackage(app.packageName)
                    if (launchIntent != null) break
                }
            }
            if (launchIntent == null) {
                for (app in apps) {
                    val label = pm.getApplicationLabel(app).toString().lowercase(Locale.ROOT)
                    if (label.contains(target) || target.contains(label)) {
                        launchIntent = pm.getLaunchIntentForPackage(app.packageName)
                        if (launchIntent != null) break
                    }
                }
            }

            if (launchIntent != null && safeStart(context, launchIntent)) {
                return@runAfterUnlock
            }

            val fallback: Intent? = when {
                target.contains("setting") -> Intent(Settings.ACTION_SETTINGS)
                target.contains("camera") -> Intent(MediaStore.ACTION_IMAGE_CAPTURE)
                target.contains("phone") || target.contains("dial") -> Intent(Intent.ACTION_DIAL)
                else -> null
            }
            if (fallback != null && safeStart(context, fallback)) {
                return@runAfterUnlock
            }
            toast(context, "App not found: $rawName")
        }
    }

    fun runAfterUnlock(context: Context, action: () -> Unit) {
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val act = context as? Activity
        if (km != null && km.isKeyguardLocked && act != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            act.runOnUiThread {
                km.requestDismissKeyguard(act, object : KeyguardManager.KeyguardDismissCallback() {
                    override fun onDismissSucceeded() { action() }
                })
            }
        } else {
            action()
        }
    }
}
