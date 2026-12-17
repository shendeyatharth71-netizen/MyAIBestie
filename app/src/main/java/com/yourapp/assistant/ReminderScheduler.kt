package com.yourapp.assistant

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

object ReminderScheduler {
    private const val TAG = "ReminderScheduler"

    fun schedule(context: Context, dateTimeStr: String, message: String): Boolean {
        val triggerMs = parseDateTime(dateTimeStr) ?: return false
        if (triggerMs <= System.currentTimeMillis()) return false

        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, ReminderReceiver::class.java).apply {
            putExtra("reminder_message", message.ifBlank { "Time for your reminder!" })
        }
        val requestCode = ((triggerMs / 1000L) and 0x7FFFFFFF).toInt()
        val pending = PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerMs, pending)
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerMs, pending)
            }
            Log.i(TAG, "Scheduled reminder for $dateTimeStr ($triggerMs): $message")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to schedule reminder", e)
            false
        }
    }

    private fun parseDateTime(raw: String): Long? {
        val trimmed = raw.trim()
        val fullFmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        try {
            val d = fullFmt.parse(trimmed)
            if (d != null) return d.time
        } catch (_: Exception) {}

        val parts = trimmed.split(":")
        if (parts.size == 2) {
            val h = parts[0].toIntOrNull() ?: return null
            val m = parts[1].toIntOrNull() ?: return null
            val cal = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, h)
                set(Calendar.MINUTE, m)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
                if (timeInMillis <= System.currentTimeMillis()) add(Calendar.DAY_OF_YEAR, 1)
            }
            return cal.timeInMillis
        }
        return null
    }
}
