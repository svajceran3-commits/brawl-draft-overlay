package com.bsdraft.overlay

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {

    companion object {
        private const val REQ_CAPTURE = 1001
    }

    private lateinit var prefs: Prefs
    private lateinit var status: TextView
    private lateinit var etKey: EditText
    private lateinit var etModel: EditText
    private lateinit var etNick: EditText
    private lateinit var etPro: EditText
    private lateinit var etTag: EditText
    private lateinit var etBrawlToken: EditText
    private lateinit var etBrawlBase: EditText
    private lateinit var etMetaUrl: EditText
    private lateinit var etNotes: EditText
    private val ui = Handler(Looper.getMainLooper())

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun toast(t: String) {
        Toast.makeText(this, t, Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)

        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        }

        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(16), dp(20), dp(16), dp(24))
        col.setBackgroundColor(0xFF0F1216.toInt())

        val title = TextView(this)
        title.text = "BS Draft: помощник по пикам"
        title.textSize = 20f
        title.setTextColor(Color.WHITE)
        col.addView(title)

        val how = TextView(this)
        how.text = "1. Получи бесплатный ключ Gemini API (aistudio.google.com) и введи его.\n" +
            "2. По желанию: тег игрока и ключ Brawl API или заметки о своём пуле.\n" +
            "3. Нажми «Обновить мету» (снимок меты уже встроен в приложение).\n" +
            "4. Нажми «Запустить» и выбери «Весь экран» или Brawl Stars.\n" +
            "5. Открой игру. На драфте жми ▶ Анализ в плавающем окне."
        how.textSize = 13f
        how.setTextColor(0xFFB0B8C4.toInt())
        how.setPadding(0, dp(8), 0, 0)
        col.addView(how)

        etKey = field(col, "Ключ Gemini API (бесплатный)", prefs.apiKey, "", true, 1)
        etModel = field(col, "Модель (gemini-3.5-flash-lite — самая быстрая)", prefs.model, "", false, 1)
        etNick = field(col, "Мой ник в игре (по нему помощник найдёт твою очередь пика)", prefs.nick, "Как в драфте на экране", false, 1)
        etPro = field(col, "Про-команда для ориентира (необязательно: FUT, NAVI, ZETA, Elektros...)", prefs.proTeam, "Например: FUT", false, 1)
        etTag = field(col, "Тег игрока Brawl Stars (необязательно)", prefs.tag, "#ABC123", false, 1)
        etBrawlToken = field(col, "Ключ Brawl API (необязательно)", prefs.brawlToken, "", true, 1)
        etBrawlBase = field(col, "Адрес Brawl API", prefs.brawlBase, "", false, 1)
        etMetaUrl = field(col, "Адрес файла с метой", prefs.metaUrl, "", false, 1)
        etNotes = field(
            col, "Заметки о себе (пул, кого умеешь играть)", prefs.notes,
            "Например: Мортис P11 800 трофеев, Колетт P11, не умею играть за Пайпер", false, 4
        )

        status = TextView(this)
        status.textSize = 13f
        status.setTextColor(0xFF8FD18F.toInt())
        status.setPadding(0, dp(14), 0, dp(4))
        col.addView(status)

        button(col, "Обновить профиль игрока (по тегу)") { updateProfile() }
        button(col, "Обновить мету (из репозитория)") { updateMeta() }
        button(col, "Запустить помощника") { launch() }
        button(col, "Остановить помощника") {
            stopService(Intent(this, OverlayService::class.java))
            toast("Остановлено")
        }

        val sv = ScrollView(this)
        sv.setBackgroundColor(0xFF0F1216.toInt())
        sv.addView(col)
        setContentView(sv)
        refreshStatus()
    }

    private fun field(
        col: LinearLayout,
        label: String,
        value: String,
        hint: String,
        password: Boolean,
        lines: Int
    ): EditText {
        val lb = TextView(this)
        lb.text = label
        lb.textSize = 13f
        lb.setTextColor(0xFFB0B8C4.toInt())
        lb.setPadding(0, dp(14), 0, dp(2))
        col.addView(lb)

        val e = EditText(this)
        e.setText(value)
        e.hint = hint
        e.textSize = 14f
        e.setTextColor(Color.WHITE)
        e.setHintTextColor(0xFF6B7380.toInt())
        if (password) {
            e.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        } else if (lines > 1) {
            e.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            e.minLines = lines
            e.gravity = Gravity.TOP
        } else {
            e.inputType = InputType.TYPE_CLASS_TEXT
        }
        col.addView(e)
        return e
    }

    private fun button(col: LinearLayout, label: String, onClick: () -> Unit) {
        val b = Button(this)
        b.text = label
        b.isAllCaps = false
        b.setOnClickListener { onClick() }
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        lp.topMargin = dp(10)
        col.addView(b, lp)
    }

    private fun saveAll() {
        prefs.apiKey = etKey.text.toString().trim()
        prefs.model = etModel.text.toString().trim().ifEmpty { "gemini-3.5-flash-lite" }
        prefs.nick = etNick.text.toString().trim()
        prefs.proTeam = etPro.text.toString().trim()
        prefs.tag = etTag.text.toString().trim()
        prefs.brawlToken = etBrawlToken.text.toString().trim()
        prefs.brawlBase = etBrawlBase.text.toString().trim().ifEmpty { "https://bsproxy.royaleapi.dev/v1" }
        prefs.notes = etNotes.text.toString().trim()
        prefs.metaUrl = etMetaUrl.text.toString().trim().ifEmpty { Prefs.DEFAULT_META_URL }
    }

    private fun refreshStatus() {
        val key = if (prefs.apiKey.isBlank()) "нет" else "есть"
        val prof = if (prefs.profile.isBlank()) "нет" else "загружен"
        val meta = if (prefs.meta.isBlank()) "встроенная" else prefs.metaDate
        status.text = "Ключ Gemini: " + key + "\nПрофиль из API: " + prof + "\nМета: " + meta
    }

    override fun onPause() {
        super.onPause()
        saveAll()
    }

    private fun updateProfile() {
        saveAll()
        toast("Загружаю профиль…")
        Thread {
            try {
                val text = BrawlApi.profile(prefs.brawlBase, prefs.brawlToken, prefs.tag)
                prefs.profile = text
                ui.post {
                    refreshStatus()
                    toast("Профиль обновлён")
                }
            } catch (e: Exception) {
                ui.post { toast("Ошибка: " + e.message) }
            }
        }.start()
    }

    private fun updateMeta() {
        saveAll()
        toast("Загружаю мету…")
        Thread {
            try {
                val text = MetaFetcher.download(prefs.metaUrl)
                prefs.meta = text
                prefs.metaDate = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
                ui.post {
                    refreshStatus()
                    toast("Мета обновлена")
                }
            } catch (e: Exception) {
                ui.post { toast("Ошибка: " + e.message) }
            }
        }.start()
    }

    private fun launch() {
        saveAll()
        if (prefs.apiKey.isEmpty()) {
            toast("Сначала введи ключ Gemini API")
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            toast("Разреши показ поверх других приложений")
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + packageName))
            )
            return
        }
        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_CAPTURE) return
        if (resultCode == RESULT_OK && data != null) {
            val i = Intent(this, OverlayService::class.java)
            i.putExtra("code", resultCode)
            i.putExtra("data", data)
            startForegroundService(i)
            toast("Помощник запущен. Открой Brawl Stars.")
            moveTaskToBack(true)
        } else {
            toast("Захват экрана не разрешён")
        }
    }
}
