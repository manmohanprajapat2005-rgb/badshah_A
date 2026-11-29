package com.badshah.ai.core

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Gemini REST client. Discovers models available to the supplied key instead of
 * relying on stale hard-coded model IDs. API key is never logged or included in UI errors.
 */
object Gemini {
    // Preferred first, but the model list returned for this exact key is authoritative.
    private val PREFERRED_MODELS = listOf(
        "gemini-3.5-flash-lite",
        "gemini-3.8-flash",
        "gemini-3.1-flash-lite",
        "gemini-3-flash-preview",
        "gemini-2.5-flash-lite",
        "gemini-2.5-flash"
    )

    @Volatile private var working: String? = null
    private class Resp(val code: Int, val body: String)

    fun cleanKey(k: String): String =
        k.trim().trim('"', '\'', '`').filter { !it.isWhitespace() }

    fun ask(rawKey: String, history: List<Pair<Boolean, String>>, question: String, system: String): String {
        val key = cleanKey(rawKey)
        if (key.isEmpty()) return "Gemini API key khali hai. Settings mein Google AI Studio ki key paste kijiye."

        val discovered = listModels(key)
        if (discovered.first != null) {
            val error = discovered.first!!
            return when (error.code) {
                400, 401, 403 -> "Gemini API key accept nahi hui. AI Studio wali key check karein aur Google AI Studio mein Generative Language API access verify karein. (${errMessage(error.body)})"
                else -> "Gemini model list nahi mil paayi (HTTP ${error.code}). Internet, key restrictions aur API access check karein."
            }
        }

        val available = discovered.second
        if (available.isEmpty()) {
            return "Is API key ke liye generateContent support wala Gemini model nahi mila. AI Studio mein key/project aur API access check karein."
        }

        val ordered = buildList {
            working?.takeIf { it in available }?.let(::add)
            PREFERRED_MODELS.filter { it in available }.forEach { if (it !in this) add(it) }
            available.filter { it !in this }.forEach(::add)
        }

        val contents = buildContents(history, question)
        var last = "Gemini se jawab nahi mila."
        for (model in ordered) {
            val r = try {
                call(key, model, contents, system)
            } catch (e: Exception) {
                last = "Internet ya Gemini connection mein dikkat (${e.javaClass.simpleName})."
                continue
            }
            if (r.code in 200..299) {
                val answer = parse(r.body)
                if (answer != null) {
                    working = model
                    return answer
                }
                last = "Gemini ne jawab nahi diya (response blocked ya khali)."
                continue
            }
            val msg = errMessage(r.body)
            when (r.code) {
                401, 403 -> return "Gemini API key ya project permission reject hui. AI Studio key aur API restrictions check karein. ($msg)"
                404 -> last = "Model $model is key ke liye available nahi hai; doosra available model try kar raha hoon."
                429 -> last = "Gemini ki request limit abhi poori hai. Thodi der baad try kijiye."
                else -> last = "Gemini error ${r.code}: $msg"
            }
        }
        return last
    }

    /**
     * Returns Pair(error, available model IDs). Models API output is filtered by
     * supportedGenerationMethods so the app does not call embedding/TTS-only models.
     */
    private fun listModels(key: String): Pair<Resp?, List<String>> {
        val conn = URL("https://generativelanguage.googleapis.com/v1beta/models?pageSize=1000")
            .openConnection() as HttpURLConnection
        return try {
            conn.requestMethod = "GET"
            conn.connectTimeout = 10000
            conn.readTimeout = 15000
            conn.setRequestProperty("x-goog-api-key", key)
            conn.setRequestProperty("Accept", "application/json")
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) return Resp(code, body) to emptyList()
            val arr = JSONObject(body).optJSONArray("models") ?: JSONArray()
            val models = LinkedHashSet<String>()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val methods = item.optJSONArray("supportedGenerationMethods") ?: JSONArray()
                val supportsGenerate = (0 until methods.length()).any {
                    methods.optString(it).equals("generateContent", ignoreCase = true)
                }
                if (!supportsGenerate) continue
                val id = item.optString("name").removePrefix("models/").trim()
                if (id.startsWith("gemini-")) models.add(id)
            }
            null to models.toList()
        } catch (e: Exception) {
            Resp(-1, e.message ?: e.javaClass.simpleName) to emptyList()
        } finally {
            conn.disconnect()
        }
    }

    private fun buildContents(history: List<Pair<Boolean, String>>, question: String): JSONArray {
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

    private fun call(key: String, model: String, contents: JSONArray, system: String): Resp {
        val safeModel = URLEncoder.encode(model, "UTF-8").replace("+", "%20")
        val conn = URL("https://generativelanguage.googleapis.com/v1beta/models/$safeModel:generateContent")
            .openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 10000
            conn.readTimeout = 30000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("x-goog-api-key", key)
            val body = JSONObject()
                .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
                .put("contents", contents)
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val txt = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            return Resp(code, txt)
        } finally {
            conn.disconnect()
        }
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
    } catch (_: Exception) {
        null
    }

    private fun errMessage(body: String): String = try {
        JSONObject(body).optJSONObject("error")?.optString("message").orEmpty().take(180)
    } catch (_: Exception) {
        body.take(140)
    }
}
