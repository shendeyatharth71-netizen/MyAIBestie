package com.yourapp.assistant

import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.WindowManager
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class ReminderActivity : AppCompatActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private var active = true
    private var reminderText = ""
    private var vibrator: Vibrator? = null

    private val repeatSpeakRunnable = object : Runnable {
        override fun run() {
            if (!active) return
            vibrateOnce()
            AssistantBrain.speakDirect(
                this@ReminderActivity,
                "Hey, wake up! Reminder: $reminderText"
            )
            handler.postDelayed(this, 6500L)
        }
    }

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
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        setContentView(R.layout.activity_reminder)
        AssistantBrain.init(this)

        reminderText = intent.getStringExtra("reminder_message") ?: "Time for your reminder!"
        findViewById<TextView>(R.id.tvReminderTitle).text = reminderText

        vibrator = getSystemService(VIBRATOR_SERVICE) as? Vibrator
        findViewById<TextView>(R.id.btnDismissReminder).setOnClickListener {
            dismiss()
        }

        handler.post(repeatSpeakRunnable)
    }

    private fun vibrateOnce() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator?.vibrate(VibrationEffect.createOneShot(400, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(400)
            }
        } catch (_: Exception) {}
    }

    private fun dismiss() {
        active = false
        handler.removeCallbacks(repeatSpeakRunnable)
        AssistantBrain.stopSpeaking()
        finish()
    }

    override fun onDestroy() {
        active = false
        handler.removeCallbacks(repeatSpeakRunnable)
        super.onDestroy()
    }
}
