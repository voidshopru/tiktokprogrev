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
    private val rFollow = rx("^(Подписаться|Follow)$")
    private val rUsersTab = rx("^(Аккаунты|Users|Accounts)$")
    private val rVideosTab = rx("^(Видео|Videos)$")
    private val rShare = rx("(Поделиться|Share)")
    private val rCopy = rx("(Копировать ссылку|Copy link)")
    private val rRepost = rx("^(Репост|Repost)$")
    private val rComments = rx("(комментар|comment)")
    private val rBox = rx("(Добавить комментарий|Add comment)")
    private val rSend = rx("^(Отправить|Send|Post|Опубликовать)$")
    private val rReply = rx("^(Ответить|Reply)$")
    private val rSearchIcon = rx("^(Поиск|Search|Искать|Найти)$")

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

    private fun allNodes(): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>()
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 40) return
            out.add(n)
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        walk(rootInActiveWindow, 0)
        return out
    }

    private fun find(r: Regex): List<AccessibilityNodeInfo> = allNodes().filter { n ->
        val t = n.text?.toString() ?: ""
        val d = n.contentDescription?.toString() ?: ""
        (t.isNotEmpty() && r.containsMatchIn(t)) || (d.isNotEmpty() && r.containsMatchIn(d))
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

    private fun inputNode(): AccessibilityNodeInfo? =
        rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: allNodes().firstOrNull { it.isEditable }

    private fun setText(n: AccessibilityNodeInfo, t: String) {
        val a = Bundle()
        a.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, t)
        n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, a)
    }

    /** Печатает текст "по буквам" (поддерживает кириллицу и эмодзи). */
    private fun typeText(text: String): Boolean {
        val n = inputNode() ?: return false
        var i = 1
        while (i < text.length) {
            if (Character.isHighSurrogate(text[i - 1])) {
                i++
                continue
            }
            setText(n, text.substring(0, i))
            nap(0.04, 0.14)
            i += if (Random.nextInt(3) == 0) 2 else 1
        }
        setText(n, text)
        return true
    }

    private fun send() {
        val s = find(rSend)
        if (s.isNotEmpty()) {
            click(s[0])
        } else if (Build.VERSION.SDK_INT >= 30) {
            inputNode()?.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }
    }

    // ---------- Лимиты ----------
    private fun can(a: String): Boolean = Cfg.count(this, a) < Cfg.limit(this, a)

    private fun done(a: String) {
        Cfg.inc(this, a)
        log("$a: ${Cfg.count(this, a)}/${Cfg.limit(this, a)}")
        nap(Cfg.int(this, "pmin", 4).toDouble(), Cfg.int(this, "pmax", 12).toDouble())
    }

    // ---------- Этапы ----------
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

    /** Открывает поиск в приложении, вводит запрос и запускает его. */
    private fun searchQuery(): Boolean {
        val q = Cfg.str(this, "query", Cfg.DEF_QUERY)
        log("Ищу: $q")
        val icon = find(rSearchIcon).firstOrNull()
        if (icon == null) {
            log("Ошибка: не нашёл кнопку поиска")
            dumpLabels()
            return false
        }
        click(icon)
        nap(2.0, 3.0)
        if (!typeText(q)) {
            log("Ошибка: не нашёл поле поиска")
            dumpLabels()
            return false
        }
        nap(1.0, 2.0)
        val go = find(rSearchIcon).firstOrNull()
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

    private fun stageFollow() {
        step = "Подписки"
        log("Этап: подписки")
        find(rUsersTab).firstOrNull()?.let {
            click(it)
            nap(2.0, 3.0)
        }
        repeat(8) {
            for (n in find(rFollow)) {
                if (!can("follow")) return
                if (click(n)) done("follow")
            }
            swipeUp(true)
            nap(2.0, 4.0)
        }
    }

    private fun doLike() {
        if (!can("like")) return
        val m = resources.displayMetrics
        tap(m.widthPixels / 2f, m.heightPixels / 2f, 2)
        done("like")
    }

    private fun doShare(key: String, pat: Regex) {
        if (!can(key)) return
        val s = find(rShare).firstOrNull()
        if (s == null) {
            log("Шаг пропущен: нет кнопки «Поделиться»")
            return
        }
        click(s)
        nap(1.5, 2.5)
        val t = find(pat).firstOrNull()
        if (t != null) {
            click(t)
            done(key)
        } else {
            back()
        }
    }

    private fun doComments() {
        if (!(can("comment") || can("reply"))) return
        val comments = Cfg.lines(this, "comments", Cfg.DEF_COMMENTS)
        val replies = Cfg.lines(this, "replies", Cfg.DEF_REPLIES)
        if (comments.isEmpty()) return
        val c = find(rComments).firstOrNull()
        if (c == null) {
            log("Шаг пропущен: нет кнопки комментариев")
            return
        }
        click(c)
        nap(2.0, 3.5)
        if (can("reply") && replies.isNotEmpty() && Random.nextInt(2) == 0) {
            val r = find(rReply).firstOrNull()
            if (r != null) {
                click(r)
                nap(1.0, 2.0)
                if (typeText(replies.random())) {
                    send()
                    done("reply")
                }
                back()
            }
        }
        if (can("comment")) {
            val b = find(rBox).firstOrNull()
            if (b == null) {
                log("Шаг пропущен: нет поля комментария")
            } else {
                click(b)
                nap(1.0, 2.0)
                if (typeText(comments.random())) {
                    send()
                    done("comment")
                }
            }
        }
        if (imeShown()) back()
        back()
    }

    private fun stageVideos() {
        log("Этап: видео")
        val vt = find(rVideosTab).firstOrNull()
        if (vt == null) {
            log("Шаг пропущен: нет вкладки «Видео»")
            dumpLabels()
        } else {
            click(vt)
            nap(2.0, 3.0)
        }
        val m = resources.displayMetrics
        tap(m.widthPixels * 0.27f, m.heightPixels * 0.40f) // первое видео в сетке
        nap(4.0, 6.0)

        val steps: List<() -> Unit> = listOf(
            { doLike() },
            { doShare("copy_link", rCopy) },
            { doShare("repost", rRepost) },
            { doComments() }
        )
        val total = Cfg.int(this, "videos", 40)
        for (i in 0 until total) {
            if (Cfg.actions.filter { it != "follow" }.none { can(it) }) return
            step = "Видео ${i + 1} из $total"
            nap(6.0, 14.0) // "просмотр"
            for (s in steps.shuffled()) {
                if (Random.nextInt(100) >= 80) continue
                try {
                    s()
                } catch (e: StopEx) {
                    throw e
                } catch (e: Exception) {
                    log("Ошибка шага: ${e.message}")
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
            pkg = resolvePkg() ?: run {
                log("Ошибка: TikTok не установлен")
                return
            }
            log("Старт")
            val launch = packageManager.getLaunchIntentForPackage(pkg)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (launch != null) startActivity(launch)
            nap(5.0, 7.0)
            if (!searchQuery()) return
            if (can("follow")) stageFollow()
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
