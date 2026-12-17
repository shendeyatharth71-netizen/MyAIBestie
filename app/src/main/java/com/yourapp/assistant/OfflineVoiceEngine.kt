package com.yourapp.assistant

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import java.io.File

/**
 * Offline neural voice engine powered by sherpa-onnx (Apache 2.0) + Piper VITS voice models.
 * Drop model files into filesDir/voice_hi:
 *   - model.onnx
 *   - tokens.txt
 *   - espeak-ng-data/
 * If files aren't downloaded yet, AssistantBrain seamlessly falls back to Android TTS.
 */
object OfflineVoiceEngine {
    private const val TAG = "OfflineVoiceEngine"
    private var tts: OfflineTts? = null
    private var audioTrack: AudioTrack? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var isSpeaking = false

    fun getModelDir(context: Context): File = File(context.filesDir, "voice_hi")

    fun isModelInstalled(context: Context): Boolean {
        val dir = getModelDir(context)
        return File(dir, "model.onnx").exists() &&
               File(dir, "tokens.txt").exists() &&
               File(dir, "espeak-ng-data").isDirectory
    }

    fun initIfReady(context: Context): Boolean {
        if (tts != null) return true
        if (!isModelInstalled(context)) return false
        return try {
            val dir = getModelDir(context)
            val vitsConfig = OfflineTtsVitsModelConfig(
                model = File(dir, "model.onnx").absolutePath,
                tokens = File(dir, "tokens.txt").absolutePath,
                dataDir = File(dir, "espeak-ng-data").absolutePath
            )
            val modelConfig = OfflineTtsModelConfig(
                vits = vitsConfig,
                numThreads = 2,
                debug = false,
                provider = "cpu"
            )
            tts = OfflineTts(config = OfflineTtsConfig(model = modelConfig))
            true
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to init offline TTS", e)
            false
        }
    }

    fun speak(context: Context, text: String, onDone: () -> Unit): Boolean {
        if (!initIfReady(context)) return false
        val engine = tts ?: return false
        stop()
        isSpeaking = true
        Thread {
            try {
                val audio = engine.generate(text = text, sid = 0, speed = 1.0f)
                val samples = audio.samples
                val sampleRate = audio.sampleRate
                if (!isSpeaking || samples.isEmpty()) {
                    mainHandler.post(onDone)
                    return@Thread
                }
                val pcm = ShortArray(samples.size) { i ->
                    (samples[i].coerceIn(-1f, 1f) * Short.MAX_VALUE).toInt().toShort()
                }
                val minBuf = AudioTrack.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                )
                val track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(maxOf(minBuf, pcm.size * 2))
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
                audioTrack = track
                track.write(pcm, 0, pcm.size)
                track.play()
                val durationMs = ((pcm.size.toDouble() / sampleRate) * 1000).toLong() + 120L
                val end = System.currentTimeMillis() + durationMs
                while (isSpeaking && System.currentTimeMillis() < end) {
                    Thread.sleep(60)
                }
            } catch (e: Throwable) {
                Log.e(TAG, "Offline TTS playback error", e)
            } finally {
                stop()
                mainHandler.post(onDone)
            }
        }.start()
        return true
    }

    fun stop() {
        isSpeaking = false
        try {
            audioTrack?.stop()
            audioTrack?.release()
        } catch (_: Exception) {}
        audioTrack = null
    }
}
