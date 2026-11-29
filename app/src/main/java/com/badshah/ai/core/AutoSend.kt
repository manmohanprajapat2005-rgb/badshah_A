package com.badshah.ai.core

import com.badshah.ai.service.BadshahAccessibilityService

/**
 * "Turant bhejo": after we open a WhatsApp chat with the text pre-filled, the Accessibility service taps WhatsApp's Send button.
 * Android has no other legal way to press Send in another app.
 *
 * Safety: Send tabhi dabta hai jab WhatsApp ke message box mein BILKUL wahi text ho jo aapne bola tha.
 * Koi purana draft / galat chat / "number WhatsApp par nahi hai" screen ho to kuch nahi dabta.
 */
object AutoSend {
    private const val WINDOW_MS = 15_000L

    @Volatile private var armedAt = 0L
    @Volatile private var target = ""
    @Volatile private var expected = ""
    @Volatile private var done = false

    private val timeout = Runnable {
        if (!done && armedAt != 0L) {
            armedAt = 0L
            Assistant.announce("Message likh diya hai par Send nahi hua. Aap chat dekhkar Send dabaiye.")
        }
    }

    fun norm(s: CharSequence?): String = s?.toString().orEmpty().replace(Regex("\\s+"), " ").trim()

    fun serviceReady() = BadshahAccessibilityService.instance != null

    fun arm(name: String, message: String): Boolean {
        if (!Assistant.prefs.autoSendWa || !serviceReady()) return false
        target = name
        expected = norm(message)
        done = false
        armedAt = System.currentTimeMillis()
        Assistant.main.removeCallbacks(timeout)
        Assistant.main.postDelayed(timeout, WINDOW_MS)
        return true
    }

    /** WhatsApp khul hi nahi paaya to armed state turant hata do (warna 15 s tak koi bhi WhatsApp screen par Send dab sakta tha). */
    fun disarm() {
        done = true
        armedAt = 0L
        expected = ""
        Assistant.main.removeCallbacks(timeout)
    }

    fun isArmed() = !done && armedAt != 0L && System.currentTimeMillis() - armedAt < WINDOW_MS

    /** True only if the composer text is exactly the message we armed with. */
    fun matches(actual: CharSequence?): Boolean = expected.isNotEmpty() && norm(actual) == expected

    /** Called by the accessibility service right after it tapped Send. */
    fun sent() {
        if (done) return
        done = true
        armedAt = 0L
        expected = ""
        Assistant.main.removeCallbacks(timeout)
        Assistant.announce("$target ko message bhej diya.")
    }
}
