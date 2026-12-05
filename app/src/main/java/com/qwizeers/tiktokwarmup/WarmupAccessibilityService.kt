package com.qwizeers.tiktokwarmup

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import kotlin.random.Random

class WarmupAccessibilityService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private var isRunning = false
    private var targetPackage = "com.zhiliaoapp.musically"

    private var watchMinSec = 5
    private var watchMaxSec = 12
    private var likeChancePercent = 40

    companion object {
        private const val TAG = "TikTokWarmup"
        @Volatile
        var instance: WarmupAccessibilityService? = null
            private set
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Log.d(TAG, "Service connected")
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

    fun configure(minSec: Int, maxSec: Int, likeChance: Int) {
        watchMinSec = minSec.coerceAtLeast(2)
        watchMaxSec = maxSec.coerceAtLeast(watchMinSec)
        likeChancePercent = likeChance.coerceIn(0, 100)
    }

    fun startWarmup() {
        if (isRunning) return
        val pkg = resolveTikTokPackage() ?: run {
            Log.e(TAG, "TikTok package not installed")
            return
        }
        targetPackage = pkg
        isRunning = true

        val intent = packageManager.getLaunchIntentForPackage(targetPackage)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (intent != null) {
            startActivity(intent)
        }

        handler.postDelayed(loopRunnable, 4500L)
    }

    fun stopWarmup() {
        isRunning = false
        handler.removeCallbacksAndMessages(null)
    }

    fun isWarmupRunning(): Boolean = isRunning

    private fun resolveTikTokPackage(): String? {
        val candidates = listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill")
        return candidates.firstOrNull { pkg ->
            packageManager.getLaunchIntentForPackage(pkg) != null
        }
    }

    private fun swipeUpFeed() {
        val metrics = resources.displayMetrics
        val x = metrics.widthPixels * (0.48f + Random.nextFloat() * 0.04f)
        val startY = metrics.heightPixels * 0.78f
        val endY = metrics.heightPixels * 0.24f

        val path = Path().apply {
            moveTo(x, startY)
            lineTo(x, endY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 320L))
            .build()
        dispatchGesture(gesture, null, null)
    }

    private fun doubleTapCenter() {
        val metrics = resources.displayMetrics
        val x = metrics.widthPixels * 0.5f
        val y = metrics.heightPixels * 0.48f

        val tap1 = Path().apply { moveTo(x, y) }
        val tap2 = Path().apply { moveTo(x + 4f, y + 4f) }

        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(tap1, 0L, 60L))
            .addStroke(GestureDescription.StrokeDescription(tap2, 140L, 60L))
            .build()
        dispatchGesture(gesture, null, null)
    }

    private val loopRunnable = object : Runnable {
        override fun run() {
            if (!isRunning) return

            val watchMillis = Random.nextInt(watchMinSec, watchMaxSec + 1) * 1000L

            if (Random.nextInt(100) < likeChancePercent) {
                handler.postDelayed({
                    if (isRunning) doubleTapCenter()
                }, watchMillis / 2)
            }

            handler.postDelayed({
                if (!isRunning) return@postDelayed
                swipeUpFeed()
                handler.post(this)
            }, watchMillis)
        }
    }
}
