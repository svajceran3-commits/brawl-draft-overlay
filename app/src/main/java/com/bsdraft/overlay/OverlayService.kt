package com.bsdraft.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

class OverlayService : Service() {

    companion object {
        const val ACTION_STOP = "com.bsdraft.overlay.STOP"
        private const val MAX_AUTO_CALLS = 40
    }

    private lateinit var wm: WindowManager
    private lateinit var prefs: Prefs

    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var vdisplay: VirtualDisplay? = null
    private var capThread: HandlerThread? = null
    private var capHandler: Handler? = null

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()

    @Volatile
    private var latest: Bitmap? = null

    @Volatile
    private var forceNext = false

    @Volatile
    private var lastConvert = 0L

    @Volatile
    private var busy = false

    private var lastSig: IntArray? = null
    private var lastCall = 0L
    private var auto = false
    private var autoCalls = 0

    private lateinit var root: LinearLayout
    private lateinit var body: ScrollView
    private lateinit var answer: TextView
    private lateinit var autoBtn: TextView
    private lateinit var lp: WindowManager.LayoutParams

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (projection != null) return START_NOT_STICKY

        prefs = Prefs(this)
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        startInForeground()

        val code = intent?.getIntExtra("code", 0) ?: 0
        val data = readData(intent)
        if (data == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val proj = mpm.getMediaProjection(code, data)
        projection = proj
        proj.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                main.post { stopSelf() }
            }
        }, main)

        startCapture(proj)
        buildOverlay()
        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION")
    private fun readData(i: Intent?): Intent? {
        if (i == null) return null
        return if (Build.VERSION.SDK_INT >= 33) {
            i.getParcelableExtra("data", Intent::class.java)
        } else {
            i.getParcelableExtra<Intent>("data")
        }
    }

    private fun startInForeground() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel("bs", "BS Draft", NotificationManager.IMPORTANCE_LOW)
        )
        val stop = PendingIntent.getService(
            this, 0,
            Intent(this, OverlayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val n = Notification.Builder(this, "bs")
            .setContentTitle("BS Draft работает")
            .setContentText("Нажми, чтобы остановить")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentIntent(stop)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(1, n)
        }
    }

    // ---------- захват экрана ----------

    @Suppress("DEPRECATION")
    private fun metrics(): DisplayMetrics {
        val dm = DisplayMetrics()
        wm.defaultDisplay.getRealMetrics(dm)
        return dm
    }

    private fun capSize(): Pair<Int, Int> {
        val dm = metrics()
        val scale = minOf(1f, 1920f / maxOf(dm.widthPixels, dm.heightPixels))
        val w = (dm.widthPixels * scale).toInt().coerceAtLeast(2)
        val h = (dm.heightPixels * scale).toInt().coerceAtLeast(2)
        return Pair(w, h)
    }

    private fun startCapture(proj: MediaProjection) {
        val t = HandlerThread("bs-cap")
        t.start()
        capThread = t
        capHandler = Handler(t.looper)
        val size = capSize()
        val r = makeReader(size.first, size.second)
        reader = r
        vdisplay = proj.createVirtualDisplay(
            "bs-draft", size.first, size.second, metrics().densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, capHandler
        )
    }

    private fun makeReader(w: Int, h: Int): ImageReader {
        val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        r.setOnImageAvailableListener({ rd ->
            val img = rd.acquireLatestImage()
            if (img != null) {
                try {
                    val now = SystemClock.uptimeMillis()
                    if (forceNext || now - lastConvert > 600) {
                        forceNext = false
                        lastConvert = now
                        latest = toBitmap(img)
                    }
                } finally {
                    img.close()
                }
            }
        }, capHandler)
        return r
    }

    private fun toBitmap(img: Image): Bitmap {
        val w = img.width
        val h = img.height
        val plane = img.planes[0]
        val rowPad = plane.rowStride - plane.pixelStride * w
        val padded = Bitmap.createBitmap(w + rowPad / plane.pixelStride, h, Bitmap.Config.ARGB_8888)
        padded.copyPixelsFromBuffer(plane.buffer)
        if (rowPad == 0) return padded
        val cropped = Bitmap.createBitmap(padded, 0, 0, w, h)
        padded.recycle()
        return cropped
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val vd = vdisplay ?: return
        val size = capSize()
        val old = reader
        val r = makeReader(size.first, size.second)
        reader = r
        vd.resize(size.first, size.second, metrics().densityDpi)
        vd.surface = r.surface
        old?.close()
        latest = null
        lastSig = null
    }

    // ---------- окно поверх игры ----------

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun btn(label: String, click: () -> Unit): TextView {
        val tv = TextView(this)
        tv.text = label
        tv.textSize = 12f
        tv.setTextColor(Color.WHITE)
        tv.setPadding(dp(8), dp(5), dp(8), dp(5))
        val bg = GradientDrawable()
        bg.setColor(0xFF2B3340.toInt())
        bg.cornerRadius = dp(6).toFloat()
        tv.background = bg
        tv.setOnClickListener { click() }
        return tv
    }

    private fun buildOverlay() {
        root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        val rootBg = GradientDrawable()
        rootBg.setColor(0xE6111418.toInt())
        rootBg.cornerRadius = dp(10).toFloat()
        root.background = rootBg
        root.setPadding(dp(6), dp(4), dp(6), dp(6))

        val header = LinearLayout(this)
        header.orientation = LinearLayout.HORIZONTAL
        header.gravity = Gravity.CENTER_VERTICAL

        val handle = TextView(this)
        handle.text = "BS Draft"
        handle.textSize = 12f
        handle.setTextColor(Color.LTGRAY)
        header.addView(handle, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        fun margin(): LinearLayout.LayoutParams {
            val p = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            p.setMargins(dp(4), 0, 0, 0)
            return p
        }

        header.addView(btn("▶ Анализ") { analyze() }, margin())

        autoBtn = btn("Авто") { toggleAuto() }
        header.addView(autoBtn, margin())

        header.addView(btn("–") {
            body.visibility = if (body.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }, margin())

        header.addView(btn("✕") { stopSelf() }, margin())
        root.addView(header)

        answer = TextView(this)
        answer.textSize = 13f
        answer.setTextColor(Color.WHITE)
        answer.setPadding(dp(4), dp(6), dp(4), dp(2))
        answer.text = "Открой драфт и нажми ▶ Анализ"
        body = ScrollView(this)
        body.addView(answer)
        root.addView(body, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(130)))

        lp = WindowManager.LayoutParams(
            dp(270),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        lp.x = dp(8)
        lp.y = dp(8)

        var startX = 0f
        var startY = 0f
        var origX = 0
        var origY = 0
        header.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = e.rawX
                    startY = e.rawY
                    origX = lp.x
                    origY = lp.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = origX + (e.rawX - startX).toInt()
                    lp.y = origY + (e.rawY - startY).toInt()
                    wm.updateViewLayout(root, lp)
                    true
                }
                else -> false
            }
        }

        wm.addView(root, lp)
    }

    private fun say(t: String) {
        answer.text = t
    }

    private fun bundledMeta(): String {
        return try {
            assets.open("meta.txt").bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (e: Exception) {
            ""
        }
    }

    // ---------- анализ ----------

    private fun analyze() {
        if (busy) return
        val bmp = latest
        if (bmp == null) {
            say("Кадра пока нет. Подожди секунду и нажми снова.")
            return
        }
        if (prefs.apiKey.isBlank()) {
            say("Нет ключа Gemini API. Введи его в приложении BS Draft.")
            return
        }
        busy = true
        lastCall = SystemClock.uptimeMillis()
        say("Смотрю на экран…")
        val key = prefs.apiKey
        val model = prefs.model
        val before = bmp
        // Прячем своё окно на мгновение, чтобы оно не закрывало слоты команд на кадре
        forceNext = true
        root.visibility = View.INVISIBLE
        worker.execute {
            try {
                var waited = 0
                while (latest === before && waited < 1200) {
                    Thread.sleep(50)
                    waited += 50
                }
                val frame = latest ?: before
                main.post { root.visibility = View.VISIBLE }
                val images = ArrayList<String>()
                images.add(jpegB64(scaleMax(frame, 1280), 65))
                if (frame.width > frame.height) {
                    val cw = (frame.width * 0.36f).toInt().coerceIn(2, frame.width)
                    val crop = Bitmap.createBitmap(frame, 0, 0, cw, frame.height)
                    images.add(jpegB64(crop, 78))
                }
                runPipeline(key, model, images)
            } catch (e: Exception) {
                main.post { say("Ошибка: " + e.message) }
            } finally {
                main.post { root.visibility = View.VISIBLE }
                busy = false
            }
        }
    }

    // ---------- двухшаговый разбор: чтение драфта и выбор по статистике ----------

    private fun readState(key: String, model: String, images: List<String>): DraftState? {
        for (attempt in 0..1) {
            val raw = GeminiClient.streamAnswer(
                key, model, Prompt.extractSystem(prefs), images,
                "Прочитай драфт на экране и верни JSON.", true, 800
            ) { }
            val st = Engine.parseState(raw)
            if (st != null) return st
        }
        return null
    }

    private fun runPipeline(key: String, model: String, images: List<String>) {
        Engine.load(applicationContext)
        main.post { say("Читаю драфт…") }
        val st = readState(key, model, images)
        if (st == null) {
            main.post { say("Не смог прочитать экран. Нажми ▶ Анализ ещё раз.") }
            return
        }
        if (st.phase != "ban" && st.phase != "pick") {
            main.post { say("Драфт на экране не найден.") }
            return
        }
        val ban = st.phase == "ban"
        val pool = Engine.poolFrom(prefs.profile)
        val pickC = Engine.picks(st, pool)
        val banC = if (ban) Engine.bans(st) else emptyList()
        if (pickC.isEmpty() && banC.isEmpty()) {
            main.post { say("Кандидатов нет. Нажми ▶ Анализ ещё раз.") }
            return
        }
        main.post { say("Выбираю…") }
        var answer = ""
        try {
            answer = GeminiClient.streamAnswer(
                key, model, Prompt.finalSystem(prefs, bundledMeta()), emptyList(),
                buildBrief(st, pickC, banC, pool), false, 400
            ) { }
        } catch (e: Exception) {
            // без объяснений модели остаётся выбор по статистике
        }
        val out = render(ban, answer, pickC, banC)
        main.post { say(out) }
    }

    private fun buildBrief(st: DraftState, pickC: List<Cand>, banC: List<Cand>, pool: Set<String>?): String {
        val ban = st.phase == "ban"
        val sb = StringBuilder()
        sb.append("ФАЗА: ").append(if (ban) "БАН (врагов ещё нет, пик впереди)" else "ПИК").append("\n")
        sb.append("РЕЖИМ И КАРТА: ").append(Engine.mapTitle(st)).append("\n")
        sb.append(Engine.orderLine(st)).append("\n")
        if (!ban) {
            val a = Engine.allies(st)
            val e = Engine.enemies(st)
            sb.append("СОЮЗНИКИ: ").append(if (a.isEmpty()) "никого" else a.joinToString(", ")).append("\n")
            sb.append("ВРАГИ: ").append(if (e.isEmpty()) "никого" else e.joinToString(", ")).append("\n")
        }
        sb.append("ЗАБАНЕНО (нельзя): ")
            .append(if (st.banned.isEmpty()) "неизвестно" else st.banned.joinToString(", ")).append("\n")
        sb.append("КАНДИДАТЫ НА ПИК (лучший первый):\n").append(Engine.candidatesText(pickC))
        if (ban) sb.append("КАНДИДАТЫ НА БАН (лучший первый):\n").append(Engine.candidatesText(banC))
        if (pool != null) sb.append("Кандидаты выбраны из моих бравлеров с Power 11.\n")
        return sb.toString()
    }

    /** Значение строки вида «ТЕГ: значение» из ответа модели. */
    private fun field(text: String, tag: String): String? {
        for (ln in text.lines()) {
            val t = ln.replace("*", "").trim().trimStart('-', '•', ' ')
            if (t.uppercase().startsWith(tag) && t.contains(':')) {
                return t.substringAfter(':').trim()
            }
        }
        return null
    }

    /** Бравлер из ответа, если он есть среди кандидатов; иначе лучший из оставшихся по статистике. */
    private fun choose(v: String?, cands: List<Cand>, skip: Set<String>): String {
        if (v != null) {
            val raw = v.substringBefore("—").substringBefore("(").substringBefore(";").substringBefore(",").trim()
            val c = Engine.canon(raw)
            if (c != null && c !in skip && cands.any { it.name == c }) return c
        }
        return cands.firstOrNull { it.name !in skip }?.name ?: "—"
    }

    /** Итоговый текст: только пик, запасной пик, бан (в фазе бана) и линия. */
    private fun render(ban: Boolean, answer: String, pickC: List<Cand>, banC: List<Cand>): String {
        val pick = choose(field(answer, "ПИК"), pickC, emptySet())
        val backup = choose(field(answer, "ЗАПАС"), pickC, setOf(pick))
        val lv = (field(answer, "ЛИНИЯ") ?: "").lowercase()
        val lane = when {
            lv.isBlank() -> "—"
            lv.startsWith("лев") -> "левая"
            lv.startsWith("прав") -> "правая"
            lv.contains("центр") || lv.startsWith("серед") -> "центр"
            else -> lv.substringBefore("—").trim().take(24)
        }
        val sb = StringBuilder()
        sb.append("ПИК: ").append(pick).append("\n")
        sb.append("ЗАПАСНОЙ ПИК: ").append(backup).append("\n")
        if (ban) {
            sb.append("БАН: ").append(choose(field(answer, "БАН"), banC, setOf(pick, backup))).append("\n")
        }
        sb.append("ЛИНИЯ: ").append(lane)
        return sb.toString()
    }

    private fun scaleMax(b: Bitmap, max: Int): Bitmap {
        val m = maxOf(b.width, b.height)
        if (m <= max) return b
        val k = max.toFloat() / m
        return Bitmap.createScaledBitmap(
            b, (b.width * k).toInt().coerceAtLeast(2), (b.height * k).toInt().coerceAtLeast(2), true
        )
    }

    private fun jpegB64(b: Bitmap, quality: Int): String {
        val out = ByteArrayOutputStream()
        b.compress(Bitmap.CompressFormat.JPEG, quality, out)
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun toggleAuto() {
        auto = !auto
        autoBtn.text = if (auto) "Авто ✓" else "Авто"
        if (auto) {
            autoCalls = 0
            lastSig = null
            main.post(tick)
        } else {
            main.removeCallbacks(tick)
        }
    }

    private fun signature(b: Bitmap): IntArray {
        val s = Bitmap.createScaledBitmap(b, 32, 18, true)
        val px = IntArray(32 * 18)
        s.getPixels(px, 0, 32, 0, 0, 32, 18)
        return IntArray(px.size) { i ->
            (((px[i] shr 16) and 0xFF) + ((px[i] shr 8) and 0xFF) + (px[i] and 0xFF)) / 3
        }
    }

    private fun changedCells(a: IntArray, b: IntArray, mask: BooleanArray): Int {
        var n = 0
        for (i in a.indices) {
            if (!mask[i] && Math.abs(a[i] - b[i]) > 25) n++
        }
        return n
    }

    /** Клетки сетки 32x18, закрытые нашим окном: их игнорируем, чтобы не реагировать на свой текст. */
    private fun overlayMask(): BooleanArray {
        val m = BooleanArray(32 * 18)
        try {
            val loc = IntArray(2)
            root.getLocationOnScreen(loc)
            val dm = metrics()
            val x0 = loc[0].toFloat() / dm.widthPixels * 32
            val x1 = (loc[0] + root.width).toFloat() / dm.widthPixels * 32
            val y0 = loc[1].toFloat() / dm.heightPixels * 18
            val y1 = (loc[1] + root.height).toFloat() / dm.heightPixels * 18
            for (cy in 0 until 18) {
                for (cx in 0 until 32) {
                    if (cx + 1 > x0 && cx < x1 && cy + 1 > y0 && cy < y1) m[cy * 32 + cx] = true
                }
            }
        } catch (e: Exception) {
            // без маски
        }
        return m
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!auto) return
            val b = latest
            if (b != null && !busy && SystemClock.uptimeMillis() - lastCall > 8000) {
                val sig = signature(b)
                val prev = lastSig
                if (prev == null || changedCells(prev, sig, overlayMask()) >= 4) {
                    lastSig = sig
                    autoCalls++
                    if (autoCalls > MAX_AUTO_CALLS) {
                        auto = false
                        autoBtn.text = "Авто"
                        say("Авто-режим остановлен: лимит запросов. Нажми ▶ Анализ.")
                        return
                    }
                    analyze()
                }
            }
            main.postDelayed(this, 1500)
        }
    }

    override fun onDestroy() {
        auto = false
        main.removeCallbacksAndMessages(null)
        try {
            wm.removeView(root)
        } catch (e: Exception) {
            // окно не было создано
        }
        vdisplay?.release()
        reader?.close()
        projection?.stop()
        capThread?.quitSafely()
        worker.shutdownNow()
        super.onDestroy()
    }
}
