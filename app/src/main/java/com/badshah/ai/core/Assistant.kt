
package com.badshah.ai.core

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.speech.SpeechRecognizer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.badshah.ai.data.Prefs
import com.badshah.ai.data.Store
import com.badshah.ai.service.AssistantService
import com.badshah.ai.service.BadshahNotificationListener
import com.badshah.ai.ui.OrbState
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

data class ChatLine(
    val fromUser: Boolean,
    val text: String
)

/**
 * Process-wide assistant hub.
 * Handles voice input, commands, voice output and offline wake word.
 */
object Assistant {

    private var inited = false

    lateinit var app: Context
        private set

    lateinit var prefs: Prefs
        private set

    lateinit var store: Store
        private set

    lateinit var voice: VoiceEngine
        private set

    lateinit var speech: SpeechInput
        private set

    val main = Handler(Looper.getMainLooper())

    var orb by mutableStateOf(OrbState.IDLE)
    var level by mutableStateOf(0f)
    var partial by mutableStateOf("")
    var screen by mutableStateOf("home")
    var tick by mutableIntStateOf(0)

    val chat = mutableStateListOf<ChatLine>()

    val orbListeners =
        CopyOnWriteArrayList<(OrbState) -> Unit>()

    val levelListeners =
        CopyOnWriteArrayList<(Float) -> Unit>()

    @Volatile
    var wakeEnabled = false

    @Volatile
    var manualBusy = false

    // ---------- INITIALIZATION ----------

    fun init(context: Context) {

        if (inited) return

        app = context.applicationContext

        prefs = Prefs(app)
        store = Store.get(app)

        voice = VoiceEngine(app, prefs)
        speech = SpeechInput(app, prefs)

        store.list("chat", 12)
            .reversed()
            .forEach {
                chat.add(
                    ChatLine(
                        it.title == "user",
                        it.body
                    )
                )
            }

        inited = true
    }

    // ---------- UI STATE ----------

    fun setOrb(state: OrbState) {

        main.post {
            orb = state

            orbListeners.forEach { listener ->
                try {
                    listener(state)
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun pushLevel(value: Float) {

        main.post {

            level = value

            levelListeners.forEach { listener ->
                try {
                    listener(value)
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun flashError() {

        setOrb(OrbState.ERROR)

        main.postDelayed({

            if (orb == OrbState.ERROR) {
                setOrb(OrbState.IDLE)
            }

        }, 1800)
    }

    // ---------- PERMISSIONS ----------

    private fun micOk(): Boolean {

        return app.checkSelfPermission(
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun inCall(): Boolean {

        val audioManager =
            app.getSystemService(AudioManager::class.java)

        return audioManager.mode == AudioManager.MODE_IN_CALL ||
            audioManager.mode == AudioManager.MODE_RINGTONE ||
            audioManager.mode == AudioManager.MODE_IN_COMMUNICATION
    }

    // ---------- MICROPHONE CONTROL ----------

    /**
     * Releases wake-word and speech recognition microphone.
     */
    fun quietMic() {

        main.removeCallbacks(wakeRunnable)

        WakeWord.pause()

        try {
            speech.stop()
        } catch (_: Exception) {
        }
    }

    // ---------- MANUAL LISTENING ----------

    fun listenCommand(
        fromWake: Boolean = false,
        replyWindow: Boolean = false
    ) {

        if (!micOk()) {

            reply(
                "Microphone permission chahiye. App kholkar Setup mein allow kijiye.",
                false
            )

            return
        }

        main.post {

            if (manualBusy) return@post

            try {
                voice.stop()
                quietMic()

                manualBusy = true
                partial = ""

                setOrb(OrbState.LISTENING)

                speech.start(

                    partialCb = { recognized ->
                        main.post {
                            if (manualBusy) {
                                partial = recognized
                            }
                        }
                    },

                    levelCb = { value ->
                        pushLevel(value)
                    },

                    finalCb = { text ->

                        main.post {

                            manualBusy = false
                            partial = ""

                            if (text.isNotBlank()) {
                                process(text)
                            } else {
                                onListenError(
                                    SpeechRecognizer.ERROR_NO_MATCH,
                                    fromWake,
                                    replyWindow
                                )
                            }
                        }
                    },

                    errCb = { code ->

                        main.post {

                            manualBusy = false
                            partial = ""

                            onListenError(
                                code,
                                fromWake,
                                replyWindow
                            )
                        }
                    }
                )

            } catch (e: Exception) {

                manualBusy = false

                partial = ""

                flashError()

                reply(
                    "Listening start nahi hui: ${e.message}",
                    false
                )
            }
        }
    }

    fun cancelListening() {

        main.post {

            manualBusy = false
            partial = ""

            try {
                speech.stop()
            } catch (_: Exception) {
            }

            setOrb(OrbState.IDLE)

            resumeWake()
        }
    }

    private fun onListenError(
        code: Int,
        quiet: Boolean,
        replyWindow: Boolean = false
    ) {

        if (replyWindow) {

            Commands.setPending(null)

            setOrb(OrbState.IDLE)

            resumeWake(300)

            return
        }

        val silent =
            code == SpeechRecognizer.ERROR_NO_MATCH ||
                code == SpeechRecognizer.ERROR_SPEECH_TIMEOUT

        if (quiet && silent) {

            setOrb(OrbState.IDLE)

            resumeWake(300)

            return
        }

        when (code) {

            -1 -> reply(
                "Is phone par speech recognition service nahi mili. Google app install/update kijiye.",
                true
            )

            SpeechRecognizer.ERROR_NO_MATCH,
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> reply(
                "Mujhe kuch sunai nahi diya, dobara boliye.",
                true
            )

            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> reply(
                "Microphone permission nahi hai.",
                false
            )

            else -> {

                flashError()

                reply(
                    "Mic error ($code). Dobara try kijiye.",
                    false
                )
            }
        }
    }

    // ---------- COMMAND PROCESSING ----------

    fun process(raw: String) {

        val text = raw.trim()

        if (text.isEmpty()) {
            resumeWake()
            return
        }

        main.post {

            chat.add(
                ChatLine(true, text)
            )

            store.add("chat", "user", text)

            setOrb(OrbState.THINKING)
        }

        thread(name = "badshah-cmd") {

            val output = try {

                Commands.run(app, text)

            } catch (e: Exception) {

                "Kuch gadbad hui: ${e.message}"
            }

            val replyWindow =
                Commands.takeReplyWindow()

            main.post {

                reply(
                    output,
                    true,
                    replyWindow
                )
            }
        }
    }

    // ---------- ASSISTANT REPLY ----------

    fun reply(
        text: String,
        speak: Boolean = true,
        thenReplyWindow: Boolean = false
    ) {

        main.post {

            if (text.isBlank()) {

                setOrb(OrbState.IDLE)

                resumeWake()

                return@post
            }

            chat.add(
                ChatLine(false, text)
            )

            store.add("chat", "ai", text)

            if (speak && prefs.speakReplies) {

                quietMic()

                setOrb(OrbState.SPEAKING)

                voice.speak(text) {

                    afterSpeech(thenReplyWindow)
                }

            } else {

                afterSpeech(thenReplyWindow)
            }
        }
    }

    private fun afterSpeech(
        thenReplyWindow: Boolean
    ) {

        main.post {

            setOrb(OrbState.IDLE)

            if (thenReplyWindow) {

                main.postDelayed(
                    { startReplyWindow() },
                    2000
                )

            } else {

                resumeWake()
            }
        }
    }

    // ---------- EXPLICIT REPLY WINDOW ----------

    /**
     * Starts listening only when an explicitly requested reply
     * window is active.
     */
    private fun startReplyWindow() {

        if (
            manualBusy ||
            voice.isSpeaking ||
            !micOk() ||
            inCall() ||
            BadshahNotificationListener.lastReply == null
        ) {

            resumeWake()

            return
        }

        Commands.setPending(
            Commands.Pending.ComposeReply
        )

        listenCommand(
            fromWake = true,
            replyWindow = true
        )
    }

    // ---------- WHATSAPP ANNOUNCEMENTS ----------

    /**
     * Announces a message without automatically opening microphone.
     *
     * Reply must be explicitly requested by the user.
     */
    fun announceThenListen(text: String) {

        main.post {

            if (
                prefs.silentMode ||
                manualBusy ||
                inCall()
            ) {
                return@post
            }

            quietMic()

            setOrb(OrbState.SPEAKING)

            voice.speak(text, queue = true) {

                if (!voice.isSpeaking) {

                    setOrb(OrbState.IDLE)

                    resumeWake()
                }
            }
        }
    }

    /**
     * Incoming-call announcement.
     */
    fun announceCall(text: String) {

        main.post {

            if (prefs.silentMode) {
                return@post
            }

            quietMic()

            setOrb(OrbState.SPEAKING)

            voice.speak(text) {

                setOrb(OrbState.IDLE)

                resumeWake()
            }
        }
    }

    /**
     * General spoken announcements.
     */
    fun announce(text: String) {

        main.post {

            if (
                prefs.silentMode ||
                manualBusy ||
                inCall()
            ) {
                return@post
            }

            quietMic()

            setOrb(OrbState.SPEAKING)

            voice.speak(text, queue = true) {

                if (!voice.isSpeaking) {

                    setOrb(OrbState.IDLE)

                    resumeWake()
                }
            }
        }
    }

    // ---------- OFFLINE WAKE WORD ----------

    private val wakeRunnable = Runnable {

        if (!wakeEnabled) {
            return@Runnable
        }

        if (
            manualBusy ||
            voice.isSpeaking ||
            orb == OrbState.THINKING ||
            inCall()
        ) {

            resumeWake(1000)

            return@Runnable
        }

        if (!WakeWord.isInstalled(app)) {

            installWake()

            return@Runnable
        }

        WakeWord.start(app) {

            onWake()
        }
    }

    /**
     * Downloads Vosk model.
     *
     * WakeWord.install() itself manages the installing flag.
     * Do not set installing=true here.
     */
    private fun installWake() {

        if (WakeWord.installing) return

        thread(name = "wake-install") {

            val success = try {

                WakeWord.install(app) { message ->

                    WakeWord.updateStatus(message)
                }

            } catch (e: Exception) {

                WakeWord.updateStatus(
                    "Wake installation error: ${e.message}"
                )

                false
            }

            main.post {

                if (success) {

                    WakeWord.updateStatus(
                        "Wake model ready"
                    )

                    if (wakeEnabled) {
                        resumeWake(100)
                    }

                } else {

                    wakeEnabled = false

                    WakeWord.updateStatus(
                        "Model download fail hua. Internet check karke Assistant service dobara ON karo."
                    )
                }
            }
        }
    }

    // ---------- WAKE MANAGEMENT ----------

    fun resumeWake(delay: Long = 400) {

        main.post {

            main.removeCallbacks(wakeRunnable)

            if (wakeEnabled) {

                main.postDelayed(
                    wakeRunnable,
                    delay
                )
            }
        }
    }

    fun startWake() {

        main.post {

            wakeEnabled = true

            resumeWake(300)
        }
    }

    fun stopWake() {

        main.post {

            wakeEnabled = false

            main.removeCallbacks(wakeRunnable)

            WakeWord.pause()
        }
    }

    private fun onWake() {

        if (!wakeEnabled || manualBusy || voice.isSpeaking) {
            return
        }

        AssistantService.showOrb()

        listenCommand(
            fromWake = true
        )
    }

    // ---------- EMERGENCY STOP ----------

    /**
     * Stops microphone, speech, wake word and assistant service.
     */
    fun emergencyStop(context: Context) {

        main.post {

            wakeEnabled = false

            main.removeCallbacks(wakeRunnable)

            WakeWord.pause()

            try {
                speech.stop()
            } catch (_: Exception) {
            }

            try {
                voice.stop()
            } catch (_: Exception) {
            }

            manualBusy = false

            partial = ""

            Commands.setPending(null)

            setOrb(OrbState.IDLE)

            AssistantService.stop(
                context.applicationContext
            )
        }
    }
}
