package com.poolvision.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.view.WindowManager
import androidx.core.app.NotificationCompat

class OverlayService : Service() {

    private var windowManager: WindowManager? = null
    private var overlayView: PoolOverlayView? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        instance = this
        startForegroundNotification()

        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        windowManager = wm

        val view = PoolOverlayView(this)
        overlayView = view

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )

        try {
            wm.addView(view, params)
        } catch (_: Exception) {
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    fun pushScene(newScene: TableDetector.SceneState) {
        overlayView?.updateScene(newScene)
    }

    fun updateOverlay(newScene: TableDetector.SceneState) {
        overlayView?.updateScene(newScene)
    }

    override fun onDestroy() {
        isRunning = false
        if (instance === this) instance = null
        overlayView?.let { v ->
            try {
                windowManager?.removeView(v)
            } catch (_: Exception) {
            }
        }
        overlayView = null
        windowManager = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundNotification() {
        val channelId = "pool_overlay_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val chan = NotificationChannel(
                channelId,
                "Pool Overlay Service",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(chan)
        }
        val notif: Notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("Pool Vision Overlay")
            .setContentText("Оверлей траекторий активен")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(101, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(101, notif)
        }
    }

    companion object {
        const val ACTION_DETECTIONS = "com.poolvision.overlay.ACTION_DETECTIONS"
        const val EXTRA_TABLE = "extra_table"
        const val EXTRA_CUE = "extra_cue"
        const val EXTRA_OBJECT = "extra_object"
        const val EXTRA_OTHERS = "extra_others"
        const val EXTRA_FPS = "extra_fps"

        @Volatile
        var isRunning: Boolean = false

        @Volatile
        var instance: OverlayService? = null
    }
}
