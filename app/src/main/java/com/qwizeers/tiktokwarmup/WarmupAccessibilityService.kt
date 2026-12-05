package com.qwizeers.tiktokwarmup

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** Настройки и дневные счётчики. */
object Cfg {
    val actions = listOf("follow", "like", "comment", "repost", "copy_link", "reply")
    val names = mapOf(
        "follow" to "Подписки", "like" to "Лайки", "comment" to "Комментарии",
        "repost" to "Репосты", "copy_link" to "Копирование ссылок", "reply" to "Ответы"
    )
    private val defLimits = mapOf(
        "follow" to 30, "like" to 60, "comment" to 10,
        "repost" to 10, "copy_link" to 20, "reply" to 10
    )
    const val DEF_QUERY = "прогрев аккаунта"
    const val DEF_COMMENTS = "Полезно, спасибо!\nКласс, взял на заметку\nИнтересный подход\nЖду продолжения"
    const val DEF_REPLIES = "Согласен!\nСпасибо за мнение\nДа, тоже так думаю"

    private fun p(c: Context): SharedPreferences =
        c.getSharedPreferences("warmup_cfg", Context.MODE_PRIVATE)

    fun defLimit(a: String): Int = defLimits[a] ?: 10
    fun str(c: Context, k: String, d: String): String = p(c).getString(k, d) ?: d
    fun int(c: Context, k: String, d: Int): Int = p(c).getInt(k, d)
    fun lines(c: Context, k: String, d: String): List<String> =
        str(c, k, d).split("\n").map { it.trim() }.filter { it.isNotEmpty() }

    fun save(c: Context, f: (SharedPreferences.Editor) -> Unit) {
        val e = p(c).edit()
        f(e)
        e.apply()
    }

    fun limit(c: Context, a: String): Int = int(c, "lim_$a", defLimit(a))

    private fun roll(c: Context) {
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val sp = p(c)
        if (sp.getString("day", "") != today) {
            val e = sp.edit().putString("day", today)
            for (a in actions) e.putInt("cnt_$a", 0)
            e.apply()
        }
    }

    fun count(c: Context, a: String): Int {
        roll(c)
        return int(c, "cnt_$a", 0)
    }

    fun inc(c: Context, a: String) {
        val n = count(c, a) + 1
        p(c).edit().putInt("cnt_$a", n).apply()
    }
}

class WarmupAccessibilityService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var stopFlag = false
    private var worker: Thread? = null
    private var pkg = "com.zhiliaoapp.musically"
    private val dumped = HashSet<String>()

    private class StopEx : RuntimeException()

    companion object {
        private const val TAG = "TikTokWarmup"

        @Volatile
        var instance: WarmupAccessibilityService? = null
            private set

        @Volatile
        var step: String = ""

        val logLines: MutableList<String> = Collections.synchronizedList(ArrayList<String>())

        fun log(m: String) {
            val t = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
            logLines.add("$t $m")
            while (logLines.size > 200) logLines.removeAt(0)
            Log.d(TAG, m)
        }
    }

    // Подписи кнопок в приложении TikTok (рус/англ). Если что-то не нажимается, правьте здесь.
    private fun rx(s: String) = Regex(s, RegexOption.IGNORE_CASE)
    private val rSearchIcon = rx("^(Поиск|Search|Искать|Найти)$")
    private val rVideosTab = rx("^(Видео|Videos)$")
    private val rUsersTab = rx("^(Аккаунты|Users|Accounts)$")
    private val rFollow = rx("^(Подписаться|Follow)( .*)?$")
    private val rShare = rx("(Поделиться|Share)")
    private val rCopy = rx("(Копировать ссылку|Скопировать ссылку|Copy link)")
    private val rRepost = rx("^(Репост|Repost)( .*)?$|Репостнуть")
    private val rRepostConfirm = rx("^(Репостить|Репост|Repost|Опубликовать)$")
    private val rComments = rx("(Читать или добавить комментар|Read or add comment|комментари|comments?)")
    private val rBox = rx("(Добавить комментарий|Add comment)")
    private val rSend = rx("^(Отправить|Send|Post|Опубликовать)( .*)?$|(Отправить комментарий|Post comment)")
    private val rReply = rx("^(Ответить|Reply)$")
    private val rLike = rx("^(Нравится|Лайк|Like|Поставить лайк)([ .,:].*)?$")

    // Шанс (в %) выполнить действие на каждом видео. Лимиты дня всё равно действуют.
    private val chFollow = 70
    private val chLike = 90
    private val chCopy = 50
    private val chRepost = 40
    private val chComment = 60

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        log("Служба подключена")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() {
        stopWarmup()
    }

    override fun onDestroy() {
        stopWarmup()
        instance = null
        super.onDestroy()
    }

    // ---------- Управление ----------
    fun startWarmup() {
        if (isWarmupRunning()) return
        stopFlag = false
        worker = Thread { runEngine() }.also { it.start() }
    }

    fun stopWarmup() {
        stopFlag = true
    }

    fun isWarmupRunning(): Boolean = worker?.isAlive == true

    private fun resolvePkg(): String? =
        listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill")
            .firstOrNull { packageManager.getLaunchIntentForPackage(it) != null }

    // ---------- Низкий уровень ----------
    private fun nap(minS: Double, maxS: Double) {
        var left = (if (maxS > minS) Random.nextDouble(minS, maxS) else minS) * 1000
        while (left > 0) {
            if (stopFlag) throw StopEx()
            val s = minOf(left, 200.0)
            Thread.sleep(s.toLong())
            left -= s
        }
        if (stopFlag) throw StopEx()
    }

    private fun gesture(g: GestureDescription) {
        val latch = CountDownLatch(1)
        handler.post {
            val cb = object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(d: GestureDescription?) {
                    latch.countDown()
                }

                override fun onCancelled(d: GestureDescription?) {
                    latch.countDown()
                }
            }
            if (!dispatchGesture(g, cb, null)) latch.countDown()
        }
        latch.await(3, TimeUnit.SECONDS)
        Thread.sleep(150)
    }

    private fun tap(x: Float, y: Float, times: Int = 1) {
        val b = GestureDescription.Builder()
        for (i in 0 until times) {
            val p = Path().apply { moveTo(x + i * 3f, y + i * 3f) }
            b.addStroke(GestureDescription.StrokeDescription(p, i * 140L, 60L))
        }
        gesture(b.build())
    }

    private fun swipeUp(short: Boolean) {
        val m = resources.displayMetrics
        val x = m.widthPixels * (0.48f + Random.nextFloat() * 0.04f)
        val y1 = m.heightPixels * (if (short) 0.7f else 0.78f)
        val y2 = m.heightPixels * (if (short) 0.35f else 0.24f)
        val path = Path().apply {
            moveTo(x, y1)
            lineTo(x, y2)
        }
        val dur = 320L + Random.nextLong(0, 160)
        gesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0L, dur)).build())
    }

    /** Листает ряд кнопок в нижней панели «Поделиться» влево. */
    private fun swipeSheetLeft() {
        val m = resources.displayMetrics
        val y = m.heightPixels * 0.82f
        val path = Path().apply {
            moveTo(m.widthPixels * 0.85f, y)
            lineTo(m.widthPixels * 0.2f, y)
        }
        gesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0L, 350L)).build())
    }

    private fun allNodes(): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>()
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 40) return
            out.add(n)
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        var any = false
        for (w in windows) {
            if (w.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue
            val r = w.root ?: continue
            if (r.packageName?.toString() != pkg) continue
            any = true
            walk(r, 0)
        }
        if (!any) walk(rootInActiveWindow, 0)
        return out
    }

    /** Ищет по тексту, подписи (content-description) и подсказке поля ввода. */
    private fun find(r: Regex): List<AccessibilityNodeInfo> = allNodes().filter { n ->
        val t = n.text?.toString() ?: ""
        val d = n.contentDescription?.toString() ?: ""
        val h = n.hintText?.toString() ?: ""
        (t.isNotEmpty() && r.containsMatchIn(t)) ||
            (d.isNotEmpty() && r.containsMatchIn(d)) ||
            (h.isNotEmpty() && r.containsMatchIn(h))
    }

    /** Из нескольких совпадений берёт то, что справа (панель кнопок видео находится справа). */
    private fun pickRight(list: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        val w = resources.displayMetrics.widthPixels
        val right = list.filter {
            val r = Rect()
            it.getBoundsInScreen(r)
            r.centerX() > w * 0.75
        }
        return right.firstOrNull() ?: list.firstOrNull()
    }

    private fun click(n: AccessibilityNodeInfo): Boolean {
        var c: AccessibilityNodeInfo? = n
        var depth = 0
        while (c != null && !c.isClickable && depth < 6) {
            c = c.parent
            depth++
        }
        if (c != null && c.isClickable && c.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        val r = Rect()
        n.getBoundsInScreen(r)
        if (r.width() > 0 && r.height() > 0) {
            tap(r.exactCenterX(), r.exactCenterY())
            return true
        }
        return false
    }

    private fun back() {
        performGlobalAction(GLOBAL_ACTION_BACK)
        nap(0.5, 1.0)
    }

    private fun imeShown(): Boolean = windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }

    private fun inputNode(): AccessibilityNodeInfo? {
        val all = allNodes()
        return all.firstOrNull { it.isEditable && it.isFocused }
            ?: all.firstOrNull { it.isFocused && it.className?.toString()?.contains("EditText") == true }
            ?: all.firstOrNull { it.isEditable }
    }

    private fun setText(n: AccessibilityNodeInfo, t: String) {
        val a = Bundle()
        a.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, t)
        n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, a)
    }

    /**
     * Вводит текст. human=true: набор "по буквам" (комментарии), false: сразу целиком (поисковый запрос).
     * Поле ищется заново перед каждым шагом, и в конце проверяется, что текст действительно появился.
     */
    private fun typeText(text: String, human: Boolean): Boolean {
        var n = inputNode() ?: return false
        if (human) {
            var i = 1
            while (i < text.length) {
                if (!Character.isHighSurrogate(text[i - 1])) {
                    n = inputNode() ?: n
                    setText(n, text.substring(0, i))
                    nap(0.05, 0.16)
                }
                i += if (Random.nextInt(3) == 0) 2 else 1
            }
        }
        repeat(3) {
            n = inputNode() ?: n
            setText(n, text)
            nap(0.3, 0.6)
            if (inputNode()?.text?.toString() == text) return true
        }
        return inputNode()?.text?.isNotEmpty() == true
    }

    private fun send() {
        val s = find(rSend).firstOrNull { !it.isEditable }
        if (s != null) {
            click(s)
        } else if (Build.VERSION.SDK_INT >= 30) {
            inputNode()?.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }
        nap(1.0, 1.8)
    }

    private fun tapNode(n: AccessibilityNodeInfo): Boolean {
        val r = Rect()
        n.getBoundsInScreen(r)
        if (r.width() <= 0 || r.height() <= 0) return false
        tap(r.exactCenterX(), r.exactCenterY())
        return true
    }

    private fun doubleTap(x: Float, y: Float) {
        val b = GestureDescription.Builder()
        b.addStroke(GestureDescription.StrokeDescription(Path().apply { moveTo(x, y) }, 0L, 40L))
        b.addStroke(GestureDescription.StrokeDescription(Path().apply { moveTo(x + 2f, y + 2f) }, 110L, 40L))
        gesture(b.build())
    }

    /** Лог правой панели видео: положение (в % высоты экрана) и подпись кнопок; * = кликабельно. */
    private fun dumpRight(title: String) {
        val m = resources.displayMetrics
        val parts = ArrayList<String>()
        for (n in allNodes()) {
            val r = Rect()
            n.getBoundsInScreen(r)
            if (r.width() <= 0 || r.centerX() <= m.widthPixels * 0.75) continue
            val label = (n.contentDescription?.toString() ?: n.text?.toString() ?: "").trim()
            if (!n.isClickable && label.isEmpty()) continue
            parts.add("${r.centerY() * 100 / m.heightPixels}%:" + label.take(25) + (if (n.isClickable) "*" else ""))
            if (parts.size >= 14) break
        }
        log("$title: " + parts.joinToString(" | "))
    }

    /** Пишет в лог, какие надписи сейчас видны на экране (чтобы подобрать подписи кнопок). */
    private fun dumpLabels() {
        val labels = LinkedHashSet<String>()
        for (n in allNodes()) {
            val t = n.text?.toString()?.trim() ?: ""
            val d = n.contentDescription?.toString()?.trim() ?: ""
            if (t.isNotEmpty() && t.length < 40) labels.add(t)
            if (d.isNotEmpty() && d.length < 40) labels.add(d)
            if (labels.size >= 30) break
        }
        log("Вижу на экране: " + labels.joinToString(" | "))
    }

    /** Пишет диагностику один раз за запуск на каждый вид проблемы, чтобы не засорять лог. */
    private fun dumpOnce(key: String, what: String) {
        if (dumped.add(key)) {
            log("Шаг пропущен: $what")
            dumpLabels()
        }
    }

    // ---------- Лимиты ----------
    private fun can(a: String): Boolean = Cfg.count(this, a) < Cfg.limit(this, a)

    private fun done(a: String) {
        Cfg.inc(this, a)
        log("$a: ${Cfg.count(this, a)}/${Cfg.limit(this, a)}")
        nap(Cfg.int(this, "pmin", 4).toDouble(), Cfg.int(this, "pmax", 12).toDouble())
    }

    // ---------- Поиск ----------
    /** Открывает поиск в приложении, вводит запрос и запускает его. */
    private fun searchQuery(): Boolean {
        val q = Cfg.str(this, "query", Cfg.DEF_QUERY)
        step = "Поиск"
        log("Ищу: $q")
        val icon = find(rSearchIcon).firstOrNull { !it.isEditable }
        if (icon == null) {
            log("Ошибка: не нашёл кнопку поиска")
            dumpLabels()
            return false
        }
        click(icon)
        nap(2.0, 3.0)
        if (!typeText(q, false)) {
            log("Ошибка: не получилось ввести запрос")
            dumpLabels()
            return false
        }
        nap(1.0, 1.8)
        val go = find(rSearchIcon).firstOrNull { !it.isEditable }
        if (go != null) {
            click(go)
        } else if (Build.VERSION.SDK_INT >= 30) {
            inputNode()?.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        } else {
            log("Ошибка: не нашёл кнопку запуска поиска")
            dumpLabels()
            return false
        }
        nap(5.0, 8.0)
        return true
    }

    /** Мы внутри плеера видео (есть кнопка «Поделиться», а вкладок результатов поиска уже нет). */
    private fun inVideo(): Boolean = find(rShare).isNotEmpty() && find(rUsersTab).isEmpty()

    /** Открывает первое видео из результатов поиска и проверяет, что оно открылось. */
    private fun openFirstVideo(): Boolean {
        val m = resources.displayMetrics
        val w = m.widthPixels
        val h = m.heightPixels

        val tiles = ArrayList<Rect>()
        for (n in allNodes()) {
            if (!n.isClickable) continue
            val r = Rect()
            n.getBoundsInScreen(r)
            if (r.width() > w * 0.3 && r.width() < w * 0.9 && r.height() > h * 0.15 && r.top > h * 0.18) {
                tiles.add(r)
            }
        }
        tiles.sortWith(compareBy<Rect>({ it.top }, { it.left }))
        for (r in tiles.take(3)) {
            tap(r.exactCenterX(), r.exactCenterY())
            nap(3.0, 4.5)
            if (inVideo()) return true
        }

        val spots = listOf(0.27f to 0.40f, 0.27f to 0.33f, 0.27f to 0.48f, 0.73f to 0.40f)
        for ((fx, fy) in spots) {
            tap(w * fx, h * fy)
            nap(3.0, 4.5)
            if (inVideo()) return true
        }

        log("Ошибка: не получилось открыть видео из результатов")
        dumpLabels()
        return false
    }

    // ---------- Действия на видео ----------
    private fun doFollow() {
        if (!can("follow")) return
        val f = pickRight(find(rFollow).filter { !it.isEditable })
        if (f == null) {
            dumpOnce("follow", "нет кнопки «Подписаться» (возможно, уже подписаны)")
            return
        }
        if (!tapNode(f)) return
        nap(1.5, 2.5)
        if (!inVideo()) back() // случайно открыли профиль
        if (find(rFollow).any { !it.isEditable }) {
            click(f)
            nap(1.5, 2.5)
            if (!inVideo()) back()
        }
        if (find(rFollow).any { !it.isEditable }) {
            if (dumped.add("followfail")) {
                log("Подписка не сработала: кнопка «Подписаться» осталась")
                dumpRight("Правая панель")
            }
            return
        }
        done("follow")
    }

    private fun doLike() {
        if (!can("like")) return
        val node = pickRight(find(rLike).filter { !it.isEditable })
        if (node != null && tapNode(node)) {
            done("like")
            return
        }
        if (dumped.add("likebtn")) {
            log("Кнопка лайка не найдена, ставлю двойным тапом")
            dumpRight("Правая панель")
        }
        val m = resources.displayMetrics
        doubleTap(m.widthPixels * 0.45f, m.heightPixels * 0.45f)
        done("like")
    }

    private fun openShare(): Boolean {
        val s = pickRight(find(rShare).filter { !it.isEditable })
        if (s == null) {
            dumpOnce("share", "нет кнопки «Поделиться»")
            return false
        }
        click(s)
        nap(1.5, 2.5)
        return true
    }

    /** Ищет пункт в нижней панели «Поделиться»; если не виден, листает ряд влево. */
    private fun shareItem(pat: Regex): AccessibilityNodeInfo? {
        find(pat).firstOrNull()?.let { return it }
        if (dumped.add("sheet")) {
            log("Пункт панели «Поделиться» не найден сразу")
            dumpLabels()
        }
        repeat(2) {
            swipeSheetLeft()
            nap(0.8, 1.4)
            find(pat).firstOrNull()?.let { return it }
        }
        return null
    }

    private fun closeShare() {
        if (find(rCopy).isNotEmpty() || find(rRepost).isNotEmpty()) back()
    }

    private fun doCopy() {
        if (!can("copy_link") || !openShare()) return
        val t = shareItem(rCopy)
        if (t != null) {
            click(t)
            done("copy_link")
        } else {
            dumpOnce("copy", "нет пункта «Копировать ссылку»")
            closeShare()
        }
    }

    private fun doRepost() {
        if (!can("repost") || !openShare()) return
        val t = shareItem(rRepost)
        if (t != null) {
            click(t)
            nap(1.5, 2.5)
            find(rRepostConfirm).firstOrNull { !it.isEditable }?.let { click(it) }
            done("repost")
        } else {
            dumpOnce("repost", "нет пункта «Репост»")
            closeShare()
        }
    }

    /** Закрывает клавиатуру и панель комментариев, не выходя из видео. */
    private fun closeComments() {
        repeat(3) {
            if (imeShown()) {
                back()
            } else if (find(rBox).isNotEmpty() || find(rReply).isNotEmpty()) {
                back()
            } else {
                return
            }
        }
    }

    private fun doComments() {
        if (!(can("comment") || can("reply"))) return
        val comments = Cfg.lines(this, "comments", Cfg.DEF_COMMENTS)
        val replies = Cfg.lines(this, "replies", Cfg.DEF_REPLIES)
        if (comments.isEmpty()) return
        val c = pickRight(find(rComments).filter { !it.isEditable })
        if (c == null) {
            dumpOnce("comments", "нет кнопки комментариев")
            return
        }
        click(c)
        nap(2.0, 3.5)

        // ответ на чужой комментарий
        if (can("reply") && replies.isNotEmpty()) {
            val r = find(rReply).take(3).randomOrNull()
            if (r != null) {
                click(r)
                nap(1.0, 2.0)
                if (typeText(replies.random(), true)) {
                    send()
                    done("reply")
                }
                if (imeShown()) back()
            } else {
                dumpOnce("reply", "нет кнопки «Ответить» (комментариев ещё нет?)")
            }
        }

        // свой комментарий
        if (can("comment")) {
            val b = find(rBox).firstOrNull()
            if (b == null) {
                dumpOnce("box", "нет поля комментария")
            } else {
                click(b)
                nap(1.0, 2.0)
                if (typeText(comments.random(), true)) {
                    send()
                    done("comment")
                }
            }
        }
        closeComments()
    }

    private fun runStep(chance: Int, f: () -> Unit) {
        if (Random.nextInt(100) >= chance) return
        try {
            f()
        } catch (e: StopEx) {
            throw e
        } catch (e: Exception) {
            log("Ошибка шага: ${e.message}")
        }
    }

    private fun stageVideos() {
        log("Этап: видео")
        val vt = find(rVideosTab).firstOrNull()
        if (vt == null) {
            dumpOnce("videotab", "нет вкладки «Видео»")
        } else {
            click(vt)
            nap(2.0, 3.0)
        }
        if (!openFirstVideo()) return
        dumpRight("Правая панель")

        val total = Cfg.int(this, "videos", 40)
        for (i in 0 until total) {
            if (Cfg.actions.none { can(it) }) return
            step = "Видео ${i + 1} из $total"
            nap(6.0, 14.0) // "просмотр"
            runStep(chFollow) { doFollow() }
            runStep(chLike) { doLike() }
            runStep(chCopy) { doCopy() }
            runStep(chRepost) { doRepost() }
            runStep(chComment) { doComments() }
            if (!inVideo()) {
                back()
                if (!inVideo()) {
                    log("Ошибка: вышли из видео, останавливаюсь")
                    dumpLabels()
                    return
                }
            }
            swipeUp(false)
            if ((i + 1) % 8 == 0) {
                log("Длинный перерыв")
                nap(45.0, 120.0)
            }
        }
    }

    private fun runEngine() {
        try {
            dumped.clear()
            pkg = resolvePkg() ?: run {
                log("Ошибка: TikTok не установлен")
                return
            }
            log("Старт")
            val launch = packageManager.getLaunchIntentForPackage(pkg)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (launch != null) startActivity(launch)
            nap(5.0, 7.0)
            if (!searchQuery()) return
            stageVideos()
            log("Готово")
        } catch (e: StopEx) {
            log("Остановлено")
        } catch (e: Exception) {
            log("Ошибка: ${e.message}")
        } finally {
            step = ""
        }
    }
}
