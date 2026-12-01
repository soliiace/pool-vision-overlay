package com.poolvision.overlay

import android.Manifest
import android.app.Activity
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private val overlayRequest = 4101
    private val captureRequest = 4102
    private val notifRequest = 4103

    private lateinit var projectionManager: MediaProjectionManager
    private lateinit var overlayStatusDot: TextView
    private lateinit var serviceStatusText: TextView
    private lateinit var btnOverlay: Button
    private lateinit var btnStart: Button
    private lateinit var btnStop: Button

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == CaptureService.ACTION_STATUS) {
                val running = intent.getBooleanExtra(CaptureService.EXTRA_RUNNING, false)
                updateRunningState(running)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        projectionManager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), notifRequest)
        }

        val root = ScrollView(this).apply {
            setBackgroundColor(0xFF0B0F17.toInt())
            isFillViewport = true
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(48, 72, 48, 64)
        }

        // Title
        container.addView(TextView(this).apply {
            text = "POOL VISION"
            textSize = 30f
            setTextColor(0xFF00E5FF.toInt())
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            letterSpacing = 0.12f
            gravity = Gravity.CENTER
        })

        container.addView(TextView(this).apply {
            text = "OVERLAY ENGINE • v0.3"
            textSize = 13f
            setTextColor(0xFF7D8590.toInt())
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER
            setPadding(0, 6, 0, 36)
        })

        // Status Card
        val statusCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg(0xFF161B22.toInt(), 28f, 0xFF30363D.toInt())
            setPadding(40, 32, 40, 32)
        }

        overlayStatusDot = TextView(this).apply {
            textSize = 15f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(0, 0, 0, 12)
        }

        serviceStatusText = TextView(this).apply {
            text = "● Движок: ОСТАНОВЛЕН"
            textSize = 15f
            setTextColor(0xFF8B949E.toInt())
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }

        statusCard.addView(overlayStatusDot)
        statusCard.addView(serviceStatusText)
        container.addView(statusCard, matchWidthParams(bottomMargin = 32))

        // Info Card
        val infoCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg(0xFF11161F.toInt(), 24f, 0xFF21262D.toInt())
            setPadding(36, 28, 36, 28)
        }
        infoCard.addView(TextView(this).apply {
            text = """
                Что нового в v0.3:
                • Авто-определение границ стола и 6 луз
                • Поиск битка и прицельного шара по центроидам
                • Расчёт отскока от борта и точки контакта (Ghost Ball)
                • Поддержка горизонтального режима игры
            """.trimIndent()
            textSize = 14f
            setTextColor(0xFFC9D1D9.toInt())
            setLineSpacing(6f, 1.0f)
        })
        container.addView(infoCard, matchWidthParams(bottomMargin = 40))

        // Action Buttons
        btnOverlay = makeButton("1. РАЗРЕШИТЬ OVERLAY", 0xFF1F6FEB.toInt(), 0xFFFFFFFF.toInt()).apply {
            setOnClickListener { requestOverlay() }
        }
        container.addView(btnOverlay, matchWidthParams(bottomMargin = 20))

        btnStart = makeButton("2. ЗАПУСТИТЬ АНАЛИЗ", 0xFF00C853.toInt(), 0xFF051B11.toInt()).apply {
            setOnClickListener {
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    Toast.makeText(this@MainActivity, "Сначала выдай разрешение поверх окон!", Toast.LENGTH_SHORT).show()
                    requestOverlay()
                } else {
                    startService(Intent(this@MainActivity, OverlayService::class.java))
                    startActivityForResult(projectionManager.createScreenCaptureIntent(), captureRequest)
                }
            }
        }
        container.addView(btnStart, matchWidthParams(bottomMargin = 20))

        btnStop = makeButton("ОСТАНОВИТЬ", 0xFF21262D.toInt(), 0xFFFF7B72.toInt()).apply {
            setOnClickListener {
                stopService(Intent(this@MainActivity, CaptureService::class.java))
                stopService(Intent(this@MainActivity, OverlayService::class.java))
                updateRunningState(false)
                Toast.makeText(this@MainActivity, "Оверлей остановлен", Toast.LENGTH_SHORT).show()
            }
        }
        container.addView(btnStop, matchWidthParams(bottomMargin = 16))

        root.addView(container)
        setContentView(root)

        val filter = IntentFilter(CaptureService.ACTION_STATUS)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(statusReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(statusReceiver, filter)
        }
    }

    override fun onResume() {
        super.onResume()
        val canDraw = Settings.canDrawOverlays(this)
        if (canDraw) {
            overlayStatusDot.text = "● Поверх окон: РАЗРЕШЕНО"
            overlayStatusDot.setTextColor(0xFF3FB950.toInt())
            btnOverlay.alpha = 0.65f
        } else {
            overlayStatusDot.text = "● Поверх окон: НЕТ ДОСТУПА"
            overlayStatusDot.setTextColor(0xFFF85149.toInt())
            btnOverlay.alpha = 1.0f
        }
    }

    private fun updateRunningState(running: Boolean) {
        if (running) {
            serviceStatusText.text = "● Движок: АКТИВЕН (можно сворачивать)"
            serviceStatusText.setTextColor(0xFF00E5FF.toInt())
        } else {
            serviceStatusText.text = "● Движок: ОСТАНОВЛЕН"
            serviceStatusText.setTextColor(0xFF8B949E.toInt())
        }
    }

    private fun requestOverlay() {
        if (Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Разрешение уже выдано", Toast.LENGTH_SHORT).show()
        } else {
            startActivityForResult(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")),
                overlayRequest
            )
        }
    }

    @Deprecated("Legacy callback for broad Android compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == captureRequest && resultCode == RESULT_OK && data != null) {
            val service = Intent(this, CaptureService::class.java).apply {
                putExtra(CaptureService.EXTRA_RESULT_CODE, resultCode)
                putExtra(CaptureService.EXTRA_RESULT_DATA, data)
            }
            if (Build.VERSION.SDK_INT >= 26) {
                startForegroundService(service)
            } else {
                startService(service)
            }
            updateRunningState(true)
            Toast.makeText(this, "Запущено! Переключайся в игру", Toast.LENGTH_SHORT).show()
        } else if (requestCode == captureRequest) {
            stopService(Intent(this, OverlayService::class.java))
            updateRunningState(false)
            Toast.makeText(this, "Захват экрана отменён", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(statusReceiver)
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    private fun makeButton(label: String, bgColor: Int, textColor: Int): Button {
        return Button(this).apply {
            text = label
            textSize = 15f
            setTextColor(textColor)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            background = roundBg(bgColor, 24f, null)
            setPadding(32, 34, 32, 34)
            stateListAnimator = null
        }
    }

    private fun roundBg(fillColor: Int, radius: Float, strokeColor: Int?): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(fillColor)
            if (strokeColor != null) setStroke(2, strokeColor)
        }
    }

    private fun matchWidthParams(bottomMargin: Int): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            this.bottomMargin = bottomMargin
        }
    }
}
