
package com.badshah.ai.core

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.SpeechService
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream
import kotlin.concurrent.thread
import org.vosk.android.RecognitionListener as VoskListener

/**
 * Offline "Hey Badshah" detector.
 *
 * Uses Vosk Hindi small model.
 * Model is downloaded once and stored locally.
 * No Gemini API or internet required for wake-word detection
 * after model installation.
 */
object WakeWord {

    private const val MODEL = "vosk-model-small-hi-0.22"

    private const val MODEL_URL =
        "https://alphacephei.com/vosk/models/$MODEL.zip"

    var status by mutableStateOf("")

    @Volatile
    var installing = false

    @Volatile
    private var starting = false

    @Volatile
    private var wanted = false

    private var model: Model? = null
    private var recognizer: Recognizer? = null
    private var svc: SpeechService? = null

    @Volatile
    private var lastFire = 0L

    private val re = Regex("बाद\\s*(शा|सा)")

    /**
     * Updates Compose UI status safely.
     * Different name avoids JVM setter collision.
     */
    private fun updateStatus(message: String) {
        Assistant.main.post {
            status = message
        }
    }

    private fun modelDir(ctx: Context): File {
        return File(ctx.filesDir, "vosk/$MODEL")
    }

    fun isInstalled(ctx: Context): Boolean {
        return File(modelDir(ctx), "am").exists()
    }

    /**
     * Downloads and extracts Vosk model.
     * MUST be called from a background thread.
     */
    fun install(
        ctx: Context,
        progress: (String) -> Unit
    ): Boolean {

        if (installing) return false

        installing = true

        return try {

            val root = File(ctx.filesDir, "vosk")

            if (!root.exists() && !root.mkdirs()) {
                throw IllegalStateException("Cannot create model directory")
            }

            val zip = File(ctx.cacheDir, "vosk-hi.zip")

            val connection =
                URL(MODEL_URL).openConnection() as HttpURLConnection

            connection.connectTimeout = 15000
            connection.readTimeout = 30000
            connection.requestMethod = "GET"

            try {

                val response = connection.responseCode

                if (response != HttpURLConnection.HTTP_OK) {
                    throw IllegalStateException(
                        "Model download failed: HTTP $response"
                    )
                }

                val total = connection.contentLengthLong

                connection.inputStream.use { input ->

                    zip.outputStream().use { output ->

                        val buffer = ByteArray(65536)

                        var downloaded = 0L
                        var lastStep = -1

                        while (true) {

                            val count = input.read(buffer)

                            if (count == -1) break

                            output.write(buffer, 0, count)

                            downloaded += count

                            if (total > 0) {

                                val step =
                                    (downloaded * 10 / total).toInt()

                                if (step != lastStep) {

                                    lastStep = step

                                    progress(
                                        "Wake model download: ${step * 10}%"
                                    )
                                }
                            }
                        }
                    }
                }

            } finally {
                connection.disconnect()
            }

            progress("Wake model unzip ho raha hai...")

            val rootPath =
                root.canonicalPath + File.separator

            ZipInputStream(zip.inputStream()).use { input ->

                var entry = input.nextEntry

                while (entry != null) {

                    val destination = File(root, entry.name)
                    val destinationPath = destination.canonicalPath

                    // Prevent ZIP path traversal.
                    if (!destinationPath.startsWith(rootPath)) {
                        throw SecurityException("Invalid ZIP entry")
                    }

                    if (entry.isDirectory) {

                        destination.mkdirs()

                    } else {

                        destination.parentFile?.mkdirs()

                        destination.outputStream().use { output ->
                            input.copyTo(output)
                        }
                    }

                    input.closeEntry()
                    entry = input.nextEntry
                }
            }

            zip.delete()

            val success = isInstalled(ctx)

            if (success) {
                progress("Wake model successfully installed")
            } else {
                progress("Wake model installation incomplete")
            }

            success

        } catch (e: Exception) {

            zipCleanup(ctx)

            progress("Wake model error: ${e.message}")

            false

        } finally {
            installing = false
        }
    }

    private fun zipCleanup(ctx: Context) {
        try {
            File(ctx.cacheDir, "vosk-hi.zip").delete()
        } catch (_: Exception) {
        }
    }

    /**
     * Starts continuous offline wake-word recognition.
     */
    fun start(
        ctx: Context,
        onHeard: () -> Unit
    ) {

        if (svc != null || starting) return

        if (!isInstalled(ctx)) {
            updateStatus("Wake model not installed")
            return
        }

        starting = true
        wanted = true

        thread(name = "wake-start") {

            try {

                val appContext = ctx.applicationContext

                val m = model ?: Model(
                    modelDir(appContext).absolutePath
                ).also {
                    model = it
                }

                val rec = recognizer ?: Recognizer(
                    m,
                    16000.0f
                ).also {
                    recognizer = it
                }

                rec.reset()

                val service = SpeechService(
                    rec,
                    16000.0f
                )

                service.startListening(
                    object : VoskListener {

                        override fun onPartialResult(
                            hypothesis: String?
                        ) {
                            heard(
                                hypothesis,
                                "partial",
                                onHeard
                            )
                        }

                        override fun onResult(
                            hypothesis: String?
                        ) {
                            heard(
                                hypothesis,
                                "text",
                                onHeard
                            )
                        }

                        override fun onFinalResult(
                            hypothesis: String?
                        ) {
                        }

                        override fun onError(
                            exception: Exception?
                        ) {
                            updateStatus(
                                "Wake error: ${exception?.message}"
                            )
                        }

                        override fun onTimeout() {
                        }
                    }
                )

                if (!wanted) {

                    try {
                        service.stop()
                    } catch (_: Exception) {
                    }

                    try {
                        service.shutdown()
                    } catch (_: Exception) {
                    }

                } else {

                    svc = service

                    updateStatus(
                        "Wake word ON: \"Hey Badshah\" sun raha hoon (offline)"
                    )
                }

            } catch (e: Exception) {

                updateStatus(
                    "Wake word start nahi hua: ${e.message}"
                )

            } finally {

                starting = false
            }
        }
    }

    /**
     * Checks recognized speech for wake word.
     */
    private fun heard(
        hypothesis: String?,
        key: String,
        callback: () -> Unit
    ) {

        if (hypothesis.isNullOrEmpty()) return

        val recognizedText = try {

            JSONObject(hypothesis).optString(key)

        } catch (_: Exception) {

            ""
        }

        if (recognizedText.isEmpty()) return

        if (re.containsMatchIn(recognizedText)) {

            val now = System.currentTimeMillis()

            if (now - lastFire > 3000) {

                lastFire = now

                Assistant.main.post {
                    if (wanted) {
                        callback()
                    }
                }
            }
        }
    }

    /**
     * Releases microphone completely.
     */
    fun pause() {

        wanted = false

        val service = svc

        svc = null

        if (service != null) {

            try {
                service.stop()
            } catch (_: Exception) {
            }

            try {
                service.shutdown()
            } catch (_: Exception) {
            }
        }

        updateStatus("Wake word OFF")
    }
}
