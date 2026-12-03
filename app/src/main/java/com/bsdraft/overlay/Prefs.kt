package com.bsdraft.overlay

import android.content.Context

class Prefs(ctx: Context) {
    companion object {
        /** Поднимай при каждом обновлении встроенной меты: старая скачанная мета сбросится. */
        const val META_REV = 5
        const val DEFAULT_META_URL =
            "https://raw.githubusercontent.com/svajceran3-commits/brawl-draft-overlay/main/app/src/main/assets/meta.txt"
    }

    private val sp = ctx.getSharedPreferences("bs", Context.MODE_PRIVATE)

    init {
        if (sp.getInt("meta_rev", 0) != META_REV) {
            sp.edit().putString("meta", "").putString("meta_date", "").putInt("meta_rev", META_REV).apply()
        }
    }

    private fun g(k: String, d: String = ""): String = sp.getString(k, d) ?: d
    private fun p(k: String, v: String) {
        sp.edit().putString(k, v).apply()
    }

    var apiKey: String
        get() = g("api_key")
        set(v) = p("api_key", v)

    var model: String
        get() = g("model", "gemini-3.5-flash-lite")
        set(v) = p("model", v)

    var nick: String
        get() = g("nick")
        set(v) = p("nick", v)

    var proTeam: String
        get() = g("pro_team")
        set(v) = p("pro_team", v)

    var tag: String
        get() = g("tag")
        set(v) = p("tag", v)

    var brawlToken: String
        get() = g("brawl_token")
        set(v) = p("brawl_token", v)

    var brawlBase: String
        get() = g("brawl_base", "https://bsproxy.royaleapi.dev/v1")
        set(v) = p("brawl_base", v)

    var notes: String
        get() = g("notes")
        set(v) = p("notes", v)

    var profile: String
        get() = g("profile")
        set(v) = p("profile", v)

    var meta: String
        get() = g("meta")
        set(v) = p("meta", v)

    var metaDate: String
        get() = g("meta_date")
        set(v) = p("meta_date", v)

    var metaUrl: String
        get() = g("meta_url", DEFAULT_META_URL)
        set(v) = p("meta_url", v)
}
