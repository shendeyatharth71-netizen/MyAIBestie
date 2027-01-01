package com.yourapp.assistant

import android.Manifest
import android.app.Activity
import android.app.KeyguardManager
import android.app.NotificationManager
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.view.KeyEvent
import android.widget.Toast
import androidx.core.content.ContextCompat
import java.util.Locale

object AppLauncher {

    private var pendingUnlockAction: (() -> Unit)? = null

    fun runPendingUnlockAction() {
        val action = pendingUnlockAction ?: return
        pendingUnlockAction = null
        action()
    }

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

    @Suppress("DEPRECATION")
    private fun wakeScreenBriefly(context: Context) {
        try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            if (!pm.isInteractive) {
                val wl = pm.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                        PowerManager.ACQUIRE_CAUSES_WAKEUP or
                        PowerManager.ON_AFTER_RELEASE,
                    "MyAIBestie:WakeCall"
                )
                wl.acquire(4_000L)
            }
        } catch (_: Exception) {}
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

    fun setFlashlight(context: Context, on: Boolean): Boolean {
        return try {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val camId = cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: run {
                toast(context, "No flashlight found on this device.")
                return false
            }
            cm.setTorchMode(camId, on)
            toast(context, if (on) "Flashlight ON" else "Flashlight OFF")
            true
        } catch (_: Exception) {
            toast(context, "Couldn't toggle flashlight.")
            false
        }
    }

    fun adjustVolume(context: Context, mode: String) {
        try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            when (mode.lowercase(Locale.ROOT)) {
                "up" -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                "down" -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                "mute" -> am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, AudioManager.FLAG_SHOW_UI)
                "max" -> {
                    val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, max, AudioManager.FLAG_SHOW_UI)
                }
                else -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            }
        } catch (_: Exception) {
            toast(context, "Couldn't adjust volume.")
        }
    }

    fun setRingerMode(context: Context, mode: String) {
        try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val target = when (mode.lowercase(Locale.ROOT)) {
                "silent" -> AudioManager.RINGER_MODE_SILENT
                "vibrate" -> AudioManager.RINGER_MODE_VIBRATE
                else -> AudioManager.RINGER_MODE_NORMAL
            }
            if (target == AudioManager.RINGER_MODE_SILENT && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                if (!nm.isNotificationPolicyAccessGranted) {
                    toast(context, "Allow Do Not Disturb access for Silent mode.")
                    safeStart(context, Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                    return
                }
            }
            am.ringerMode = target
            toast(context, "Ringer: ${mode.replaceFirstChar { it.uppercase() }}")
        } catch (_: Exception) {
            toast(context, "Couldn't change ringer mode.")
        }
    }

    fun getBatteryPercent(context: Context): Int {
        return try {
            val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).coerceIn(0, 100)
        } catch (_: Exception) {
            -1
        }
    }

    fun setTimer(context: Context, secondsRaw: String) {
        val seconds = secondsRaw.trim().toIntOrNull()?.coerceIn(1, 86_400) ?: 60
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
        }
        if (!safeStart(context, intent)) {
            toast(context, "Couldn't open Timer app.")
        }
    }

    fun callContact(context: Context, contactName: String) {
        wakeScreenBriefly(context)
        runAfterUnlock(context) {
            val clean = contactName.trim()
            val phone = if (clean.all { it.isDigit() || it == '+' || it == ' ' || it == '-' }) {
                clean.replace(Regex("[^0-9+]"), "")
            } else {
                findPhoneNumber(context, clean)?.let { "+$it" }
            }
            if (phone.isNullOrBlank()) {
                toast(context, "Contact not found: $contactName")
                return@runAfterUnlock
            }
            val hasCall = ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
            val action = if (hasCall) Intent.ACTION_CALL else Intent.ACTION_DIAL
            val ok = safeStart(context, Intent(action, Uri.parse("tel:$phone")))
            if (!ok) toast(context, "Couldn't open Phone app.")
        }
    }

    fun playYouTube(context: Context, query: String) {
        val clean = query.trim().ifEmpty { "trending music" }
        wakeScreenBriefly(context)
        runAfterUnlock(context) {
            val ytMusic = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
                setPackage("com.google.android.apps.youtube.music")
                putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
                putExtra(SearchManager.QUERY, clean)
            }
            val ytSearch = Intent(Intent.ACTION_SEARCH).apply {
                setPackage("com.google.android.youtube")
                putExtra(SearchManager.QUERY, clean)
            }
            val ytPlay = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
                setPackage("com.google.android.youtube")
                putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
                putExtra(SearchManager.QUERY, clean)
            }
            val ytWeb = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(clean)}")
            )

            // Prefer YouTube app with auto-play clicker so the requested video starts playing automatically
            AssistantAccessibilityService.armAutoPlay("com.google.android.youtube", 12_000L)
            if (safeStart(context, ytSearch)) {
                AssistantAccessibilityService.instance?.showIslandStatus("♪ Playing: $clean", 3500L)
                return@runAfterUnlock
            }
            if (safeStart(context, ytPlay)) {
                AssistantAccessibilityService.instance?.showIslandStatus("♪ Playing: $clean", 3500L)
                return@runAfterUnlock
            }
            AssistantAccessibilityService.armAutoPlay("com.google.android.apps.youtube.music", 12_000L)
            if (safeStart(context, ytMusic)) {
                AssistantAccessibilityService.instance?.showIslandStatus("♪ Playing: $clean", 3500L)
                return@runAfterUnlock
            }
            if (!safeStart(context, ytWeb)) {
                toast(context, "Couldn't open YouTube for: $clean")
            }
        }
    }

    fun playSpotify(context: Context, query: String) {
        val clean = query.trim().ifEmpty { "top hits" }
        wakeScreenBriefly(context)
        runAfterUnlock(context) {
            AssistantAccessibilityService.armAutoPlay("com.spotify.music", 12_000L)
            val playSearch = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
                setPackage("com.spotify.music")
                putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
                putExtra(SearchManager.QUERY, clean)
                putExtra(SearchManager.USER_QUERY, clean)
            }
            if (safeStart(context, playSearch)) {
                AssistantAccessibilityService.instance?.showIslandStatus("♪ Spotify: $clean", 3500L)
                return@runAfterUnlock
            }

            val spotifyDeepLink = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("spotify:search:${Uri.encode(clean)}")
            ).apply {
                setPackage("com.spotify.music")
            }
            if (safeStart(context, spotifyDeepLink)) {
                AssistantAccessibilityService.instance?.showIslandStatus("♪ Spotify: $clean", 3500L)
                return@runAfterUnlock
            }

            // Try other installed Indian/global music apps before falling back to YouTube
            val otherMusicPkgs = listOf(
                "com.jio.media.jiobeats",
                "com.gaana",
                "com.bsbportal.music",
                "com.amazon.mp3"
            )
            for (pkg in otherMusicPkgs) {
                val other = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
                    setPackage(pkg)
                    putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
                    putExtra(SearchManager.QUERY, clean)
                }
                AssistantAccessibilityService.armAutoPlay(pkg, 12_000L)
                if (safeStart(context, other)) {
                    AssistantAccessibilityService.instance?.showIslandStatus("♪ Playing: $clean", 3500L)
                    return@runAfterUnlock
                }
            }

            playYouTube(context, clean)
        }
    }

    fun sendWhatsApp(context: Context, text: String, contactName: String = "", autoSend: Boolean = true) {
        wakeScreenBriefly(context)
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

        wakeScreenBriefly(context)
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
        if (km != null && km.isKeyguardLocked && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val act = context as? Activity
            if (act != null) {
                act.runOnUiThread {
                    km.requestDismissKeyguard(act, object : KeyguardManager.KeyguardDismissCallback() {
                        override fun onDismissSucceeded() { action() }
                    })
                }
            } else {
                // Trigger MainActivity to dismiss lock screen and run action right after unlock
                pendingUnlockAction = action
                val unlockIntent = Intent(context, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    putExtra("unlock_and_run", true)
                }
                safeStart(context, unlockIntent)
            }
        } else {
            action()
        }
    }
}
