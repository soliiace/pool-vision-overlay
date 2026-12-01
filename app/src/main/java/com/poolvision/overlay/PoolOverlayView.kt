package com.poolvision.overlay

import android.content.Context
import android.graphics.*
import android.view.View
import kotlin.math.*

class PoolOverlayView(context: Context) : View(context) {

    private val tablePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
        color = 0x5500E5FF
        pathEffect = DashPathEffect(floatArrayOf(18f, 12f), 0f)
    }

    private val pocketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        color = 0x9900E676.toInt()
    }

    private val aimGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 10f
        strokeCap = Paint.Cap.ROUND
        color = 0x3800E5FF
    }

    private val aimLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.5f
        strokeCap = Paint.Cap.ROUND
        color = 0xFF00E5FF.toInt()
    }

    private val targetLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f
        strokeCap = Paint.Cap.ROUND
        color = 0xFFFFD54F.toInt()
    }

    private val bounceLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        strokeCap = Paint.Cap.ROUND
        pathEffect = DashPathEffect(floatArrayOf(14f, 10f), 0f)
        color = 0xAAFFD54F.toInt()
    }

    private val tangentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
        pathEffect = DashPathEffect(floatArrayOf(8f, 8f), 0f)
        color = 0xBBFF7043.toInt()
    }

    private val ballRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }

    private val ghostPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
        color = 0xCCFFFFFF.toInt()
    }

    private val hudBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x990D1117.toInt()
    }

    private val hudTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFE6EDF3.toInt()
        textSize = 28f
        typeface = Typeface.MONOSPACE
    }

    private var tableNorm: RectF? = null
    private var cueNorm: FloatArray? = null
    private var objNorm: FloatArray? = null
    private var otherBalls: List<FloatArray> = emptyList()
    private var fpsText = "SCAN"

    fun updateOverlay(
        table: RectF?,
        cue: FloatArray?,
        obj: FloatArray?,
        others: List<FloatArray>,
        fps: Int
    ) {
        tableNorm = table
        cueNorm = cue
        objNorm = obj
        otherBalls = others
        fpsText = if (cue != null && obj != null) "LOCK • ${fps} FPS" else "SEARCH • ${fps} FPS"
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width == 0 || height == 0) return

        val ballR = min(width, height) * 0.015f

        // 1. Draw detected table boundary and 6 pocket markers
        val tr = tableNorm?.let {
            RectF(it.left * width, it.top * height, it.right * width, it.bottom * height)
        }
        if (tr != null && tr.width() > 80f && tr.height() > 80f) {
            canvas.drawRoundRect(tr, 16f, 16f, tablePaint)
            val pockets = getPocketPoints(tr)
            for (p in pockets) {
                canvas.drawCircle(p.x, p.y, ballR * 1.45f, pocketPaint)
            }
        }

        // 2. Draw secondary detected balls subtly
        ballRingPaint.color = 0x55FFFFFF
        for (b in otherBalls) {
            canvas.drawCircle(b[0] * width, b[1] * height, ballR * 0.85f, ballRingPaint)
        }

        // 3. Draw active aiming trajectory if cue & target are locked
        val cue = cueNorm
        val obj = objNorm
        if (cue != null && obj != null) {
            val cx = cue[0] * width
            val cy = cue[1] * height
            val ox = obj[0] * width
            val oy = obj[1] * height

            val dx = ox - cx
            val dy = oy - cy
            val dist = hypot(dx, dy).coerceAtLeast(1f)
            val ux = dx / dist
            val uy = dy / dist

            // Ghost ball contact point (2 * R behind target along shot vector)
            val gx = ox - ux * (ballR * 1.9f)
            val gy = oy - uy * (ballR * 1.9f)

            // Cue line with glow
            canvas.drawLine(cx, cy, gx, gy, aimGlowPaint)
            canvas.drawLine(cx, cy, gx, gy, aimLinePaint)

            // Ghost ball indicator
            canvas.drawCircle(gx, gy, ballR, ghostPaint)

            // Cue ball tangent (90-degree deflection estimate)
            val tanLen = min(width, height) * 0.14f
            canvas.drawLine(gx, gy, gx - uy * tanLen, gy + ux * tanLen, tangentPaint)

            // Object ball path + single cushion bounce inside table bounds
            drawRayWithBounce(canvas, ox, oy, ux, uy, tr)

            // Highlight rings on cue & target balls
            ballRingPaint.color = 0xFF00E5FF.toInt()
            canvas.drawCircle(cx, cy, ballR * 1.25f, ballRingPaint)

            ballRingPaint.color = 0xFFFFD54F.toInt()
            canvas.drawCircle(ox, oy, ballR * 1.25f, ballRingPaint)
        }

        // 4. Minimal top status badge
        val badgeW = hudTextPaint.measureText(fpsText) + 36f
        val badgeRect = RectF(24f, 24f, 24f + badgeW, 74f)
        canvas.drawRoundRect(badgeRect, 14f, 14f, hudBgPaint)
        canvas.drawText(fpsText, 42f, 58f, hudTextPaint)
    }

    private fun drawRayWithBounce(
        canvas: Canvas,
        startX: Float,
        startY: Float,
        dirX: Float,
        dirY: Float,
        bounds: RectF?
    ) {
        if (bounds == null || bounds.width() < 100f || bounds.height() < 100f) {
            val travel = min(width, height) * 0.35f
            canvas.drawLine(startX, startY, startX + dirX * travel, startY + dirY * travel, targetLinePaint)
            return
        }

        val hit1 = raycastRect(startX, startY, dirX, dirY, bounds)
        if (hit1 != null) {
            canvas.drawLine(startX, startY, hit1.x, hit1.y, targetLinePaint)
            // Reflect off cushion
            val rdx = if (hit1.hitVertical) -dirX else dirX
            val rdy = if (hit1.hitVertical) dirY else -dirY
            val hit2 = raycastRect(hit1.x + rdx * 2f, hit1.y + rdy * 2f, rdx, rdy, bounds)
            if (hit2 != null) {
                canvas.drawLine(hit1.x, hit1.y, hit2.x, hit2.y, bounceLinePaint)
            }
        }
    }

    private data class RayHit(val x: Float, val y: Float, val hitVertical: Boolean)

    private fun raycastRect(x: Float, y: Float, dx: Float, dy: Float, r: RectF): RayHit? {
        var tMin = Float.MAX_VALUE
        var hitVert = false

        if (abs(dx) > 1e-4f) {
            val tx1 = (r.left - x) / dx
            val tx2 = (r.right - x) / dx
            val tx = max(tx1, tx2)
            if (tx > 0f && tx < tMin) {
                tMin = tx
                hitVert = true
            }
        }
        if (abs(dy) > 1e-4f) {
            val ty1 = (r.top - y) / dy
            val ty2 = (r.bottom - y) / dy
            val ty = max(ty1, ty2)
            if (ty > 0f && ty < tMin) {
                tMin = ty
                hitVert = false
            }
        }
        if (tMin == Float.MAX_VALUE) return null
        return RayHit(x + dx * tMin, y + dy * tMin, hitVert)
    }

    private fun getPocketPoints(r: RectF): List<PointF> {
        val isLandscape = r.width() >= r.height()
        return if (isLandscape) {
            val midX = (r.left + r.right) * 0.5f
            listOf(
                PointF(r.left, r.top), PointF(midX, r.top), PointF(r.right, r.top),
                PointF(r.left, r.bottom), PointF(midX, r.bottom), PointF(r.right, r.bottom)
            )
        } else {
            val midY = (r.top + r.bottom) * 0.5f
            listOf(
                PointF(r.left, r.top), PointF(r.right, r.top),
                PointF(r.left, midY), PointF(r.right, midY),
                PointF(r.left, r.bottom), PointF(r.right, r.bottom)
            )
        }
    }
}
