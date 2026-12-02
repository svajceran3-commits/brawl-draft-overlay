package com.bsdraft.overlay

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Запросы к Gemini API (бесплатный уровень Google AI Studio). */
object GeminiClient {
    private const val BASE = "https://generativelanguage.googleapis.com/v1beta/models/"

    private fun errorText(raw: String): String {
        return try {
            JSONObject(raw).getJSONObject("error").getString("message")
        } catch (e: Exception) {
            raw.take(200)
        }
    }

    private class ApiError(val code: Int, msg: String) : RuntimeException(msg)

    /** Запасные модели бесплатного уровня, если выбранная перегружена или недоступна. */
    private val FALLBACKS = listOf("gemini-3.5-flash-lite", "gemini-3.1-flash-lite", "gemini-3.6-flash")

    /**
     * Отправляет скриншот и стримит ответ. onText получает накопленный текст целиком.
     * При 503/500/504 (перегрузка) повторяет попытку, при 429/404 или упорной перегрузке
     * переключается на запасную модель.
     */
    fun streamAnswer(
        apiKey: String,
        model: String,
        system: String,
        jpegBase64: String,
        onText: (String) -> Unit
    ): String {
        val chain = LinkedHashSet<String>()
        chain.add(model.trim())
        chain.addAll(FALLBACKS)
        var last: Exception? = null
        var first = true
        for (m in chain) {
            if (!first) onText("Пробую другую модель: " + m + "…")
            first = false
            var attempt = 0
            while (attempt < 2) {
                try {
                    return streamOnce(apiKey, m, system, jpegBase64, onText)
                } catch (e: ApiError) {
                    last = e
                    if (e.code == 503 || e.code == 500 || e.code == 504) {
                        attempt++
                        if (attempt < 2) {
                            onText("Серверы Google заняты, повторяю…")
                            Thread.sleep(2500)
                        }
                    } else if (e.code == 429 || e.code == 404) {
                        break
                    } else {
                        throw RuntimeException("HTTP " + e.code + ": " + e.message)
                    }
                } catch (e: java.net.SocketTimeoutException) {
                    last = e
                    break
                }
            }
        }
        val msg = if (last is ApiError) {
            if (last.code == 429) "Лимит бесплатного уровня исчерпан. Подожди минуту и нажми ▶ Анализ."
            else "Все модели Gemini сейчас заняты (" + last.code + "). Подожди минуту и нажми ▶ Анализ."
        } else {
            "Нет ответа от Gemini. Проверь интернет и нажми ▶ Анализ."
        }
        throw RuntimeException(msg)
    }

    private fun streamOnce(
        apiKey: String,
        model: String,
        system: String,
        jpegBase64: String,
        onText: (String) -> Unit
    ): String {
        val sysInstr = JSONObject()
            .put("parts", JSONArray().put(JSONObject().put("text", system)))
        val image = JSONObject()
            .put(
                "inlineData", JSONObject()
                    .put("mimeType", "image/jpeg")
                    .put("data", jpegBase64)
            )
        val question = JSONObject()
            .put("text", "Что сейчас на экране и что мне пикнуть или забанить?")
        val content = JSONObject()
            .put("role", "user")
            .put("parts", JSONArray().put(image).put(question))
        val body = JSONObject()
            .put("systemInstruction", sysInstr)
            .put("contents", JSONArray().put(content))
            .put(
                "generationConfig", JSONObject()
                    .put("maxOutputTokens", 1500)
                    .put("temperature", 0.4)
            )

        val url = BASE + model.trim() + ":streamGenerateContent?alt=sse"
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.connectTimeout = 15000
        c.readTimeout = 90000
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("x-goog-api-key", apiKey)
        c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

        val code = c.responseCode
        if (code != 200) {
            val raw = c.errorStream?.bufferedReader()?.readText() ?: ""
            throw ApiError(code, errorText(raw))
        }

        val sb = StringBuilder()
        c.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
            var line = reader.readLine()
            while (line != null) {
                if (line.startsWith("data:")) {
                    val data = line.removePrefix("data:").trim()
                    if (data.isNotEmpty() && data != "[DONE]") {
                        val j = JSONObject(data)
                        val cands = j.optJSONArray("candidates")
                        if (cands != null && cands.length() > 0) {
                            val parts = cands.getJSONObject(0)
                                .optJSONObject("content")
                                ?.optJSONArray("parts")
                            if (parts != null) {
                                for (i in 0 until parts.length()) {
                                    val part = parts.getJSONObject(i)
                                    if (!part.optBoolean("thought", false)) {
                                        sb.append(part.optString("text"))
                                    }
                                }
                                onText(sb.toString())
                            }
                        }
                    }
                }
                line = reader.readLine()
            }
        }
        if (sb.isEmpty()) {
            throw RuntimeException("Пустой ответ. Возможно, сработал фильтр. Нажми ▶ Анализ ещё раз.")
        }
        return sb.toString()
    }
}
