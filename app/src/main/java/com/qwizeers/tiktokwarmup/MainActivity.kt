package com.qwizeers.tiktokwarmup

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences("warmup_prefs", MODE_PRIVATE)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 48, 48, 48)
        }

        statusText = TextView(this).apply {
            textSize = 16f
            setPadding(0, 0, 0, 32)
        }
        root.addView(statusText)

        val btnAccessibility = Button(this).apply {
            text = "1. Включить Спец. возможности"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }
        root.addView(btnAccessibility)

        val minInput = EditText(this).apply {
            hint = "Мин. просмотр видео (сек)"
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(prefs.getInt("min_sec", 5).toString())
        }
        root.addView(minInput)

        val maxInput = EditText(this).apply {
            hint = "Макс. просмотр видео (сек)"
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(prefs.getInt("max_sec", 12).toString())
        }
        root.addView(maxInput)

        val likeInput = EditText(this).apply {
            hint = "Шанс лайка (0-100%)"
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(prefs.getInt("like_chance", 40).toString())
        }
        root.addView(likeInput)

        val btnStart = Button(this).apply {
            text = "2. Старт прогрева"
            setOnClickListener {
                val service = WarmupAccessibilityService.instance
                if (service == null) {
                    Toast.makeText(
                        this@MainActivity,
                        "Сначала включи службу в Спец. возможностях",
                        Toast.LENGTH_LONG
                    ).show()
                    return@setOnClickListener
                }
                val minSec = minInput.text.toString().toIntOrNull() ?: 5
                val maxSec = maxInput.text.toString().toIntOrNull() ?: 12
                val likeChance = likeInput.text.toString().toIntOrNull() ?: 40

                prefs.edit()
                    .putInt("min_sec", minSec)
                    .putInt("max_sec", maxSec)
                    .putInt("like_chance", likeChance)
                    .apply()

                service.configure(minSec, maxSec, likeChance)
                service.startWarmup()
                updateStatus()
            }
        }
        root.addView(btnStart)

        val btnStop = Button(this).apply {
            text = "Стоп"
            setOnClickListener {
                WarmupAccessibilityService.instance?.stopWarmup()
                updateStatus()
            }
        }
        root.addView(btnStop)

        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onResume() {
        super.onResume()
        updateStatus()
    }

    private fun updateStatus() {
        val service = WarmupAccessibilityService.instance
        statusText.text = when {
            service == null -> "Служба: Выключена (нажми кнопку 1)"
            service.isWarmupRunning() -> "Служба: Работает прогрев"
            else -> "Служба: Готова к запуску"
        }
    }
}
