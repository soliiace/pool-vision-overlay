package com.poolvision.overlay

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.app.NotificationCompat

class CaptureService : Service() {

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private var workerThread: HandlerThread? = null
    private var handler: Handler? = null

    private var currentWidth = 0
    private var currentHeight = 0
    private var currentDensity = 0
    private var lastProcessTime = 0L

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            super.onStop()
            handler?.post {
                releaseCaptureResources()
            }
            stopSelf()
        }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        startForegroundNotification()
        broadcastStatus(true)

        val thread = HandlerThread("PoolCaptureWorker").apply { start() }
        workerThread = thread
        handler = Handler(thread.looper)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val code = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        @Suppress("DEPRECATION")
        val data: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        if (code == Activity.RESULT_OK && data != null) {
            if (projection == null) {
                val mgr = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                val proj = mgr.getMediaProjection(code, data)
                if (proj != null) {
                    proj.registerCallback(projectionCallback, handler ?: Handler(Looper.getMainLooper()))
                    projection = proj
                }
            }
            handler?.post {
                setupVirtualDisplay()
            }
        }
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        TableDetector.resetTracking()
        handler?.post {
            val wm = getSystemService(WINDOW_SERVICE) as WindowManager
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(metrics)
            val w = (metrics.widthPixels / 2).coerceAtLeast(360)
            val h = (metrics.heightPixels / 2).coerceAtLeast(240)
            val d = metrics.densityDpi.coerceAtLeast(120)

            if (virtualDisplay != null && imageReader != null && w == currentWidth && h == currentHeight) {
                return@post
            }

            if (virtualDisplay != null && w > 0 && h > 0) {
                currentWidth = w
                currentHeight = h
                currentDensity = d
                try {
                    virtualDisplay?.resize(w, h, d)
                } catch (_: SecurityException) {
                    stopSelf()
                } catch (_: IllegalStateException) {
                    stopSelf()
                }
            } else {
                setupVirtualDisplay()
            }
        }
    }

    private fun setupVirtualDisplay() {
        val proj = projection ?: return
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)

        val w = (metrics.widthPixels / 2).coerceAtLeast(360)
        val h = (metrics.heightPixels / 2).coerceAtLeast(240)
        val density = metrics.densityDpi.coerceAtLeast(120)

        if (virtualDisplay != null && imageReader != null && w == currentWidth && h == currentHeight) {
            return
        }

        currentWidth = w
        currentHeight = h
        currentDensity = density

        releaseCaptureResources()

        val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        imageReader = reader

        reader.setOnImageAvailableListener({ r ->
            val now = System.currentTimeMillis()
            if (now - lastProcessTime < 65L) {
                r.acquireLatestImage()?.close()
                return@setOnImageAvailableListener
            }
            lastProcessTime = now

            val image = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val plane = image.planes[0]
                val buffer = plane.buffer
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                val rowPadding = rowStride - pixelStride * w

                val rawBmp = Bitmap.createBitmap(
                    w + rowPadding / pixelStride,
                    h,
                    Bitmap.Config.ARGB_8888
                )
                rawBmp.copyPixelsFromBuffer(buffer)
                val cropped = Bitmap.createBitmap(rawBmp, 0, 0, w, h)
                if (cropped !== rawBmp) rawBmp.recycle()

                val scene = TableDetector.analyze(cropped)
                cropped.recycle()

                val scaleX = metrics.widthPixels.toFloat() / w.toFloat()
                val scaleY = metrics.heightPixels.toFloat() / h.toFloat()
                val scaledScene = TableDetector.SceneState(
                    tableRect = scene.tableRect?.let {
                        RectF(it.left * scaleX, it.top * scaleY, it.right * scaleX, it.bottom * scaleY)
                    },
                    cueBall = scene.cueBall?.let {
                        TableDetector.Ball(
                            x = it.x * scaleX,
                            y = it.y * scaleY,
                            radius = it.radius * ((scaleX + scaleY) * 0.5f),
                            isWhiteCue = it.isWhiteCue,
                            brightness = it.brightness
                        )
                    },
                    balls = scene.balls.map { b ->
                        TableDetector.Ball(
                            x = b.x * scaleX,
                            y = b.y * scaleY,
                            radius = b.radius * ((scaleX + scaleY) * 0.5f),
                            isWhiteCue = b.isWhiteCue,
                            brightness = b.brightness
                        )
                    }
                )

                OverlayService.instance?.pushScene(scaledScene)
            } catch (_: Exception) {
            } finally {
                image.close()
            }
        }, handler)

        try {
            virtualDisplay = proj.createVirtualDisplay(
                "PoolVisionCapture",
                w,
                h,
                density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                handler
            )
        } catch (_: SecurityException) {
            stopSelf()
        } catch (_: IllegalStateException) {
            stopSelf()
        }
    }

    private fun releaseCaptureResources() {
        try {
            virtualDisplay?.release()
        } catch (_: Exception) {
        }
        virtualDisplay = null

        try {
            imageReader?.close()
        } catch (_: Exception) {
        }
        imageReader = null
    }

    private fun broadcastStatus(running: Boolean) {
        sendBroadcast(Intent(ACTION_STATUS).apply {
            setPackage(packageName)
            putExtra(EXTRA_RUNNING, running)
        })
    }

    override fun onDestroy() {
        isRunning = false
        broadcastStatus(false)
        releaseCaptureResources()
        try {
            projection?.unregisterCallback(projectionCallback)
        } catch (_: Exception) {
        }
        try {
            projection?.stop()
        } catch (_: Exception) {
        }
        projection = null
        workerThread?.quitSafely()
        workerThread = null
        handler = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundNotification() {
        val channelId = "pool_capture_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val chan = NotificationChannel(
                channelId,
                "Pool Capture Service",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(chan)
        }
        val notif: Notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("Pool Vision Capture")
            .setContentText("Анализ экрана активен")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setOngoing(true)
            .build()
        startForeground(102, notif)
    }

    companion object {
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
        const val ACTION_STATUS = "com.poolvision.overlay.ACTION_STATUS"
        const val EXTRA_RUNNING = "extra_running"

        @Volatile
        var isRunning: Boolean = false
    }
}
