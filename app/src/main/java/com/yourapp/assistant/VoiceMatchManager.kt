package com.yourapp.assistant

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

object VoiceMatchManager {
    private const val PREFS = "bestie_voice_match"
    private const val KEY_PROFILE = "voiceprint_vec"
    private const val KEY_ENABLED = "voice_match_enabled"
    private const val KEY_NICKNAME = "assistant_nickname"
    private const val SAMPLE_RATE = 16000
    private const val NUM_BANDS = 16
    private const val MATCH_THRESHOLD = 0.76

    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile var isRecording = false
        private set

    fun getNickname(context: Context): String {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_NICKNAME, "Bestie") ?: "Bestie"
        return raw.trim().ifEmpty { "Bestie" }
    }

    fun setNickname(context: Context, nickname: String) {
        val clean = nickname.trim().ifEmpty { "Bestie" }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_NICKNAME, clean)
            .apply()
    }

    fun getWakeWords(context: Context): List<String> {
        val nick = getNickname(context).lowercase(Locale.ROOT)
        return listOf(
            "hey $nick",
            "ok $nick",
            "oye $nick",
            "hi $nick",
            "hello $nick",
            "suno $nick",
            nick,
            "hey bestie",
            "bestie",
            "suno",
            "हे $nick",
            "हे बेस्टी",
            "बेस्टी",
            "ओके बेस्टी",
            "सुनो",
            "हे बेस्टि"
        ).distinct()
    }

    fun isEnrolled(context: Context): Boolean =
        !context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_PROFILE, null).isNullOrBlank()

    fun isEnabled(context: Context): Boolean =
        isEnrolled(context) && context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    fun clearProfile(context: Context) {
        val nick = getNickname(context)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(KEY_PROFILE)
            .putBoolean(KEY_ENABLED, false)
            .putString(KEY_NICKNAME, nick)
            .apply()
    }

    fun enroll(
        context: Context,
        durationMs: Long = 2600L,
        onDone: (Boolean, String) -> Unit
    ) {
        val nick = getNickname(context)
        recordAndExtract(context, durationMs) { vec, err ->
            if (vec == null) {
                onDone(false, err ?: "Couldn't hear your voice. Speak louder & try again.")
            } else {
                val encoded = vec.joinToString(",") { String.format(Locale.US, "%.5f", it) }
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(KEY_PROFILE, encoded)
                    .putBoolean(KEY_ENABLED, true)
                    .apply()
                onDone(true, "Voice Match saved! Say 'Hey $nick' clearly.")
            }
        }
    }

    fun verifyNow(
        context: Context,
        durationMs: Long = 1800L,
        onResult: (Boolean, Int, String) -> Unit
    ) {
        val saved = loadProfile(context)
        if (saved == null) {
            onResult(false, 0, "Enroll Voice Match first.")
            return
        }
        recordAndExtract(context, durationMs) { vec, err ->
            if (vec == null) {
                onResult(false, 0, err ?: "No voice detected.")
                return@recordAndExtract
            }
            val score = cosineSimilarity(saved, vec)
            val pct = (score * 100.0).toInt().coerceIn(0, 100)
            val matched = score >= MATCH_THRESHOLD
            onResult(
                matched,
                pct,
                if (matched) "Voice matched ($pct%)" else "Voice didn't match ($pct%)"
            )
        }
    }

    private fun loadProfile(context: Context): DoubleArray? {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_PROFILE, null) ?: return null
        val parts = raw.split(",").mapNotNull { it.toDoubleOrNull() }
        return if (parts.size == NUM_BANDS + 2) parts.toDoubleArray() else null
    }

    private fun recordAndExtract(
        context: Context,
        durationMs: Long,
        callback: (DoubleArray?, String?) -> Unit
    ) {
        if (isRecording) {
            callback(null, "Already recording...")
            return
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            callback(null, "Microphone permission required.")
            return
        }
        isRecording = true
        Thread {
            var recorder: AudioRecord? = null
            try {
                val minBuf = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(SAMPLE_RATE / 4)

                recorder = AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2
                )
                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    throw IllegalStateException("Mic unavailable")
                }

                val totalSamples = (SAMPLE_RATE * durationMs / 1000L).toInt()
                val samples = ShortArray(totalSamples)
                var offset = 0
                val chunk = ShortArray(1024)
                recorder.startRecording()
                while (offset < totalSamples) {
                    val n = recorder.read(chunk, 0, minOf(chunk.size, totalSamples - offset))
                    if (n <= 0) break
                    System.arraycopy(chunk, 0, samples, offset, n)
                    offset += n
                }
                recorder.stop()

                if (offset < SAMPLE_RATE / 2) {
                    mainHandler.post { callback(null, "Recording too short.") }
                    return@Thread
                }
                val vec = extractFeatures(samples, offset)
                mainHandler.post { callback(vec, null) }
            } catch (e: Throwable) {
                mainHandler.post { callback(null, e.message ?: "Voice recording failed.") }
            } finally {
                try { recorder?.release() } catch (_: Exception) {}
                isRecording = false
            }
        }.start()
    }

    private fun extractFeatures(samples: ShortArray, len: Int): DoubleArray? {
        var rmsSum = 0.0
        var zcr = 0
        for (i in 0 until len) {
            val v = samples[i] / 32768.0
            rmsSum += v * v
            if (i > 0 && ((samples[i] >= 0) != (samples[i - 1] >= 0))) zcr++
        }
        val rms = sqrt(rmsSum / len)
        if (rms < 0.010) return null

        val frameSize = 512
        val hop = 256
        val bands = DoubleArray(NUM_BANDS)
        val bandFreqs = DoubleArray(NUM_BANDS) { i -> 120.0 + i * 240.0 }
        var frames = 0
        var start = 0
        while (start + frameSize <= len) {
            var frameEnergy = 0.0
            for (i in 0 until frameSize) {
                val x = samples[start + i] / 32768.0
                frameEnergy += x * x
            }
            if (sqrt(frameEnergy / frameSize) > rms * 0.6) {
                for (b in 0 until NUM_BANDS) {
                    val freq = bandFreqs[b]
                    val w = 2.0 * PI * freq / SAMPLE_RATE
                    var re = 0.0
                    var im = 0.0
                    var i = 0
                    while (i < frameSize) {
                        val x = samples[start + i] / 32768.0
                        val win = 0.54 - 0.46 * cos(2.0 * PI * i / (frameSize - 1))
                        val ang = w * i
                        re += x * win * cos(ang)
                        im -= x * win * sin(ang)
                        i += 2
                    }
                    bands[b] += sqrt(re * re + im * im)
                }
                frames++
            }
            start += hop
        }
        if (frames == 0) return null

        val out = DoubleArray(NUM_BANDS + 2)
        for (b in 0 until NUM_BANDS) {
            out[b] = log10(1.0 + (bands[b] / frames))
        }
        var bandNorm = 0.0
        for (b in 0 until NUM_BANDS) bandNorm += out[b] * out[b]
        val d = sqrt(bandNorm).coerceAtLeast(1e-6)
        for (b in 0 until NUM_BANDS) out[b] /= d

        out[NUM_BANDS] = (zcr.toDouble() / len).coerceIn(0.0, 1.0)
        out[NUM_BANDS + 1] = estimateNormalizedPitch(samples, len)
        return out
    }

    private fun estimateNormalizedPitch(samples: ShortArray, len: Int): Double {
        val window = minOf(len, 2048)
        val start = (len - window) / 2
        val minLag = SAMPLE_RATE / 400
        val maxLag = SAMPLE_RATE / 75
        var bestLag = minLag
        var bestCorr = -1.0
        for (lag in minLag..minOf(maxLag, window / 2)) {
            var corr = 0.0
            for (i in 0 until (window - lag) step 2) {
                val a = samples[start + i].toDouble()
                val b = samples[start + i + lag].toDouble()
                corr += a * b
            }
            if (corr > bestCorr) {
                bestCorr = corr
                bestLag = lag
            }
        }
        val pitchHz = SAMPLE_RATE.toDouble() / bestLag
        return ((pitchHz - 75.0) / 325.0).coerceIn(0.0, 1.0)
    }

    private fun cosineSimilarity(a: DoubleArray, b: DoubleArray): Double {
        var dot = 0.0
        var na = 0.0
        var nb = 0.0
        for (i in a.indices) {
            dot += a[i] * b[i]
            na += a[i] * a[i]
            nb += b[i] * b[i]
        }
        val denom = sqrt(na) * sqrt(nb)
        return if (denom > 1e-9) dot / denom else 0.0
    }
}
