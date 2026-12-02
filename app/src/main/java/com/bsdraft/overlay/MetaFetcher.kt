package com.bsdraft.overlay

import java.net.HttpURLConnection
import java.net.URL

/** Скачивает свежий файл меты из репозитория (должен быть публичным). */
object MetaFetcher {
    fun download(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000
        c.readTimeout = 30000
        val code = c.responseCode
        if (code != 200) {
            throw RuntimeException(
                "Файл меты недоступен (HTTP " + code + "). Репозиторий должен быть публичным. " +
                    "Пока работает встроенная мета."
            )
        }
        val text = c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }.trim()
        if (text.length < 50) throw RuntimeException("Файл меты пустой")
        return text
    }
}
