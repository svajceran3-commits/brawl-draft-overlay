package com.bsdraft.overlay

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Профиль игрока и разбор его последних боёв через API Brawl Stars. */
object BrawlApi {
    private class St {
        var games = 0
        var wins = 0
    }

    private fun get(url: String, token: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000
        c.readTimeout = 30000
        c.setRequestProperty("Authorization", "Bearer " + token)
        c.setRequestProperty("Accept", "application/json")
        val code = c.responseCode
        if (code != 200) {
            val raw = c.errorStream?.bufferedReader()?.readText() ?: ""
            throw RuntimeException("Brawl API " + code + ": " + raw.take(200))
        }
        return c.inputStream.bufferedReader().readText()
    }

    private fun nice(name: String): String =
        name.lowercase().replaceFirstChar { ch -> ch.uppercase() }

    private fun adj(s: St): Int = Math.round((s.wins + 5f) / (s.games + 10f) * 100f)

    private fun top(map: Map<String, St>, limit: Int): String =
        map.entries.sortedByDescending { e -> e.value.games }
            .take(limit)
            .joinToString("; ") { e ->
                e.key + " " + e.value.wins + "/" + e.value.games + " (~" + adj(e.value) + "%)"
            }

    fun profile(base: String, token: String, tagRaw: String): String {
        val tag = tagRaw.trim().uppercase().removePrefix("#")
        require(tag.isNotEmpty()) { "Не указан тег игрока" }
        require(token.isNotBlank()) { "Не указан ключ Brawl API" }
        val root = base.trim().trimEnd('/')

        val player = JSONObject(get(root + "/players/%23" + tag, token))
        val log = JSONObject(get(root + "/players/%23" + tag + "/battlelog", token))

        val sb = StringBuilder()
        sb.append("Игрок ").append(player.optString("name"))
            .append(", трофеев: ").append(player.optInt("trophies")).append(".\n")

        val arr = player.optJSONArray("brawlers") ?: JSONArray()
        val list = ArrayList<JSONObject>()
        for (i in 0 until arr.length()) list.add(arr.getJSONObject(i))
        list.sortByDescending { b -> b.optInt("trophies") }
        sb.append("Бравлеры (Power, трофеи): ")
        sb.append(list.joinToString("; ") { b ->
            nice(b.optString("name")) + " P" + b.optInt("power") + " " + b.optInt("trophies")
        })
        sb.append(".\n")

        val perBrawler = HashMap<String, St>()
        val perMode = HashMap<String, St>()
        val perMap = HashMap<String, St>()
        var counted = 0

        val items = log.optJSONArray("items") ?: JSONArray()
        for (i in 0 until items.length()) {
            val entry = items.getJSONObject(i)
            val battle = entry.optJSONObject("battle") ?: continue
            val result = battle.optString("result")
            if (result != "victory" && result != "defeat") continue
            val teams = battle.optJSONArray("teams") ?: continue

            var mine: String? = null
            for (t in 0 until teams.length()) {
                val team = teams.getJSONArray(t)
                for (k in 0 until team.length()) {
                    val pl = team.getJSONObject(k)
                    if (pl.optString("tag").removePrefix("#").equals(tag, true)) {
                        mine = pl.optJSONObject("brawler")?.optString("name")
                    }
                }
            }
            if (mine == null) continue

            val event = entry.optJSONObject("event")
            val mode = event?.optString("mode").orEmpty().ifEmpty { battle.optString("mode") }
            val map = event?.optString("map").orEmpty()
            val win = result == "victory"
            counted++

            for ((store, key) in listOf(
                perBrawler to nice(mine),
                perMode to mode,
                perMap to (mode + " / " + map)
            )) {
                if (key.isBlank()) continue
                val s = store.getOrPut(key) { St() }
                s.games++
                if (win) s.wins++
            }
        }

        if (counted > 0) {
            sb.append("Последние бои (выборка маленькая, ").append(counted).append(" боёв; ")
                .append("побед/игр, сглаженный винрейт):\n")
            sb.append("По бравлерам: ").append(top(perBrawler, 12)).append(".\n")
            sb.append("По режимам: ").append(top(perMode, 8)).append(".\n")
            sb.append("По картам: ").append(top(perMap, 8)).append(".")
        } else {
            sb.append("Командных боёв с результатом в истории не нашлось.")
        }
        return sb.toString()
    }
}
