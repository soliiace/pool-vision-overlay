package com.poolvision.overlay

import android.app.Service
import android.content.*
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.WindowManager

class OverlayService : Service() {
    private lateinit var wm: WindowManager
    private var view: PoolOverlayView? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == CaptureService.ACTION_DETECTIONS) {
                val tblArr = intent.getFloatArrayExtra(CaptureService.EXTRA_TABLE)
                val tableRect = if (tblArr != null && tblArr.size == 4) {
                    RectF(tblArr[0], tblArr[1], tblArr[2], tblArr[3])
                } else null

                val cue = intent.getFloatArrayExtra(CaptureService.EXTRA_CUE)
                val obj = intent.getFloatArrayExtra(CaptureService.EXTRA_OBJECT)
                val flatOthers = intent.getFloatArrayExtra(CaptureService.EXTRA_OTHERS)
                val fps = intent.getIntExtra(CaptureService.EXTRA_FPS, 0)

                val othersList = mutableListOf<FloatArray>()
                if (flatOthers != null) {
                    var i = 0
                    while (i + 1 < flatOthers.size) {
                        othersList.add(floatArrayOf(flatOthers[i], flatOthers[i + 1]))
                        i += 2
                    }
                }
                view?.updateOverlay(tableRect, cue, obj, othersList, fps)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val type = if (Build.VERSION.SDK_INT >= 26) {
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
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        view = PoolOverlayView(this)
        wm.addView(view, params)

        val filter = IntentFilter(CaptureService.ACTION_DETECTIONS)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(receiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(receiver, filter)
        }
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(receiver)
        } catch (_: Exception) {
        }
        view?.let { wm.removeView(it) }
        view = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
