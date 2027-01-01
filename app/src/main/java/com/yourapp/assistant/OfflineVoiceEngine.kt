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
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

object OfflineVoiceEngine {
    private const val TAG = "OfflineVoiceEngine"

    private const val HI_BUNDLE_URL =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-hi_IN-priyamvada-medium.tar.bz2"
    private const val EN_BUNDLE_URL =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-en_US-amy-low.tar.bz2"

    private var ttsHi: OfflineTts? = null
    private var ttsEn: OfflineTts? = null
    private var audioTrack: AudioTrack? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var isSpeaking = false
    @Volatile var isDownloading = false
        private set

    fun normalizeLang(langCode: String): String =
        if (langCode.lowercase().startsWith("hi")) "hi" else "en"

    fun getModelDir(context: Context, langKey: String = "hi"): File =
        File(context.filesDir, if (langKey == "hi") "voice_hi" else "voice_en")

    fun isModelInstalled(context: Context, langKey: String): Boolean {
        val dir = getModelDir(context, langKey)
        return File(dir, ".sherpa_ok").exists() && File(dir, "model.onnx").exists() &&
               File(dir, "tokens.txt").exists() &&
               File(dir, "espeak-ng-data").isDirectory
    }

    fun initIfReady(context: Context, langKey: String): Boolean {
        if (langKey == "hi" && ttsHi != null) return true
        if (langKey == "en" && ttsEn != null) return true
        if (!isModelInstalled(context, langKey)) return false
        return try {
            val dir = getModelDir(context, langKey)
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
            val engine = OfflineTts(config = OfflineTtsConfig(model = modelConfig))
            if (langKey == "hi") ttsHi = engine else ttsEn = engine
            true
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to init offline TTS for $langKey", e)
            false
        }
    }

    fun downloadVoice(
        context: Context,
        langKey: String,
        onProgress: (String) -> Unit,
        onComplete: (Boolean, String) -> Unit
    ) {
        if (isDownloading) {
            onComplete(false, "Already downloading...")
            return
        }
        isDownloading = true
        val appCtx = context.applicationContext
        Thread {
            val dir = getModelDir(appCtx, langKey)
            try {
                if (dir.exists()) dir.deleteRecursively()
                dir.mkdirs()

                run {
                    val isHi = langKey == "hi"
                    val label = if (isHi) "Hindi" else "English"
                    val url = if (isHi) HI_BUNDLE_URL else EN_BUNDLE_URL
                    mainHandler.post { onProgress("Downloading $label voice...") }
                    val tarFile = File(dir, if (isHi) "hi_priyamvada.tar.bz2" else "en_amy.tar.bz2")
                    downloadFile(url, tarFile) { pct ->
                        mainHandler.post { onProgress("$label voice: $pct%") }
                    }
                    mainHandler.post { onProgress("Extracting $label voice...") }
                    val tmpDir = File(dir, "tmp_extract")
                    tmpDir.mkdirs()
                    extractTarBz2(tarFile, tmpDir)
                    tarFile.delete()

                    val inner = tmpDir.listFiles()?.firstOrNull { it.isDirectory } ?: tmpDir
                    val onnxSrc = inner.listFiles()?.firstOrNull { it.name.endsWith(".onnx") }
                    val tokensSrc = File(inner, "tokens.txt")
                    val espeakSrc = File(inner, "espeak-ng-data")
                    if (onnxSrc == null || !tokensSrc.exists() || !espeakSrc.isDirectory) {
                        throw IllegalStateException("Voice bundle missing required files")
                    }
                    onnxSrc.copyTo(File(dir, "model.onnx"), overwrite = true)
                    tokensSrc.copyTo(File(dir, "tokens.txt"), overwrite = true)
                    espeakSrc.copyRecursively(File(dir, "espeak-ng-data"), overwrite = true)
                    tmpDir.deleteRecursively()
                }
                if (false) {
                    mainHandler.post { onProgress("Downloading English voice...") }
                    val tarFile = File(dir, "en_amy.tar.bz2")
                    downloadFile(EN_BUNDLE_URL, tarFile) { pct ->
                        mainHandler.post { onProgress("English voice: $pct%") }
                    }
                    mainHandler.post { onProgress("Extracting English voice...") }
                    val tmpDir = File(dir, "tmp_extract")
                    tmpDir.mkdirs()
                    extractTarBz2(tarFile, tmpDir)
                    tarFile.delete()

                    // Move extracted inner folder contents into voice_en/
                    val inner = tmpDir.listFiles()?.firstOrNull { it.isDirectory } ?: tmpDir
                    val onnxSrc = inner.listFiles()?.firstOrNull { it.name.endsWith(".onnx") }
                    val tokensSrc = File(inner, "tokens.txt")
                    val espeakSrc = File(inner, "espeak-ng-data")
                    if (onnxSrc == null || !tokensSrc.exists() || !espeakSrc.isDirectory) {
                        throw IllegalStateException("Voice bundle missing required files")
                    }
                    onnxSrc.copyTo(File(dir, "model.onnx"), overwrite = true)
                    tokensSrc.copyTo(File(dir, "tokens.txt"), overwrite = true)
                    espeakSrc.copyRecursively(File(dir, "espeak-ng-data"), overwrite = true)
                    tmpDir.deleteRecursively()
                }

                // Reset cached instance so it reloads cleanly
                if (langKey == "hi") ttsHi = null else ttsEn = null
                val ok = initIfReady(appCtx, langKey)
                isDownloading = false
                mainHandler.post {
                    if (ok) {
                        onComplete(true, if (langKey == "hi") "Hindi HD Voice ready!" else "English HD Voice ready!")
                    } else {
                        onComplete(false, "Downloaded, but failed to initialize voice engine.")
                    }
                }
            } catch (e: Throwable) {
                Log.e(TAG, "HD voice download failed for $langKey", e)
                dir.deleteRecursively()
                isDownloading = false
                mainHandler.post {
                    onComplete(false, "Download failed: ${e.message ?: "check internet"}")
                }
            }
        }.start()
    }

    private fun downloadFile(urlStr: String, dest: File, onPct: (Int) -> Unit) {
        var currentUrl = urlStr
        var conn: HttpURLConnection
        var redirects = 0
        while (true) {
            conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 30_000
                readTimeout = 60_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "MyAIBestie/3.0")
            }
            val code = conn.responseCode
            if (code in listOf(301, 302, 303, 307, 308) && redirects < 6) {
                val loc = conn.getHeaderField("Location") ?: break
                conn.disconnect()
                currentUrl = URL(URL(currentUrl), loc).toString()
                redirects++
                continue
            }
            break
        }
        val code = conn.responseCode
        if (code !in 200..299) {
            conn.disconnect()
            throw IllegalStateException("HTTP $code")
        }
        val total = conn.contentLengthLong
        var read = 0L
        var lastPct = -1
        conn.inputStream.use { input ->
            FileOutputStream(dest).use { output ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    output.write(buf, 0, n)
                    read += n
                    if (total > 0) {
                        val pct = ((read * 100L) / total).toInt().coerceIn(0, 100)
                        if (pct != lastPct && pct % 2 == 0) {
                            lastPct = pct
                            onPct(pct)
                        }
                    }
                }
            }
        }
        conn.disconnect()
    }

    private fun writeTokensFromJson(jsonFile: File, tokensFile: File) {
        val obj = JSONObject(jsonFile.readText(Charsets.UTF_8))
        val map = obj.getJSONObject("phoneme_id_map")
        val sb = StringBuilder()
        val keys = map.keys()
        while (keys.hasNext()) {
            val phoneme = keys.next()
            val arr = map.getJSONArray(phoneme)
            if (arr.length() > 0) {
                val id = arr.getInt(0)
                sb.append(phoneme).append(' ').append(id).append('\n')
            }
        }
        tokensFile.writeText(sb.toString(), Charsets.UTF_8)
    }

    private fun extractTarBz2(archive: File, destDir: File) {
        val destCanonical = destDir.canonicalPath + File.separator
        BufferedInputStream(FileInputStream(archive)).use { bis ->
            BZip2CompressorInputStream(bis, true).use { bzis ->
                TarArchiveInputStream(bzis).use { tis ->
                    var entry = tis.nextTarEntry
                    val buf = ByteArray(16 * 1024)
                    while (entry != null) {
                        val outFile = File(destDir, entry.name)
                        if (!outFile.canonicalPath.startsWith(destCanonical) &&
                            outFile.canonicalPath != destDir.canonicalPath
                        ) {
                            throw SecurityException("Invalid archive path: ${entry.name}")
                        }
                        if (entry.isDirectory) {
                            outFile.mkdirs()
                        } else {
                            outFile.parentFile?.mkdirs()
                            FileOutputStream(outFile).use { fos ->
                                while (true) {
                                    val n = tis.read(buf)
                                    if (n <= 0) break
                                    fos.write(buf, 0, n)
                                }
                            }
                        }
                        entry = tis.nextTarEntry
                    }
                }
            }
        }
    }

    fun speak(
        context: Context,
        text: String,
        langKey: String = "hi",
        onDone: () -> Unit
    ): Boolean {
        if (!initIfReady(context, langKey)) return false
        val engine = (if (langKey == "hi") ttsHi else ttsEn) ?: return false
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
