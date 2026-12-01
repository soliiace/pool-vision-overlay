package com.poolvision.overlay

import android.content.Context
import android.graphics.*
import android.view.View
import kotlin.math.*

class PoolOverlayView(context: Context) : View(context) {

    @Volatile
    private var scene: TableDetector.SceneState = TableDetector.SceneState()

    private var lastFrameTime = System.nanoTime()
    private var smoothFps = 0f

    private val tablePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x5500E5FF
        style = Paint.Style.STROKE
        strokeWidth = 3f
        pathEffect = DashPathEffect(floatArrayOf(18f, 12f), 0f)
    }

    private val pocketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x7700FF88
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }

    private val pocketHotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF00FF88.toInt()
        style = Paint.Style.FILL_AND_STROKE
        strokeWidth = 4f
    }

    private val cueRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF00E5FF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 5f
    }

    private val targetRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFD600.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }

    private val targetPocketRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF00FF88.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 5f
    }

    private val otherBallPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x44FFFFFF
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }

    private val cueLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xEE00E5FF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 5f
        strokeCap = Paint.Cap.ROUND
    }

    private val kickLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xAA00E5FF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 4f
        strokeCap = Paint.Cap.ROUND
        pathEffect = DashPathEffect(floatArrayOf(12f, 10f), 0f)
    }

    private val blockedCueLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x5500E5FF
        style = Paint.Style.STROKE
        strokeWidth = 3f
        pathEffect = DashPathEffect(floatArrayOf(12f, 12f), 0f)
    }

    private val targetLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xEEFFD600.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 5f
        strokeCap = Paint.Cap.ROUND
    }

    private val pocketShotLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF00FF88.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 7f
        strokeCap = Paint.Cap.ROUND
    }

    private val bounceLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xAAFFD600.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 4f
        strokeCap = Paint.Cap.ROUND
        pathEffect = DashPathEffect(floatArrayOf(16f, 12f), 0f)
    }

    private val pocketBounceLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xDD00FF88.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 6f
        strokeCap = Paint.Cap.ROUND
        pathEffect = DashPathEffect(floatArrayOf(16f, 10f), 0f)
    }

    private val ghostPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xCCFFFFFF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }

    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xB00B0F17.toInt()
        style = Paint.Style.FILL
    }

    private val hudTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF00E5FF.toInt()
        textSize = 32f
        typeface = Typeface.MONOSPACE
    }

    fun updateScene(newScene: TableDetector.SceneState) {
        scene = newScene
        val now = System.nanoTime()
        val dt = (now - lastFrameTime) / 1_000_000_000f
        lastFrameTime = now
        if (dt > 0.001f) {
            val instantFps = 1f / dt
            smoothFps = if (smoothFps == 0f) instantFps else smoothFps * 0.85f + instantFps * 0.15f
        }
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val s = scene
        val table = s.tableRect

        val targetBalls = s.balls.filter { it !== s.cueBall }
        var pocketCandidates = 0

        if (table != null && !table.isEmpty) {
            canvas.drawRect(table, tablePaint)
            val pockets = getPocketPoints(table)
            val pocketCaptureRadius = (s.cueBall?.radius ?: 16f) * 2.1f

            // Вычисляем подсвеченные лузы заранее
            val highlightedPockets = mutableSetOf<Int>()
            val cue = s.cueBall
            if (cue != null) {
                for (target in targetBalls) {
                    val shot = evaluateShot(cue, target, s.balls, table, pockets, pocketCaptureRadius)
                    if (shot.pocketIndex >= 0) {
                        highlightedPockets.add(shot.pocketIndex)
                        pocketCandidates++
                    }
                }
            }

            pockets.forEachIndexed { idx, p ->
                if (idx in highlightedPockets) {
                    canvas.drawCircle(p.x, p.y, 26f, pocketHotPaint)
                } else {
                    canvas.drawCircle(p.x, p.y, 22f, pocketPaint)
                }
            }
        }

        for (b in s.balls) {
            if (b !== s.cueBall) {
                canvas.drawCircle(b.x, b.y, b.radius, otherBallPaint)
            }
        }

        val cue = s.cueBall
        if (cue != null && table != null && !table.isEmpty) {
            val pockets = getPocketPoints(table)
            val pocketCaptureRadius = cue.radius * 2.1f

            for (target in targetBalls) {
                val shot = evaluateShot(cue, target, s.balls, table, pockets, pocketCaptureRadius)
                drawShot(canvas, cue, target, shot)
            }
            canvas.drawCircle(cue.x, cue.y, cue.radius + 4f, cueRingPaint)
        } else if (cue != null) {
            canvas.drawCircle(cue.x, cue.y, cue.radius + 4f, cueRingPaint)
        }

        val status = if (cue != null && targetBalls.isNotEmpty()) {
            if (pocketCandidates > 0) {
                "LOCK (${targetBalls.size}) • POCKET ($pocketCandidates) • ${smoothFps.toInt()} FPS"
            } else {
                "LOCK (${targetBalls.size}) • ${smoothFps.toInt()} FPS"
            }
        } else {
            "SEARCH • ${smoothFps.toInt()} FPS"
        }

        val pad = 16f
        val textW = hudTextPaint.measureText(status)
        canvas.drawRoundRect(
            24f, 24f,
            24f + textW + pad * 2f, 24f + 46f + pad,
            14f, 14f, badgeBgPaint
        )
        canvas.drawText(status, 24f + pad, 24f + 36f, hudTextPaint)
    }

    private data class ShotPlan(
        val ghostX: Float,
        val ghostY: Float,
        val isDirectBlocked: Boolean,
        val kickWallPoint: PointF?,
        val targetHitPoint: PointF,
        val bounceEndPoint: PointF?,
        val pocketIndex: Int,
        val isPocketOnBounce: Boolean
    )

    private fun evaluateShot(
        cue: TableDetector.Ball,
        target: TableDetector.Ball,
        allBalls: List<TableDetector.Ball>,
        table: RectF,
        pockets: List<PointF>,
        pocketCaptureRadius: Float
    ): ShotPlan {
        val dx = target.x - cue.x
        val dy = target.y - cue.y
        val dist = hypot(dx, dy).coerceAtLeast(1f)
        val nx = dx / dist
        val ny = dy / dist

        val combinedR = cue.radius + target.radius
        val ghostX = target.x - nx * combinedR
        val ghostY = target.y - ny * combinedR

        val directBlocked = isPathBlocked(cue.x, cue.y, ghostX, ghostY, cue, target, allBalls)

        // Если прямой путь перекрыт — пробуем найти чистый kick-удар от одного из 4 бортов в точку ghost
        val kickPoint = if (directBlocked) {
            findBestKickPoint(cue, target, ghostX, ghostY, allBalls, table)
        } else {
            null
        }

        // Расчёт линии движения прицельного шара после контакта
        val (hitPoint, hitNormal) = raycastToTableWithNormal(target.x, target.y, nx, ny, table, target.radius)

        // 1. Проверяем прямое попадание прицельного шара в лузу
        var matchedPocket = findPocketOnSegment(target.x, target.y, hitPoint.x, hitPoint.y, pockets, pocketCaptureRadius)
        var pocketOnBounce = false

        // 2. Если прямого попадания нет, строим отскок от борта и проверяем лузу на втором отрезке
        var bounceEnd: PointF? = null
        if (hitNormal != null) {
            val rx = nx - 2f * (nx * hitNormal.x + ny * hitNormal.y) * hitNormal.x
            val ry = ny - 2f * (nx * hitNormal.x + ny * hitNormal.y) * hitNormal.y
            val (secondHit, _) = raycastToTableWithNormal(hitPoint.x, hitPoint.y, rx, ry, table, target.radius)
            bounceEnd = secondHit

            if (matchedPocket < 0) {
                val bouncePocket = findPocketOnSegment(
                    hitPoint.x, hitPoint.y, secondHit.x, secondHit.y, pockets, pocketCaptureRadius
                )
                if (bouncePocket >= 0) {
                    matchedPocket = bouncePocket
                    pocketOnBounce = true
                }
            }
        }

        return ShotPlan(
            ghostX = ghostX,
            ghostY = ghostY,
            isDirectBlocked = directBlocked,
            kickWallPoint = kickPoint,
            targetHitPoint = hitPoint,
            bounceEndPoint = bounceEnd,
            pocketIndex = matchedPocket,
            isPocketOnBounce = pocketOnBounce
        )
    }

    private fun drawShot(canvas: Canvas, cue: TableDetector.Ball, target: TableDetector.Ball, shot: ShotPlan) {
        val isPocketShot = shot.pocketIndex >= 0

        // Путь битка до точки контакта (прямой или через отскок от борта)
        if (!shot.isDirectBlocked) {
            canvas.drawLine(cue.x, cue.y, shot.ghostX, shot.ghostY, cueLinePaint)
        } else if (shot.kickWallPoint != null) {
            canvas.drawLine(cue.x, cue.y, shot.kickWallPoint.x, shot.kickWallPoint.y, kickLinePaint)
            canvas.drawLine(shot.kickWallPoint.x, shot.kickWallPoint.y, shot.ghostX, shot.ghostY, kickLinePaint)
            canvas.drawCircle(shot.kickWallPoint.x, shot.kickWallPoint.y, 7f, cueRingPaint)
        } else {
            canvas.drawLine(cue.x, cue.y, shot.ghostX, shot.ghostY, blockedCueLinePaint)
        }

        // Точка контакта Ghost Ball
        canvas.drawCircle(shot.ghostX, shot.ghostY, cue.radius, ghostPaint)

        // Линия движения прицельного шара (подсвечиваем зелёным, если ведёт в лузу)
        val firstSegPaint = if (isPocketShot && !shot.isPocketOnBounce) pocketShotLinePaint else targetLinePaint
        canvas.drawLine(target.x, target.y, shot.targetHitPoint.x, shot.targetHitPoint.y, firstSegPaint)

        // Линия отскока от борта
        val bounceEnd = shot.bounceEndPoint
        if (bounceEnd != null) {
            val secondSegPaint = if (shot.isPocketOnBounce) pocketBounceLinePaint else bounceLinePaint
            canvas.drawLine(shot.targetHitPoint.x, shot.targetHitPoint.y, bounceEnd.x, bounceEnd.y, secondSegPaint)
        }

        // Кольцо вокруг прицельного шара
        val ringPaint = if (isPocketShot) targetPocketRingPaint else targetRingPaint
        canvas.drawCircle(target.x, target.y, target.radius + 3f, ringPaint)
    }

    private fun findBestKickPoint(
        cue: TableDetector.Ball,
        target: TableDetector.Ball,
        ghostX: Float,
        ghostY: Float,
        allBalls: List<TableDetector.Ball>,
        table: RectF
    ): PointF? {
        val r = cue.radius
        val left = table.left + r
        val right = table.right - r
        val top = table.top + r
        val bottom = table.bottom - r

        // Зеркальные отражения точки ghost относительно 4 бортов
        val mirrors = listOf(
            PointF(2f * left - ghostX, ghostY),   // левый борт
            PointF(2f * right - ghostX, ghostY),  // правый борт
            PointF(ghostX, 2f * top - ghostY),    // верхний борт
            PointF(ghostX, 2f * bottom - ghostY)  // нижний борт
        )

        var bestPoint: PointF? = null
        var bestLength = Float.MAX_VALUE

        for ((wallIdx, m) in mirrors.withIndex()) {
            val wx: Float
            val wy: Float
            when (wallIdx) {
                0 -> {
                    wx = left
                    val t = (wx - cue.x) / (m.x - cue.x).takeIf { abs(it) > 0.001f } ?: continue
                    if (t !in 0.05f..0.95f) continue
                    wy = cue.y + (m.y - cue.y) * t
                }
                1 -> {
                    wx = right
                    val t = (wx - cue.x) / (m.x - cue.x).takeIf { abs(it) > 0.001f } ?: continue
                    if (t !in 0.05f..0.95f) continue
                    wy = cue.y + (m.y - cue.y) * t
                }
                2 -> {
                    wy = top
                    val t = (wy - cue.y) / (m.y - cue.y).takeIf { abs(it) > 0.001f } ?: continue
                    if (t !in 0.05f..0.95f) continue
                    wx = cue.x + (m.x - cue.x) * t
                }
                else -> {
                    wy = bottom
                    val t = (wy - cue.y) / (m.y - cue.y).takeIf { abs(it) > 0.001f } ?: continue
                    if (t !in 0.05f..0.95f) continue
                    wx = cue.x + (m.x - cue.x) * t
                }
            }

            if (wx !in left..right || wy !in top..bottom) continue

            // Проверяем, что оба плеча kick-удара свободны от других шаров
            val leg1Blocked = isPathBlocked(cue.x, cue.y, wx, wy, cue, target, allBalls)
            val leg2Blocked = isPathBlocked(wx, wy, ghostX, ghostY, cue, target, allBalls)
            if (!leg1Blocked && !leg2Blocked) {
                val totalLen = hypot(wx - cue.x, wy - cue.y) + hypot(ghostX - wx, ghostY - wy)
                if (totalLen < bestLength) {
                    bestLength = totalLen
                    bestPoint = PointF(wx, wy)
                }
            }
        }
        return bestPoint
    }

    private fun findPocketOnSegment(
        x1: Float, y1: Float,
        x2: Float, y2: Float,
        pockets: List<PointF>,
        captureRadius: Float
    ): Int {
        var bestIdx = -1
        var bestDist = captureRadius
        for (i in pockets.indices) {
            val d = pointToSegmentDistance(pockets[i].x, pockets[i].y, x1, y1, x2, y2)
            if (d <= bestDist) {
                bestDist = d
                bestIdx = i
            }
        }
        return bestIdx
    }

    private fun isPathBlocked(
        x1: Float, y1: Float,
        x2: Float, y2: Float,
        cue: TableDetector.Ball,
        target: TableDetector.Ball,
        allBalls: List<TableDetector.Ball>
    ): Boolean {
        val minClearance = cue.radius * 1.85f
        for (b in allBalls) {
            if (b === cue || b === target) continue
            val d = pointToSegmentDistance(b.x, b.y, x1, y1, x2, y2)
            if (d < minClearance) return true
        }
        return false
    }

    private fun pointToSegmentDistance(
        px: Float, py: Float,
        x1: Float, y1: Float,
        x2: Float, y2: Float
    ): Float {
        val vx = x2 - x1
        val vy = y2 - y1
        val lenSq = vx * vx + vy * vy
        if (lenSq < 1f) return hypot(px - x1, py - y1)
        val t = (((px - x1) * vx + (py - y1) * vy) / lenSq).coerceIn(0f, 1f)
        val projX = x1 + t * vx
        val projY = y1 + t * vy
        return hypot(px - projX, py - projY)
    }

    private fun raycastToTableWithNormal(
        startX: Float,
        startY: Float,
        dirX: Float,
        dirY: Float,
        table: RectF,
        ballRadius: Float
    ): Pair<PointF, PointF?> {
        val left = table.left + ballRadius
        val right = table.right - ballRadius
        val top = table.top + ballRadius
        val bottom = table.bottom - ballRadius

        var minT = Float.MAX_VALUE
        var normal: PointF? = null

        if (dirX > 0.001f) {
            val t = (right - startX) / dirX
            if (t in 0f..minT) {
                minT = t
                normal = PointF(-1f, 0f)
            }
        } else if (dirX < -0.001f) {
            val t = (left - startX) / dirX
            if (t in 0f..minT) {
                minT = t
                normal = PointF(1f, 0f)
            }
        }

        if (dirY > 0.001f) {
            val t = (bottom - startY) / dirY
            if (t in 0f..minT) {
                minT = t
                normal = PointF(0f, -1f)
            }
        } else if (dirY < -0.001f) {
            val t = (top - startY) / dirY
            if (t in 0f..minT) {
                minT = t
                normal = PointF(0f, 1f)
            }
        }

        if (minT == Float.MAX_VALUE || minT > 3000f) {
            return PointF(startX + dirX * 900f, startY + dirY * 900f) to null
        }
        return PointF(startX + dirX * minT, startY + dirY * minT) to normal
    }

    private fun getPocketPoints(r: RectF): List<PointF> {
        val midX = (r.left + r.right) / 2f
        return listOf(
            PointF(r.left, r.top),
            PointF(midX, r.top),
            PointF(r.right, r.top),
            PointF(r.left, r.bottom),
            PointF(midX, r.bottom),
            PointF(r.right, r.bottom)
        )
    }
}
