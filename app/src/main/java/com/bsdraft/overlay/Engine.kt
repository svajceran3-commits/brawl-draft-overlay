package com.bsdraft.overlay

import android.content.Context
import org.json.JSONObject
import java.util.Locale

class Cand(val name: String, val score: Double, val why: String)

class DraftState(
    val phase: String,
    val mode: String,
    val map: String,
    val blue: List<Pair<Int, String>>,
    val red: List<Pair<Int, String>>,
    val myOrder: Int,
    val turn: Int,
    val banned: List<String>,
    val locked: List<String>,
    val note: String
)

/** Считает баны и контрпики по таблицам статистики, не доверяя памяти модели. */
object Engine {
    private class MapInfo(val name: String, val mode: String, val top: List<Triple<String, Double, Double>>)

    private var loaded = false
    private val brawlers = LinkedHashMap<String, DoubleArray>()
    private val norm = HashMap<String, String>()
    private val counters = HashMap<String, List<Pair<String, Double>>>()
    private val maps = HashMap<String, MapInfo>()

    private fun key(s: String): String = s.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

    private fun fmt(d: Double): String = String.format(Locale.US, "%.1f", d)

    private fun lines(ctx: Context, file: String): List<String> {
        return try {
            ctx.assets.open(file).bufferedReader(Charsets.UTF_8).use { it.readLines() }
        } catch (e: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun load(ctx: Context) {
        if (loaded) return
        for (ln in lines(ctx, "brawlers.txt")) {
            val p = ln.split("|")
            if (p.size < 3) continue
            val name = p[0].trim()
            brawlers[name] = doubleArrayOf(p[1].toDoubleOrNull() ?: 50.0, p[2].toDoubleOrNull() ?: 1.0)
            norm[key(name)] = name
        }
        norm["larryandlawrie"] = "Larry & Lawrie"
        norm["larrylawrie"] = "Larry & Lawrie"
        norm["mrp"] = "Mr. P"
        for (ln in lines(ctx, "counters.txt")) {
            val parts = ln.split("|", limit = 2)
            if (parts.size < 2) continue
            val owner = canon(parts[0].trim()) ?: continue
            val list = ArrayList<Pair<String, Double>>()
            for (item in parts[1].split(", ")) {
                val t = item.trim()
                val sp = t.lastIndexOf(' ')
                if (sp < 0) continue
                val opp = canon(t.substring(0, sp)) ?: continue
                val wr = t.substring(sp + 1).toDoubleOrNull() ?: continue
                list.add(Pair(opp, wr))
            }
            counters[owner] = list
        }
        for (ln in lines(ctx, "maps.txt")) {
            val p = ln.split("|")
            if (p.size < 3) continue
            val top = ArrayList<Triple<String, Double, Double>>()
            for (e in p[2].split(";")) {
                val f = e.split(",")
                if (f.size < 3) continue
                val n = canon(f[0]) ?: continue
                top.add(Triple(n, f[1].toDoubleOrNull() ?: 50.0, f[2].toDoubleOrNull() ?: 1.0))
            }
            maps[key(p[1])] = MapInfo(p[1].trim(), p[0].trim(), top)
        }
        loaded = true
    }

    fun canon(name: String?): String? {
        if (name == null) return null
        val k = key(name)
        if (k.isEmpty()) return null
        return norm[k]
    }

    fun brawlerNames(): List<String> = brawlers.keys.toList()

    fun mapNames(): List<String> = maps.values.map { it.name + " (" + it.mode + ")" }

    fun mapKnown(name: String): Boolean = maps.containsKey(key(name))

    // ---------- чтение состояния, которое вернула модель ----------

    fun parseState(raw: String): DraftState? {
        val a = raw.indexOf('{')
        val b = raw.lastIndexOf('}')
        if (a < 0 || b <= a) return null
        return try {
            val j = JSONObject(raw.substring(a, b + 1))
            fun slots(k: String): List<Pair<Int, String>> {
                val arr = j.optJSONArray(k) ?: return emptyList()
                val out = ArrayList<Pair<Int, String>>()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    out.add(Pair(o.optInt("order", 0), o.optString("brawler", "").trim()))
                }
                return out
            }
            fun strs(k: String): List<String> {
                val arr = j.optJSONArray(k) ?: return emptyList()
                val out = ArrayList<String>()
                for (i in 0 until arr.length()) out.add(arr.optString(i, "").trim())
                return out
            }
            DraftState(
                j.optString("phase", "other").lowercase(Locale.ROOT).trim(),
                j.optString("mode", "unknown"),
                j.optString("map", "unknown"),
                slots("blue_slots"),
                slots("red_slots"),
                j.optInt("my_order", 0),
                j.optInt("turn_order", 0),
                strs("banned"),
                strs("locked"),
                j.optString("unsure", "")
            )
        } catch (e: Exception) {
            null
        }
    }

    /** Мои бравлеры с Power 11 из профиля API; null, если профиля нет или данных мало. */
    fun poolFrom(profile: String): Set<String>? {
        val i = profile.indexOf("Бравлеры (Power, трофеи):")
        if (i < 0) return null
        var seg = profile.substring(i + "Бравлеры (Power, трофеи):".length)
        val end = seg.indexOf(".\n")
        if (end >= 0) seg = seg.substring(0, end)
        val re = Regex("^(.*) P(\\d+) (\\d+)$")
        val out = HashSet<String>()
        for (item in seg.split("; ")) {
            val m = re.find(item.trim()) ?: continue
            val power = m.groupValues[2].toIntOrNull() ?: continue
            val c = canon(m.groupValues[1]) ?: continue
            if (power >= 11) out.add(c)
        }
        return if (out.size >= 8) out else null
    }

    // ---------- баны ----------

    fun bans(st: DraftState): List<Cand> {
        val banned = st.banned.mapNotNull { canon(it) }.toSet()
        val mi = maps[key(st.map)]
        val out = ArrayList<Cand>()
        for ((name, d) in brawlers) {
            if (name in banned) continue
            val e = mi?.top?.firstOrNull { it.first == name }
            val s: Double
            val why: String
            if (e != null && mi != null) {
                s = (e.second - 50.0) * Math.min(e.third / 8.0, 1.0)
                why = "на карте " + mi.name + " винрейт " + fmt(e.second) + "% при выборе " + fmt(e.third) + "%"
            } else {
                s = (d[0] - 50.0) * Math.min(d[1] / 8.0, 1.0) * 0.5
                why = "в Ranked винрейт " + fmt(d[0]) + "% при выборе " + fmt(d[1]) + "%"
            }
            out.add(Cand(name, s, why))
        }
        return out.sortedByDescending { it.score }.take(4)
    }

    // ---------- пики ----------

    fun picks(st: DraftState, pool: Set<String>?): List<Cand> {
        val banned = st.banned.mapNotNull { canon(it) }.toSet()
        val locked = st.locked.mapNotNull { canon(it) }.toSet()
        val taken = (st.blue + st.red).mapNotNull { canon(it.second) }.toSet()
        val enemies = st.red.mapNotNull { canon(it.second) }
        val mi = maps[key(st.map)]
        val unknown = Math.max(0, 3 - enemies.size)
        val out = ArrayList<Cand>()
        for ((name, d) in brawlers) {
            if (name in banned || name in taken || name in locked) continue
            if (pool != null && name !in pool) continue
            var gain = 0.0
            val notes = ArrayList<String>()
            for (e in enemies) {
                val hit = counters[e]?.firstOrNull { it.first == name && it.second < 50.0 }
                if (hit != null) {
                    gain += 50.0 - hit.second
                    notes.add("контрит " + e + " (у " + e + " против него " + fmt(hit.second) + "%)")
                }
            }
            val myRow = counters[name]
            var loss = 0.0
            for (e in enemies) {
                val hit = myRow?.firstOrNull { it.first == e && it.second < 50.0 }
                if (hit != null) {
                    loss += 50.0 - hit.second
                    notes.add("слаб против " + e + " (" + fmt(hit.second) + "%)")
                }
            }
            val me = mi?.top?.firstOrNull { it.first == name }
            val mapScore: Double
            if (me != null && mi != null) {
                mapScore = (me.second - 50.0) * Math.min(me.third / 8.0, 1.0) * 0.5
                notes.add("на карте " + mi.name + " " + fmt(me.second) + "% при выборе " + fmt(me.third) + "%")
            } else {
                mapScore = (d[0] - 50.0) * 0.3
            }
            var expo = 0.0
            if (unknown > 0 && myRow != null) {
                for ((z, w) in myRow) {
                    if (w < 48.0 && z !in banned) {
                        expo += (48.0 - w) * Math.min(brawlers[z]?.get(1) ?: 1.0, 15.0) / 15.0
                    }
                }
                expo *= unknown / 3.0 * 0.5
            }
            val score = gain - loss * 1.5 + mapScore - expo
            out.add(Cand(name, score, if (notes.isEmpty()) "нейтральный, без жёстких контр" else notes.joinToString("; ")))
        }
        return out.sortedByDescending { it.score }.take(4)
    }

    // ---------- тексты ----------

    fun orderLine(st: DraftState): String {
        val b = st.blue.map { it.first }.filter { it > 0 }.sorted().joinToString(",")
        val r = st.red.map { it.first }.filter { it > 0 }.sorted().joinToString(",")
        val sb = StringBuilder("ОЧЕРЕДЬ: синие №" + (if (b.isEmpty()) "?" else b) + ", красные №" + (if (r.isEmpty()) "?" else r))
        if (st.myOrder > 0) {
            sb.append("; я №").append(st.myOrder)
            if (st.turn > 0) {
                if (st.turn == st.myOrder) sb.append(", сейчас мой ход") else sb.append(", сейчас ход №").append(st.turn)
            }
            val before = (st.blue + st.red).filter { it.first in 1 until st.myOrder && canon(it.second) != null }
                .sortedBy { it.first }.map { canon(it.second)!! }
            sb.append("; до меня выбрали: ").append(if (before.isEmpty()) "никто" else before.joinToString(", "))
        } else {
            sb.append("; мой номер не определён")
        }
        return sb.toString()
    }

    fun enemiesLine(st: DraftState, cands: List<Cand>): String {
        val enemies = st.red.mapNotNull { canon(it.second) }
        if (enemies.isEmpty()) return "ВРАГИ: врагов нет"
        val c = cands.take(3).joinToString(", ") { it.name }
        return "ВРАГИ: " + enemies.joinToString(", ") + " → лучшие ответы по статистике: " + c
    }

    fun allies(st: DraftState): List<String> = st.blue.mapNotNull { canon(it.second) }

    fun enemies(st: DraftState): List<String> = st.red.mapNotNull { canon(it.second) }

    fun candidatesText(cands: List<Cand>): String {
        val sb = StringBuilder()
        for ((i, c) in cands.withIndex()) {
            sb.append(i + 1).append(") ").append(c.name).append(" — ").append(c.why)
                .append(" (счёт ").append(fmt(c.score)).append(")\n")
        }
        return sb.toString()
    }

    fun mapTitle(st: DraftState): String {
        val mi = maps[key(st.map)]
        return if (mi != null) mi.name + " (" + mi.mode + ")" else (st.map + " (" + st.mode + ")")
    }
}
