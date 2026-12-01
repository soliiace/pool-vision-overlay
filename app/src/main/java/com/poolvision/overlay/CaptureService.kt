package com.poolvision.overlay

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.PixelFormat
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
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import java.nio.ByteBuffer

class CaptureService : Service() {
    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val ACTION_DETECTIONS = "com.poolvision.overlay.DETECTIONS"
        const val ACTION_STATUS = "com.poolvision.overlay.STATUS"
        const val EXTRA_RUNNING = "running"
        const val EXTRA_TABLE = "table"
        const val EXTRA_CUE = "cue"
        const val EXTRA_OBJECT = "object"
        const val EXTRA_OTHERS = "others"
        const val EXTRA_FPS = "fps"
        private const val CHANNEL = "poolvision_capture"
        private const val NOTIFICATION_ID = 22
    }

    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    @Volatile private var frameBusy = false
    private var lastFrameTs = 0L
    private var currentWidth = 0
    private var currentHeight = 0

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        createNotificationChannel()
        val notification = Notification.Builder(this, CHANNEL)
            .setContentTitle("Pool Vision Overlay")
            .setContentText("Анализ стола активен")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
        val data = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        if (resultCode != Activity.RESULT_OK || data == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        TableDetector.resetTracking()
        startCapture(resultCode, data)
        broadcastStatus(true)
        return START_NOT_STICKY
    }

    private fun startCapture(resultCode: Int, data: Intent) {
        thread = HandlerThread("poolvision-capture").also { it.start() }
        handler = Handler(thread!!.looper)

        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = manager.getMediaProjection(resultCode, data)
        projection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stopSelf()
            }
        }, handler)

        setupVirtualDisplay()
    }

    private fun setupVirtualDisplay() {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)
        val width = metrics.widthPixels
        val height = metrics.heightPixels
        val density = metrics.densityDpi

        if (width == currentWidth && height == currentHeight && display != null) return
        currentWidth = width
        currentHeight = height

        display?.release()
        reader?.close()

        reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        reader!!.setOnImageAvailableListener({ source ->
            if (frameBusy) {
                source.acquireLatestImage()?.close()
                return@setOnImageAvailableListener
            }
            val image = source.acquireLatestImage() ?: return@setOnImageAvailableListener
            frameBusy = true
            try {
                val now = SystemClock.elapsedRealtime()
                val fps = if (lastFrameTs > 0L && now > lastFrameTs) {
                    (1000L / (now - lastFrameTs)).toInt().coerceIn(1, 60)
                } else 30
                lastFrameTs = now

                val bitmap = imageToBitmap(image)
                val res = TableDetector.detect(bitmap)
                bitmap.recycle()

                val update = Intent(ACTION_DETECTIONS).apply {
                    setPackage(packageName)
                    putExtra(EXTRA_FPS, fps)
                    res.tableBounds?.let {
                        putExtra(EXTRA_TABLE, floatArrayOf(it.left, it.top, it.right, it.bottom))
                    }
                    res.cueBall?.let {
                        putExtra(EXTRA_CUE, floatArrayOf(it.x, it.y))
                    }
                    res.targetBall?.let {
                        putExtra(EXTRA_OBJECT, floatArrayOf(it.x, it.y))
                    }
                    val flatOthers = FloatArray(res.allBalls.size * 2)
                    res.allBalls.forEachIndexed { idx, b ->
                        flatOthers[idx * 2] = b.x
                        flatOthers[idx * 2 + 1] = b.y
                    }
                    putExtra(EXTRA_OTHERS, flatOthers)
                }
                sendBroadcast(update)
            } catch (_: Exception) {
            } finally {
                image.close()
                frameBusy = false
            }
        }, handler)

        display = projection?.createVirtualDisplay(
            "PoolVisionCapture",
            width,
            height,
            density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader!!.surface,
            null,
            handler
        )
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        TableDetector.resetTracking()
        handler?.post { setupVirtualDisplay() }
    }

    private fun imageToBitmap(image: Image): Bitmap {
        val plane = image.planes[0]
        val buffer: ByteBuffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * image.width
        val padded = Bitmap.createBitmap(
            image.width + rowPadding / pixelStride,
            image.height,
            Bitmap.Config.ARGB_8888
        )
        padded.copyPixelsFromBuffer(buffer)
        val cropped = Bitmap.createBitmap(padded, 0, 0, image.width, image.height)
        padded.recycle()
        return cropped
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(
                CHANNEL,
                "Pool Vision screen analysis",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun broadcastStatus(running: Boolean) {
        sendBroadcast(Intent(ACTION_STATUS).apply {
            setPackage(packageName)
            putExtra(EXTRA_RUNNING, running)
        })
    }

    override fun onDestroy() {
        broadcastStatus(false)
        display?.release()
        reader?.close()
        projection?.stop()
        thread?.quitSafely()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
