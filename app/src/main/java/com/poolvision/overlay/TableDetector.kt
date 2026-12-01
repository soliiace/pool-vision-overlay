package com.poolvision.overlay

import android.graphics.Bitmap
import android.graphics.RectF
import java.util.ArrayDeque
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

object TableDetector {

    data class Ball(
        val x: Float,
        val y: Float,
        val radius: Float,
        val isWhiteCue: Boolean,
        val brightness: Float
    )

    data class SceneState(
        val tableRect: RectF? = null,
        val cueBall: Ball? = null,
        val balls: List<Ball> = emptyList()
    )

    private var cachedTable: RectF? = null
    private var frameCounter = 0

    fun resetTracking() {
        cachedTable = null
        frameCounter = 0
    }

    fun analyze(bitmap: Bitmap): SceneState {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 100 || h < 100) return SceneState()

        frameCounter++
        val table = if (cachedTable == null || frameCounter % 12 == 0) {
            findTableBounds(bitmap).also { if (it != null) cachedTable = it }
        } else {
            cachedTable
        } ?: return SceneState()

        val balls = findBalls(bitmap, table)
        val cueBall = balls
            .filter { it.isWhiteCue }
            .maxByOrNull { it.radius * 2f + it.brightness * 0.05f }
            ?: balls.maxByOrNull { it.brightness }

        return SceneState(
            tableRect = table,
            cueBall = cueBall,
            balls = balls
        )
    }

    /**
     * Ищет доминирующий прямоугольный стол любого цвета в центральной зоне экрана.
     */
    private fun findTableBounds(bitmap: Bitmap): RectF? {
        val w = bitmap.width
        val h = bitmap.height
        val step = 6

        val cols = w / step
        val rows = h / step
        if (cols < 12 || rows < 10) return null

        // Собираем квантованный цвет (RGB по 4 бита на канал) для поиска самого массового фона поля
        val hist = HashMap<Int, Int>()
        val xStart = (cols * 0.15f).toInt()
        val xEnd = (cols * 0.85f).toInt()
        val yStart = (rows * 0.18f).toInt()
        val yEnd = (rows * 0.88f).toInt()

        for (ry in yStart until yEnd) {
            val y = ry * step
            for (cx in xStart until xEnd) {
                val x = cx * step
                val q = quantizeColor(bitmap.getPixel(x, y))
                hist[q] = (hist[q] ?: 0) + 1
            }
        }

        val dominantColor = hist.maxByOrNull { it.value }?.key ?: return null
        val dr = (dominantColor shr 8) and 0xF
        val dg = (dominantColor shr 4) and 0xF
        val db = dominantColor and 0xF

        fun isDominantLike(px: Int): Boolean {
            val r = ((px shr 20) and 0xF)
            val g = ((px shr 12) and 0xF)
            val b = ((px shr 4) and 0xF)
            return abs(r - dr) <= 3 && abs(g - dg) <= 3 && abs(b - db) <= 3
        }

        val colHits = IntArray(cols)
        val rowHits = IntArray(rows)

        for (ry in 0 until rows) {
            val y = ry * step
            for (cx in 0 until cols) {
                val x = cx * step
                if (isDominantLike(bitmap.getPixel(x, y))) {
                    colHits[cx]++
                    rowHits[ry]++
                }
            }
        }

        val minColHits = ((yEnd - yStart) * 0.35f).toInt().coerceAtLeast(4)
        val minRowHits = ((xEnd - xStart) * 0.35f).toInt().coerceAtLeast(4)

        var leftCol = -1
        var rightCol = -1
        for (c in 0 until cols) {
            if (colHits[c] >= minColHits) {
                if (leftCol == -1) leftCol = c
                rightCol = c
            }
        }

        var topRow = -1
        var bottomRow = -1
        for (r in 0 until rows) {
            if (rowHits[r] >= minRowHits) {
                if (topRow == -1) topRow = r
                bottomRow = r
            }
        }

        if (leftCol == -1 || topRow == -1) return null

        val rect = RectF(
            (leftCol * step).toFloat(),
            (topRow * step).toFloat(),
            ((rightCol + 1) * step).toFloat(),
            ((bottomRow + 1) * step).toFloat()
        )

        // Проверяем, что область похожа на стол: достаточно широкая и не занимает весь экран впритык
        val ratio = rect.width() / rect.height().coerceAtLeast(1f)
        if (ratio !in 1.35f..2.6f) return null
        if (rect.width() < w * 0.45f || rect.height() < h * 0.35f) return null

        return rect
    }

    private fun quantizeColor(color: Int): Int {
        val r = (color shr 20) and 0xF
        val g = (color shr 12) and 0xF
        val b = (color shr 4) and 0xF
        return (r shl 8) or (g shl 4) or b
    }

    /**
     * Ищет шары внутри найденного стола по контрасту относительно сукна стола.
     */
    private fun findBalls(bitmap: Bitmap, table: RectF): List<Ball> {
        val step = 2
        val insetX = table.width() * 0.045f
        val insetY = table.height() * 0.06f

        val startX = (table.left + insetX).toInt().coerceAtLeast(0)
        val endX = (table.right - insetX).toInt().coerceAtMost(bitmap.width - 1)
        val startY = (table.top + insetY).toInt().coerceAtLeast(0)
        val endY = (table.bottom - insetY).toInt().coerceAtMost(bitmap.height - 1)

        val gridW = ((endX - startX) / step).coerceAtLeast(1)
        val gridH = ((endY - startY) / step).coerceAtLeast(1)
        if (gridW <= 4 || gridH <= 4) return emptyList()

        // Оцениваем средний цвет сукна в центре стола
        val centerSample = bitmap.getPixel(
            ((startX + endX) / 2).coerceIn(0, bitmap.width - 1),
            ((startY + endY) / 2).coerceIn(0, bitmap.height - 1)
        )
        val feltR = (centerSample shr 16) and 0xFF
        val feltG = (centerSample shr 8) and 0xFF
        val feltB = centerSample and 0xFF

        fun isDifferentFromFelt(p: Int): Boolean {
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            val diff = abs(r - feltR) + abs(g - feltG) + abs(b - feltB)
            // Отсекаем и сукно, и совсем чёрные дыры луз
            val isBlackHole = r < 32 && g < 32 && b < 32
            return diff > 68 && !isBlackHole
        }

        val pixels = IntArray(gridW * gridH)
        val rawMask = BooleanArray(gridW * gridH)

        for (gy in 0 until gridH) {
            val py = startY + gy * step
            val rowOffset = gy * gridW
            for (gx in 0 until gridW) {
                val px = startX + gx * step
                val p = bitmap.getPixel(px, py)
                pixels[rowOffset + gx] = p
                rawMask[rowOffset + gx] = isDifferentFromFelt(p)
            }
        }

        val cleanMask = BooleanArray(gridW * gridH)
        for (gy in 1 until gridH - 1) {
            for (gx in 1 until gridW - 1) {
                var neighbors = 0
                for (dy in -1..1) {
                    val rOff = (gy + dy) * gridW
                    for (dx in -1..1) {
                        if (rawMask[rOff + gx + dx]) neighbors++
                    }
                }
                cleanMask[gy * gridW + gx] = neighbors >= 4
            }
        }

        val visited = BooleanArray(gridW * gridH)
        val balls = mutableListOf<Ball>()
        val queue = ArrayDeque<Int>()

        val minR = (min(table.width(), table.height()) * 0.015f).coerceAtLeast(5f)
        val maxR = (min(table.width(), table.height()) * 0.055f).coerceAtLeast(26f)

        for (gy in 1 until gridH - 1) {
            for (gx in 1 until gridW - 1) {
                val idx = gy * gridW + gx
                if (visited[idx] || !cleanMask[idx]) continue

                visited[idx] = true
                queue.add(idx)

                var count = 0
                var sumX = 0f
                var sumY = 0f
                var minGx = gx
                var maxGx = gx
                var minGy = gy
                var maxGy = gy
                var whiteLikePixels = 0
                var totalLum = 0f

                while (queue.isNotEmpty()) {
                    val cur = queue.removeFirst()
                    val cx = cur % gridW
                    val cy = cur / gridW

                    val p = pixels[cur]
                    val r = ((p shr 16) and 0xFF) / 255f
                    val g = ((p shr 8) and 0xFF) / 255f
                    val b = (p and 0xFF) / 255f

                    val maxC = max(r, max(g, b))
                    val minC = min(r, min(g, b))
                    val sat = if (maxC > 0f) (maxC - minC) / maxC else 0f
                    val lum = (r + g + b) / 3f

                    count++
                    sumX += cx
                    sumY += cy
                    totalLum += lum

                    if (lum > 0.72f && sat < 0.30f) {
                        whiteLikePixels++
                    }

                    if (cx < minGx) minGx = cx
                    if (cx > maxGx) maxGx = cx
                    if (cy < minGy) minGy = cy
                    if (cy > maxGy) maxGy = cy

                    for (dy in -1..1) {
                        val ny = cy + dy
                        if (ny < 0 || ny >= gridH) continue
                        val rowOff = ny * gridW
                        for (dx in -1..1) {
                            val nx = cx + dx
                            if (nx < 0 || nx >= gridW) continue
                            val nIdx = rowOff + nx
                            if (!visited[nIdx] && cleanMask[nIdx]) {
                                visited[nIdx] = true
                                queue.add(nIdx)
                            }
                        }
                    }
                }

                val blobW = (maxGx - minGx + 1) * step.toFloat()
                val blobH = (maxGy - minGy + 1) * step.toFloat()
                val radius = (blobW + blobH) * 0.25f
                val aspect = if (blobH > 0f) blobW / blobH else 0f
                val area = count * step * step.toFloat()
                val boxArea = (blobW * blobH).coerceAtLeast(1f)
                val fillRatio = area / boxArea

                if (radius in minR..maxR && aspect in 0.65f..1.45f && fillRatio in 0.42f..0.96f && count >= 4) {
                    val centerX = startX + (sumX / count) * step
                    val centerY = startY + (sumY / count) * step
                    val whiteRatio = whiteLikePixels.toFloat() / count
                    val avgLum = totalLum / count
                    balls.add(
                        Ball(
                            x = centerX,
                            y = centerY,
                            radius = radius,
                            isWhiteCue = whiteRatio > 0.35f,
                            brightness = avgLum * 255f
                        )
                    )
                }
            }
        }

        return mergeCloseBlobs(balls)
    }

    private fun mergeCloseBlobs(balls: List<Ball>): List<Ball> {
        if (balls.size <= 1) return balls
        val merged = mutableListOf<Ball>()
        val used = BooleanArray(balls.size)

        for (i in balls.indices) {
            if (used[i]) continue
            var cur = balls[i]
            used[i] = true
            for (j in i + 1 until balls.size) {
                if (used[j]) continue
                val other = balls[j]
                val dist = hypot(cur.x - other.x, cur.y - other.y)
                if (dist < (cur.radius + other.radius) * 0.72f) {
                    used[j] = true
                    cur = Ball(
                        x = (cur.x + other.x) * 0.5f,
                        y = (cur.y + other.y) * 0.5f,
                        radius = max(cur.radius, other.radius),
                        isWhiteCue = cur.isWhiteCue || other.isWhiteCue,
                        brightness = max(cur.brightness, other.brightness)
                    )
                }
            }
            merged.add(cur)
        }
        return merged
    }
}
