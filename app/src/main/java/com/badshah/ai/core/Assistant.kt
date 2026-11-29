    private fun startReplyWindow() {
        // pending pehle se hai (haan/nahi, kaun sa contact, message bolo) to wahi jawab sunna hai; warna reply-flow shuru karo
        val flow = Commands.hasPending()
        if (manualBusy || voice.isSpeaking || !micOk() || inCall() || (!flow && !BadshahNotificationListener.replyAvailable())) {
            resumeWake(); return
        }
        if (!flow) Commands.setPending(Commands.Pending.ComposeReply)
        listenCommand(fromWake = true, replyWindow = true)
    }

    /** Reads a new message aloud, pauses 2 s, then listens for your reply. */
    fun announceThenListen(text: String) {
        main.post {
            if (prefs.silentMode || manualBusy || inCall()) return@post
            quietMic()
            setOrb(OrbState.SPEAKING)
            voice.speak(text, queue = true) {
                if (!voice.isSpeaking) afterSpeech(true)
            }
        }
    }

    /** Incoming-call announcement: allowed while the phone is ringing (announce() is not). */
    fun announceCall(text: String) {
        main.post {
            if (prefs.silentMode) return@post
            quietMic()
            setOrb(OrbState.SPEAKING)
            voice.speak(text) { setOrb(OrbState.IDLE); resumeWake() }
        }
    }

    /** Spoken announcements (WhatsApp auto-read etc). Never while you are talking or on a call. */
    fun announce(text: String) {
        main.post {
            if (prefs.silentMode || manualBusy) return@post
            val am = app.getSystemService(AudioManager::class.java)
            if (am.mode == AudioManager.MODE_IN_CALL || am.mode == AudioManager.MODE_RINGTONE ||
                am.mode == AudioManager.MODE_IN_COMMUNICATION) return@post
            quietMic()
            setOrb(OrbState.SPEAKING)
            voice.speak(text, queue = true) { if (!voice.isSpeaking) { setOrb(OrbState.IDLE); resumeWake() } }
        }
    }

    // ---------- offline wake word ("Hey Badshah") ----------
    private val wakeRunnable = Runnable {
        if (!wakeEnabled) return@Runnable
        if (manualBusy || voice.isSpeaking || orb == OrbState.THINKING) { resumeWake(1000); return@Runnable }
        if (!WakeWord.isInstalled(app)) { installWake(); return@Runnable }
        WakeWord.start(app) { onWake() }
    }

    private fun installWake() {
        if (WakeWord.installing) return
        WakeWord.installing = true
        thread(name = "wake-install") {
            val ok = WakeWord.install(app) { WakeWord.updateStatus(it) }
            WakeWord.installing = false
            main.post {
                if (ok) { WakeWord.updateStatus("Wake model ready"); resumeWake(100) }
                else {
                    wakeEnabled = false
                    WakeWord.updateStatus("Model download fail hua. Internet check karke Assistant service dobara ON karo.")
                }
            }
        }
    }

    fun resumeWake(delay: Long = 400) {
        main.removeCallbacks(wakeRunnable)
        if (wakeEnabled) main.postDelayed(wakeRunnable, delay)
    }

    fun startWake() { wakeEnabled = true; resumeWake(300) }

    fun stopWake() {
        wakeEnabled = false
        main.removeCallbacks(wakeRunnable)
        WakeWord.pause()
    }

    private fun onWake() {
        AssistantService.showOrb()
        listenCommand(fromWake = true)
    }

    /** Emergency stop: mic, speech, wake word and service all off. */
    fun emergencyStop(ctx: Context) {
        stopWake()
        speech.stop()
        voice.stop()
        manualBusy = false
        Commands.setPending(null)
        setOrb(OrbState.IDLE)
        AssistantService.stop(ctx)
    }
}
