package com.yourapp.assistant

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class SavedReminder(
    val id: Int,
    val triggerMs: Long,
    val timeLabel: String,
    val message: String
)

object ReminderScheduler {
    private const val TAG = "ReminderScheduler"
    private const val PREFS = "bestie_reminders"
    private const val KEY_LIST = "saved_list"

    fun schedule(context: Context, dateTimeStr: String, message: String): Boolean {
        val triggerMs = parseDateTime(dateTimeStr) ?: return false
        if (triggerMs <= System.currentTimeMillis()) return false

        val cleanMsg = message.ifBlank { "Time for your reminder!" }
        val requestCode = ((triggerMs / 1000L) and 0x7FFFFFFF).toInt()
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, ReminderReceiver::class.java).apply {
            putExtra("reminder_message", cleanMsg)
        }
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
            val label = SimpleDateFormat("dd MMM, hh:mm a", Locale.US).format(Date(triggerMs))
            saveReminder(context, SavedReminder(requestCode, triggerMs, label, cleanMsg))
            Log.i(TAG, "Scheduled reminder for $dateTimeStr ($triggerMs): $cleanMsg")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to schedule reminder", e)
            false
        }
    }

    fun getAll(context: Context): List<SavedReminder> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_LIST, "[]") ?: "[]"
        val now = System.currentTimeMillis()
        val out = mutableListOf<SavedReminder>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val ts = obj.optLong("triggerMs", 0L)
                if (ts > now - 60_000L) {
                    out.add(
                        SavedReminder(
                            id = obj.optInt("id", i),
                            triggerMs = ts,
                            timeLabel = obj.optString("timeLabel", ""),
                            message = obj.optString("message", "")
                        )
                    )
                }
            }
        } catch (_: Exception) {}
        return out.sortedBy { it.triggerMs }
    }

    fun delete(context: Context, reminderId: Int) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, ReminderReceiver::class.java)
        val pending = PendingIntent.getBroadcast(
            context,
            reminderId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        try {
            am.cancel(pending)
        } catch (_: Exception) {}
        val remaining = getAll(context).filter { it.id != reminderId }
        saveAll(context, remaining)
    }

    fun getBriefingSummary(context: Context): String {
        val list = getAll(context)
        if (list.isEmpty()) return "No upcoming reminders."
        val top = list.take(3).joinToString("; ") { "${it.timeLabel}: ${it.message}" }
        return "${list.size} reminder(s): $top"
    }

    private fun saveReminder(context: Context, item: SavedReminder) {
        val list = getAll(context).filter { it.id != item.id }.toMutableList()
        list.add(item)
        saveAll(context, list)
    }

    private fun saveAll(context: Context, list: List<SavedReminder>) {
        val arr = JSONArray()
        for (item in list) {
            arr.put(JSONObject().apply {
                put("id", item.id)
                put("triggerMs", item.triggerMs)
                put("timeLabel", item.timeLabel)
                put("message", item.message)
            })
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_LIST, arr.toString())
            .apply()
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
