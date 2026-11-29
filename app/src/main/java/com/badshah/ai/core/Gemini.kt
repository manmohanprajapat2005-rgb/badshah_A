package com.badshah.ai.core

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Online brain. User sirf API key daalta hai - model ka naam kabhi nahi poochha jaata.
 *
 * Model naam ab hardcode nahi: key se Google ki models.list maangi jaati hai aur sabse naya chalne wala
 * Flash model chuna jata hai. (Purane naam jaise gemini-2.0-flash band ho chuke hain aur gemini-2.5-flash
 * naye keys par 404 deta hai - isi wajah se pehle "key accept nahi" jaisa error aata tha.)
 */
object Gemini {
    private const val BASE = "https://generativelanguage.googleapis.com/v1beta"
    private const val LIST_TTL = 6 * 3_600_000L

    // Sirf tab kaam aate hain jab models.list hi na chale.
    private val FALLBACK = listOf(
        "gemini-flash-latest",
        "gemini-3.5-flash",
        "gemini-3.5-flash-lite",
        "gemini-flash-lite-latest",
        "gemini-2.5-flash-lite"
    )

    @Volatile private var cacheKey = ""
    @Volatile private var working: String? = null
    @Volatile private var listed: List<String> = emptyList()
    @Volatile private var listedAt = 0L

    private class Resp(val code: Int, val body: String)
    private class Out(val text: String?, val error: String, val model: String? = null)

    /**
     * Pasted key saaf karta hai: space / newline / quotes / "GEMINI_API_KEY=" / "Bearer " / chhupe hue
     * unicode characters (zero-width space) sab hata deta hai. Key mein sirf A-Z a-z 0-9 - _ . hote hain.
     */
    fun cleanKey(k: String): String {
        var s = k.trim()
        if (s.contains('=')) s = s.substringAfterLast('=')
        s = s.trim().removePrefix("Bearer ").trim()
        return s.filter { (it in 'a'..'z') || (it in 'A'..'Z') || (it in '0'..'9') || it == '-' || it == '_' || it == '.' }
    }

    /** [history] = (fromUser, text) purani baatein; [question] = abhi ka sawal. */
    fun ask(rawKey: String, history: List<Pair<Boolean, String>>, question: String, system: String): String {
        val key = cleanKey(rawKey)
        if (key.isEmpty()) return "Gemini key khali hai. Settings mein key daaliye."
        val out = generate(key, buildContents(history, question), system)
        return out.text ?: out.error
    }

    /** Settings ka "Key test karo" button: asli wajah (HTTP code + Google ka message) dikhata hai. */
    fun test(rawKey: String): String {
        val key = cleanKey(rawKey)
        if (key.isEmpty()) return "❌ Key khali hai. Pehle key paste kijiye."
        resetIfNewKey(key)
        working = null
        listed = emptyList()
        listedAt = 0L
        val lr = try {
            listCall(key)
        } catch (e: Exception) {
            return "❌ Internet / Gemini connection nahi (${e.javaClass.simpleName}). Net check kijiye."
        }
        if (lr.code !in 200..299) {
            val msg = errMessage(lr.body)
            return if (lr.code == 400 || lr.code == 401 || lr.code == 403)
                "❌ Google ne key reject ki (HTTP ${lr.code}): $msg"
            else "❌ Gemini error (HTTP ${lr.code}): $msg"
        }
        val out = generate(key, buildContents(emptyList(), "Sirf ek shabd mein jawab do: haan"), "Reply with one word only.")
        return if (out.text != null) "✅ Key sahi hai. Model: ${out.model}. Jawab: ${out.text.take(40)}"
        else "⚠️ Key valid hai par jawab nahi aaya: ${out.error}"
    }

    // ---------- core ----------
    private fun resetIfNewKey(key: String) {
        if (key != cacheKey) {
            cacheKey = key
            working = null
            listed = emptyList()
            listedAt = 0L
        }
    }

    private fun generate(key: String, contents: JSONArray, system: String): Out {
        resetIfNewKey(key)
        var last = "Gemini se jawab nahi mila."
        val tried = HashSet<String>()
        // pass 0: cache / purani list; pass 1: taaza models.list (agar sab model 404 de rahe hon)
        for (pass in 0..1) {
            val models = candidates(key, fresh = pass == 1).filter { it !in tried }.take(5)
            if (models.isEmpty()) break
            for (m in models) {
                tried += m
                val r = try {
                    call(key, m, contents, system)
                } catch (e: Exception) {
                    return Out(null, "Internet ya Gemini connection mein dikkat (${e.javaClass.simpleName}). Net check kijiye.")
                }
                if (r.code in 200..299) {
                    val text = parse(r.body)
                    if (text != null) { working = m; return Out(text, "", m) }
                    last = "Gemini ne is sawal ka jawab nahi diya (blocked ya khali)."
                    continue
                }
                val msg = errMessage(r.body)
                when {
                    r.code == 401 || (r.code == 400 && (msg.contains("API key", true) || msg.contains("API_KEY", true))) ->
                        return Out(null, "Google ko ye API key sahi nahi lag rahi. AI Studio se key dobara copy karke paste kijiye. ($msg)")
                    r.code == 404 || (r.code == 400 && msg.contains("model", true)) -> {
                        if (working == m) working = null
                        last = "Ye key \"$m\" model use nahi kar sakti ($msg)"
                    }
                    r.code == 403 -> last = "Gemini ne access mana kiya (403): $msg"
                    r.code == 429 -> last = "Gemini ki free limit abhi poori ho gayi hai, thodi der baad try kijiye."
                    else -> last = "Gemini error ${r.code}: $msg"
                }
            }
        }
        return Out(null, last)
    }

    // ---------- model discovery ----------
    private fun candidates(key: String, fresh: Boolean): List<String> {
        val l = discovered(key, fresh)
        val w = working
        return if (l.isNotEmpty()) (listOfNotNull(w).filter { it in l } + l).distinct()
        else (listOfNotNull(w) + FALLBACK).distinct()
    }

    private fun discovered(key: String, fresh: Boolean): List<String> {
        val now = System.currentTimeMillis()
        if (!fresh && listed.isNotEmpty() && now - listedAt < LIST_TTL) return listed
        val r = try { listCall(key) } catch (e: Exception) { return listed }
        if (r.code !in 200..299) return if (fresh) emptyList() else listed
        val names = rank(parseModels(r.body))
        if (names.isNotEmpty()) { listed = names; listedAt = now }
        return names
    }

    private fun parseModels(body: String): List<String> = try {
        val arr = JSONObject(body).optJSONArray("models") ?: JSONArray()
        val out = ArrayList<String>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val methods = o.optJSONArray("supportedGenerationMethods") ?: continue
            var ok = false
            for (j in 0 until methods.length()) if (methods.optString(j) == "generateContent") ok = true
            if (ok) out.add(o.optString("name").removePrefix("models/"))
        }
        out
    } catch (e: Exception) {
        emptyList()
    }

    private val notText = Regex("image|tts|embed|live|audio|vision|robot|computer|aqa|imagen|veo|lyria|custom|learnlm|thinking|exp|native|banana|search|research", RegexOption.IGNORE_CASE)
    private val versioned = Regex("^gemini-(\\d+(?:\\.\\d+)?)-flash(-lite)?(.*)$")
    private val alias = Regex("^gemini-flash(-lite)?-latest$")

    /** Sirf text Flash models: naya version pehle, stable preview se pehle, aliases sabse aakhir mein. */
    private fun rank(all: List<String>): List<String> {
        val scored = ArrayList<Pair<String, Double>>()
        for (n in all) {
            if (!n.startsWith("gemini-") || notText.containsMatchIn(n)) continue
            val v = versioned.find(n)
            if (v != null) {
                val ver = v.groupValues[1].toDoubleOrNull() ?: continue
                val lite = v.groupValues[2].isNotEmpty()
                val rest = v.groupValues[3]
                val stable = rest.isEmpty()
                val preview = rest.contains("preview", true)
                scored += n to (ver * 100 + (if (stable) 50 else if (preview) 0 else 10) + (if (lite) 3 else 0))
            } else if (alias.matches(n)) {
                scored += n to 40.0
            }
        }
        return scored.sortedByDescending { it.second }.map { it.first }.take(8)
    }

    // ---------- http ----------
    private fun http(method: String, url: String, key: String, body: String?): Resp {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 10000
            conn.readTimeout = 30000
            conn.setRequestProperty("x-goog-api-key", key)
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val txt = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            return Resp(code, txt)
        } finally {
            conn.disconnect()
        }
    }

    private fun listCall(key: String): Resp = http("GET", "$BASE/models?pageSize=1000", key, null)

    private fun call(key: String, model: String, contents: JSONArray, system: String): Resp {
        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
            .put("contents", contents)
        return http("POST", "$BASE/models/$model:generateContent", key, body.toString())
    }

    private fun buildContents(history: List<Pair<Boolean, String>>, question: String): JSONArray {
        // Gemini ko user/model ki baari-baari wali list chahiye, pehla user hona chahiye
        val turns = ArrayList<Pair<String, String>>()
        fun add(role: String, text: String) {
            if (text.isBlank()) return
            if (turns.isNotEmpty() && turns.last().first == role) {
                turns[turns.lastIndex] = role to (turns.last().second + "\n" + text)
            } else turns.add(role to text)
        }
        history.forEach { (user, t) -> add(if (user) "user" else "model", t.take(800)) }
        while (turns.isNotEmpty() && turns.first().first != "user") turns.removeAt(0)
        add("user", question)
        val arr = JSONArray()
        turns.forEach { (role, text) ->
            arr.put(JSONObject().put("role", role).put("parts", JSONArray().put(JSONObject().put("text", text))))
        }
        return arr
    }

    private fun parse(body: String): String? = try {
        val parts = JSONObject(body).optJSONArray("candidates")?.optJSONObject(0)
            ?.optJSONObject("content")?.optJSONArray("parts")
        val sb = StringBuilder()
        if (parts != null) for (i in 0 until parts.length()) {
            val p = parts.optJSONObject(i) ?: continue
            if (p.optBoolean("thought", false)) continue
            sb.append(p.optString("text", ""))
        }
        sb.toString().trim().ifEmpty { null }
    } catch (e: Exception) {
        null
    }

    private fun errMessage(body: String): String = try {
        JSONObject(body).optJSONObject("error")?.optString("message").orEmpty().take(160)
    } catch (e: Exception) {
        body.take(120)
    }
}
