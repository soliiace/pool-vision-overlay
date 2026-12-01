package com.poolvision.overlay

import android.graphics.Bitmap
import android.graphics.RectF
import java.util.ArrayDeque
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
        val table = if (cachedTable == null || frameCounter % 15 == 0) {
            findTableBounds(bitmap).also { if (it != null) cachedTable = it }
        } else {
            cachedTable
        } ?: return SceneState()

        val balls = findBalls(bitmap, table)
        val cueBall = balls
            .filter { it.isWhiteCue }
            .maxByOrNull { it.brightness }

        return SceneState(
            tableRect = table,
            cueBall = cueBall,
            balls = balls
        )
    }

    private fun findTableBounds(bitmap: Bitmap): RectF? {
        val w = bitmap.width
        val h = bitmap.height
        val step = 4

        val cols = w / step
        val rows = h / step
        if (cols <= 4 || rows <= 4) return null

        val colFeltCount = IntArray(cols)
        val rowFeltCount = IntArray(rows)

        for (ry in 0 until rows) {
            val y = ry * step
            for (cx in 0 until cols) {
                val x = cx * step
                val p = bitmap.getPixel(x, y)
                if (isFeltColor(p)) {
                    colFeltCount[cx]++
                    rowFeltCount[ry]++
                }
            }
        }

        val minColHits = (rows * 0.22f).toInt().coerceAtLeast(6)
        val minRowHits = (cols * 0.22f).toInt().coerceAtLeast(6)

        var leftCol = -1
        var rightCol = -1
        for (c in 0 until cols) {
            if (colFeltCount[c] >= minColHits) {
                if (leftCol == -1) leftCol = c
                rightCol = c
            }
        }

        var topRow = -1
        var bottomRow = -1
        for (r in 0 until rows) {
            if (rowFeltCount[r] >= minRowHits) {
                if (topRow == -1) topRow = r
                bottomRow = r
            }
        }

        if (leftCol == -1 || rightCol - leftCol < cols * 0.35f) return null
        if (topRow == -1 || bottomRow - topRow < rows * 0.25f) return null

        return RectF(
            (leftCol * step).toFloat(),
            (topRow * step).toFloat(),
            (rightCol * step).toFloat(),
            (bottomRow * step).toFloat()
        )
    }

    private fun findBalls(bitmap: Bitmap, table: RectF): List<Ball> {
        val step = 3
        val insetX = table.width() * 0.035f
        val insetY = table.height() * 0.045f

        val startX = (table.left + insetX).toInt().coerceAtLeast(0)
        val endX = (table.right - insetX).toInt().coerceAtMost(bitmap.width - 1)
        val startY = (table.top + insetY).toInt().coerceAtLeast(0)
        val endY = (table.bottom - insetY).toInt().coerceAtMost(bitmap.height - 1)

        val gridW = ((endX - startX) / step).coerceAtLeast(1)
        val gridH = ((endY - startY) / step).coerceAtLeast(1)
        if (gridW <= 4 || gridH <= 4) return emptyList()

        // Собираем пиксели стола в один массив для быстрого чтения и морфологической очистки
        val pixels = IntArray(gridW * gridH)
        val rawMask = BooleanArray(gridW * gridH)

        for (gy in 0 until gridH) {
            val py = startY + gy * step
            val rowOffset = gy * gridW
            for (gx in 0 until gridW) {
                val px = startX + gx * step
                val p = bitmap.getPixel(px, py)
                pixels[rowOffset + gx] = p
                rawMask[rowOffset + gx] = !isFeltColor(p) && !isPocketHole(p)
            }
        }

        // Лёгкая медианная фильтрация 3x3: убирает одиночные блики, искры кия и мелкий шум интерфейса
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

        val minR = (min(table.width(), table.height()) * 0.014f).coerceAtLeast(6f)
        val maxR = (min(table.width(), table.height()) * 0.048f).coerceAtLeast(24f)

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
                var totalV = 0f

                while (queue.isNotEmpty()) {
                    val cur = queue.removeFirst()
                    val cx = cur % gridW
                    val cy = cur / gridW

                    val p = pixels[cur]
                    val (sat, valB) = getSatAndVal(p)

                    count++
                    sumX += cx
                    sumY += cy
                    totalV += valB

                    // Белый биток имеет высокую яркость V и низкую насыщенность S (с учётом лёгкой тени на краях шара)
                    if (valB > 0.78f && sat < 0.24f) {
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

                if (radius in minR..maxR && aspect in 0.65f..1.45f && fillRatio in 0.45f..0.95f && count >= 5) {
                    val centerX = startX + (sumX / count) * step
                    val centerY = startY + (sumY / count) * step
                    val whiteRatio = whiteLikePixels.toFloat() / count
                    val avgVal = totalV / count
                    balls.add(
                        Ball(
                            x = centerX,
                            y = centerY,
                            radius = radius,
                            isWhiteCue = whiteRatio > 0.38f,
                            brightness = avgVal * 255f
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

    private fun isFeltColor(color: Int): Boolean {
        val r = ((color shr 16) and 0xFF) / 255f
        val g = ((color shr 8) and 0xFF) / 255f
        val b = (color and 0xFF) / 255f

        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        val delta = maxC - minC

        // Сукно не должно быть слишком тёмным (луза/тень) или выбеленным бликом
        if (maxC < 0.16f || maxC > 0.90f) return false
        val sat = if (maxC > 0f) delta / maxC else 0f
        if (sat < 0.25f) return false

        // Вычисляем Hue в градусах [0..360)
        val hue = when {
            delta < 0.0001f -> 0f
            maxC == g -> 60f * (((b - r) / delta) + 2f)
            maxC == b -> 60f * (((r - g) / delta) + 4f)
            else -> 60f * (((g - b) / delta) % 6f)
        }.let { if (it < 0f) it + 360f else it }

        // Классические столы 8 Ball Pool: изумрудно-зелёные (85°..165°) и сине-голубые (175°..235°)
        return hue in 85f..235f
    }

    private fun isPocketHole(color: Int): Boolean {
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        return r < 42 && g < 42 && b < 42
    }

    private fun getSatAndVal(color: Int): Pair<Float, Float> {
        val r = ((color shr 16) and 0xFF) / 255f
        val g = ((color shr 8) and 0xFF) / 255f
        val b = (color and 0xFF) / 255f
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        val sat = if (maxC > 0f) (maxC - minC) / maxC else 0f
        return sat to maxC
    }
}
