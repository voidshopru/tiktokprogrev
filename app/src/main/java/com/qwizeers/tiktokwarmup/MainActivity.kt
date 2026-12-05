package com.qwizeers.tiktokwarmup

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import kotlin.math.max

private val BG = 0xFF0E0F12.toInt()
private val SF = 0xFF1A1C21.toInt()
private val LN = 0xFF2A2D34.toInt()
private val TX = 0xFFF2F3F5.toInt()
private val MU = 0xFFA3A9B4.toInt()
private val GR = 0xFF3DDC97.toInt()
private val RD = 0xFFFF6B6B.toInt()
private val ON_GR = 0xFF06231A.toInt()
private val ON_RD = 0xFF2B0A0A.toInt()

/** Полоска прогресса для дневных лимитов. */
class Bar(ctx: Context) : View(ctx) {
    var value = 0
    var maxValue = 1
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(c: Canvas) {
        val h = height.toFloat()
        val r = h / 2
        p.color = LN
        c.drawRoundRect(0f, 0f, width.toFloat(), h, r, r, p)
        val ratio = value.coerceAtMost(maxValue).toFloat() / maxValue.coerceAtLeast(1)
        if (ratio > 0f) {
            p.color = GR
            c.drawRoundRect(0f, 0f, max(width * ratio, h), h, r, r, p)
        }
    }
}

class MainActivity : AppCompatActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var ttl: TextView
    private lateinit var chip: TextView
    private lateinit var goBtn: TextView
    private lateinit var hintCard: View
    private lateinit var nowText: TextView
    private lateinit var subText: TextView
    private lateinit var recentText: TextView
    private lateinit var logText: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var pages: List<View>
    private lateinit var tabs: List<TextView>
    private lateinit var filterChips: List<TextView>
    private val bars = LinkedHashMap<String, Bar>()
    private val counts = LinkedHashMap<String, TextView>()
    private val fields = LinkedHashMap<String, EditText>()
    private var filter = 0
    private var logKey = ""

    private val errRx = Regex("Ошибка|пропущ|не найден|не установлен", RegexOption.IGNORE_CASE)
    private val actRx = Regex("^(\\d\\d:\\d\\d):\\d\\d (\\w+): (\\d+/\\d+)")
    private val titles = listOf("Главная", "Настройки", "Лог")

    // ---------- Вспомогательные ----------
    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun round(color: Int, r: Int, stroke: Int = 0): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(r).toFloat()
        if (stroke != 0) setStroke(dp(1), stroke)
    }

    private fun tv(text: String, size: Float, color: Int, bold: Boolean = false): TextView = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun LinearLayout.put(v: View, top: Int = 0, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT) {
        addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, if (h > 0) dp(h) else h).apply {
            topMargin = dp(top)
        })
    }

    private fun column(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(16), dp(20), dp(24))
    }

    private fun card(title: String): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = round(SF, 16, LN)
        setPadding(dp(16), dp(16), dp(16), dp(16))
        addView(tv(title.uppercase(), 12f, MU, true))
    }

    private fun button(text: String, bg: Int, fg: Int): TextView = tv(text, 17f, fg, true).apply {
        gravity = Gravity.CENTER
        background = round(bg, 14)
        isClickable = true
    }

    private fun edit(text: String, number: Boolean = false, lines: Int = 1): EditText = EditText(this).apply {
        setText(text)
        setTextColor(TX)
        setHintTextColor(MU)
        textSize = 16f
        background = round(BG, 12, LN)
        setPadding(dp(14), dp(10), dp(14), dp(10))
        minHeight = dp(48)
        if (number) {
            inputType = InputType.TYPE_CLASS_NUMBER
        } else if (lines > 1) {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = lines
            gravity = Gravity.TOP
        }
    }

    private fun labeled(parent: LinearLayout, label: String, key: String, e: EditText, top: Int = 12) {
        parent.put(tv(label, 13f, MU), top)
        parent.put(e, 6)
        fields[key] = e
    }

    private fun twoCols(parent: LinearLayout, a: View, b: View, top: Int = 12) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(a, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) })
        row.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(6) })
        parent.put(row, top)
    }

    private fun field(label: String, key: String, e: EditText): LinearLayout {
        fields[key] = e
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            put(tv(label, 13f, MU))
            put(e, 6)
        }
    }

    // ---------- Экран ----------
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        window.statusBarColor = BG
        window.navigationBarColor = SF
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), 0, dp(20), 0)
        }
        ttl = tv(titles[0], 20f, TX, true)
        chip = tv("Остановлен", 13f, MU, true)
        header.addView(ttl, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(chip)
        root.put(header, 0, 64)
        root.put(View(this).apply { setBackgroundColor(LN) }, 0, 1)

        val frame = FrameLayout(this)
        pages = listOf(homePage(), settingsPage(), logPage())
        pages.forEach { frame.addView(it, FrameLayout.LayoutParams(-1, -1)) }
        root.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
        root.put(
            tv("Нужна помощь? Спросить Claude ›", 13f, GR, true).apply {
                gravity = Gravity.CENTER
                setOnClickListener { askClaude() }
            },
            0, 40
        )

        root.put(View(this).apply { setBackgroundColor(LN) }, 0, 1)
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(SF)
        }
        tabs = titles.mapIndexed { i, t ->
            tv(t, 12f, MU, true).apply {
                gravity = Gravity.CENTER
                setOnClickListener { showTab(i) }
            }
        }
        tabs.forEach { nav.addView(it, LinearLayout.LayoutParams(0, -1, 1f)) }
        root.put(nav, 0, 64)

        setContentView(root)
        loadSettings()
        showTab(0)
    }

    private fun showTab(i: Int) {
        pages.forEachIndexed { j, v -> v.visibility = if (i == j) View.VISIBLE else View.GONE }
        tabs.forEachIndexed { j, t -> t.setTextColor(if (i == j) GR else MU) }
        ttl.text = titles[i]
    }

    private fun homePage(): View {
        val col = column()
        goBtn = button("Старт", GR, ON_GR).apply { setOnClickListener { onGo() } }
        col.put(goBtn, 0, 56)

        val hint = card("Нужно разрешение")
        hint.put(tv("Включите службу «TikTok Warmup» в специальных возможностях. Если Android пишет «доступ запрещён»: Настройки → Приложения → TikTok Warmup → ⋮ → «Разрешить ограниченные настройки».", 14f, MU), 8)
        hintCard = hint
        col.put(hint, 16)

        val now = card("Сейчас")
        nowText = tv("Бот остановлен", 17f, TX, true)
        subText = tv(" ", 14f, MU)
        now.put(nowText, 8)
        now.put(subText, 4)
        col.put(now, 16)

        val today = card("Сегодня")
        for (a in Cfg.actions) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(tv(Cfg.names[a] ?: a, 14f, TX), LinearLayout.LayoutParams(0, -2, 1f))
            val c = tv("0 / 0", 14f, MU)
            counts[a] = c
            row.addView(c)
            today.put(row, 12)
            val bar = Bar(this)
            bars[a] = bar
            today.put(bar, 6, 8)
        }
        col.put(today, 16)

        val recent = card("Последние действия")
        recentText = tv("Пока нет действий", 14f, MU).apply { setLineSpacing(dp(4).toFloat(), 1f) }
        recent.put(recentText, 8)
        col.put(recent, 16)

        return ScrollView(this).apply { addView(col) }
    }

    private fun settingsPage(): View {
        val col = column()

        val s1 = card("Поиск")
        labeled(s1, "Поисковый запрос", "query", edit(""))
        col.put(s1)

        val s2 = card("Дневные лимиты")
        val acts = Cfg.actions
        for (i in acts.indices step 2) {
            val a = field(Cfg.names[acts[i]] ?: acts[i], "lim_${acts[i]}", edit("", true))
            val b = field(Cfg.names[acts[i + 1]] ?: acts[i + 1], "lim_${acts[i + 1]}", edit("", true))
            twoCols(s2, a, b)
        }
        col.put(s2, 16)

        val s3 = card("Паузы и объём")
        twoCols(
            s3,
            field("Пауза от, сек", "pmin", edit("", true)),
            field("Пауза до, сек", "pmax", edit("", true))
        )
        labeled(s3, "Видео за запуск", "videos", edit("", true))
        col.put(s3, 16)

        val s4 = card("Комментарии")
        labeled(s4, "По одному на строку", "comments", edit("", false, 5))
        col.put(s4, 16)

        val s5 = card("Ответы на комментарии")
        labeled(s5, "По одному на строку", "replies", edit("", false, 4))
        col.put(s5, 16)

        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        wrap.addView(ScrollView(this).apply { addView(col) }, LinearLayout.LayoutParams(-1, 0, 1f))
        val save = button("Сохранить", GR, ON_GR).apply {
            textSize = 16f
            setOnClickListener { saveSettings(true) }
        }
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(12))
        }
        bottom.put(save, 0, 52)
        wrap.addView(bottom)
        return wrap
    }

    private fun logPage(): View {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(12))
        }
        val chipsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        filterChips = listOf("Все", "Действия", "Ошибки").mapIndexed { i, t ->
            tv(t, 14f, TX, true).apply {
                gravity = Gravity.CENTER
                setPadding(dp(16), 0, dp(16), 0)
                setOnClickListener {
                    filter = i
                    logKey = ""
                    styleChips()
                    refresh()
                }
            }
        }
        filterChips.forEach {
            chipsRow.addView(it, LinearLayout.LayoutParams(-2, dp(40)).apply { rightMargin = dp(8) })
        }
        styleChips()
        wrap.put(chipsRow)

        logText = tv("Пока пусто", 13f, TX).apply { setLineSpacing(dp(4).toFloat(), 1f) }
        val box = card("События")
        box.put(logText, 8)
        logScroll = ScrollView(this).apply { addView(box) }
        wrap.addView(logScroll, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(12) })

        val copy = button("Копировать лог", SF, TX).apply {
            textSize = 16f
            background = round(SF, 14, LN)
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("log", WarmupAccessibilityService.logLines.toList().joinToString("\n")))
                Toast.makeText(this@MainActivity, "Лог скопирован", Toast.LENGTH_SHORT).show()
            }
        }
        wrap.put(copy, 12, 52)
        return wrap
    }

    private fun styleChips() {
        filterChips.forEachIndexed { i, c ->
            val on = i == filter
            c.setTextColor(if (on) ON_GR else TX)
            c.background = round(if (on) GR else SF, 20, if (on) GR else LN)
        }
    }

    // ---------- Настройки ----------
    private fun loadSettings() {
        fields["query"]?.setText(Cfg.str(this, "query", Cfg.DEF_QUERY))
        for (a in Cfg.actions) fields["lim_$a"]?.setText(Cfg.limit(this, a).toString())
        fields["pmin"]?.setText(Cfg.int(this, "pmin", 4).toString())
        fields["pmax"]?.setText(Cfg.int(this, "pmax", 12).toString())
        fields["videos"]?.setText(Cfg.int(this, "videos", 40).toString())
        fields["comments"]?.setText(Cfg.str(this, "comments", Cfg.DEF_COMMENTS))
        fields["replies"]?.setText(Cfg.str(this, "replies", Cfg.DEF_REPLIES))
    }

    private fun saveSettings(toast: Boolean) {
        fun num(k: String, d: Int): Int = fields[k]!!.text.toString().trim().toIntOrNull() ?: d
        val pmin = num("pmin", 4).coerceAtLeast(1)
        val pmax = num("pmax", 12).coerceAtLeast(pmin)
        Cfg.save(this) { e ->
            e.putString("query", fields["query"]!!.text.toString().trim().ifEmpty { Cfg.DEF_QUERY })
            for (a in Cfg.actions) e.putInt("lim_$a", num("lim_$a", Cfg.defLimit(a)))
            e.putInt("pmin", pmin)
            e.putInt("pmax", pmax)
            e.putInt("videos", num("videos", 40).coerceAtLeast(1))
            e.putString("comments", fields["comments"]!!.text.toString())
            e.putString("replies", fields["replies"]!!.text.toString())
        }
        if (toast) Toast.makeText(this, "Сохранено", Toast.LENGTH_SHORT).show()
        refresh()
    }

    // ---------- Действия ----------
    private fun onGo() {
        val s = WarmupAccessibilityService.instance
        if (s == null) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } else if (s.isWarmupRunning()) {
            s.stopWarmup()
        } else {
            saveSettings(false)
            s.startWarmup()
        }
        refresh()
    }

    /** Копирует отчёт (лог, телефон, счётчики) в буфер и открывает чат Claude с готовым вопросом. */
    private fun askClaude() {
        val log = WarmupAccessibilityService.logLines.toList().takeLast(60)
        val svc = if (WarmupAccessibilityService.instance == null) "выключена" else "включена"
        val today = Cfg.actions.joinToString(", ") { "$it: ${Cfg.count(this, it)}/${Cfg.limit(this, it)}" }
        val report = "Приложение TikTok Warmup (com.qwizeers.tiktokwarmup)\n" +
            "Телефон: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}\n" +
            "Служба специальных возможностей: $svc\n" +
            "Сегодня: $today\n\n" +
            "Лог (последние строки):\n" + (if (log.isEmpty()) "(пусто)" else log.joinToString("\n"))
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("report", report))
        Toast.makeText(this, "Лог скопирован. Вставьте его в чат", Toast.LENGTH_LONG).show()
        val q = "Помоги мне разобраться в приложении TikTok Warmup " +
            "(Android, Kotlin, служба специальных возможностей). " +
            "Сейчас вставлю лог приложения и опишу проблему."
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://claude.ai/new?q=" + Uri.encode(q))))
        } catch (e: Exception) {
            Toast.makeText(this, "Не удалось открыть ссылку", Toast.LENGTH_LONG).show()
        }
    }

    // ---------- Обновление экрана ----------
    private val ticker = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onResume() {
        super.onResume()
        handler.post(ticker)
    }

    override fun onPause() {
        handler.removeCallbacks(ticker)
        super.onPause()
    }

    private fun refresh() {
        val svc = WarmupAccessibilityService.instance
        val running = svc?.isWarmupRunning() == true
        val log = WarmupAccessibilityService.logLines.toList()

        chip.text = if (running) "● Работает" else "Остановлен"
        chip.setTextColor(if (running) GR else MU)

        when {
            svc == null -> {
                goBtn.text = "Включить службу"
                goBtn.setTextColor(ON_GR)
                goBtn.background = round(GR, 14)
            }
            running -> {
                goBtn.text = "Стоп"
                goBtn.setTextColor(ON_RD)
                goBtn.background = round(RD, 14)
            }
            else -> {
                goBtn.text = "Старт"
                goBtn.setTextColor(ON_GR)
                goBtn.background = round(GR, 14)
            }
        }
        hintCard.visibility = if (svc == null) View.VISIBLE else View.GONE

        nowText.text = when {
            svc == null -> "Служба выключена"
            running -> WarmupAccessibilityService.step.ifEmpty { "Запускаю…" }
            else -> "Бот остановлен"
        }
        subText.text = if (running && log.isNotEmpty()) log.last().drop(9) else " "

        for (a in Cfg.actions) {
            val v = Cfg.count(this, a)
            val m = Cfg.limit(this, a)
            counts[a]?.text = "$v / $m"
            bars[a]?.let {
                it.value = v
                it.maxValue = m
                it.invalidate()
            }
        }

        val acts = log.mapNotNull { actRx.find(it) }.takeLast(4).reversed()
        recentText.setTextColor(if (acts.isEmpty()) MU else TX)
        recentText.text = if (acts.isEmpty()) "Пока нет действий" else acts.joinToString("\n") {
            val g = it.groupValues
            "${g[1]}  ${Cfg.names[g[2]] ?: g[2]}  ${g[3]}"
        }

        val rows = log.filter {
            when (filter) {
                1 -> actRx.containsMatchIn(it)
                2 -> errRx.containsMatchIn(it)
                else -> true
            }
        }
        val key = "$filter|${rows.size}|${rows.lastOrNull() ?: ""}"
        if (key != logKey) {
            logKey = key
            val atBottom = logScroll.getChildAt(0).bottom - (logScroll.height + logScroll.scrollY) < dp(80)
            val sb = SpannableStringBuilder()
            for (r in rows) {
                val start = sb.length
                sb.append(r.take(5)).append("  ").append(r.drop(9)).append("\n")
                if (errRx.containsMatchIn(r)) {
                    sb.setSpan(ForegroundColorSpan(RD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            logText.text = if (rows.isEmpty()) "Пока пусто" else sb
            if (atBottom) logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
        }
    }
}
