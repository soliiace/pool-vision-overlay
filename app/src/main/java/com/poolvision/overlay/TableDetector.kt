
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
            val detected = findTableBounds(bitmap)

            if (detected != null) {
                smoothTableBounds(cachedTable, detected).also {
                    cachedTable = it
                }
            } else {
                cachedTable
            }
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
 * Определяет внутреннюю область игрового поля.
 *
 * Сначала выделяет сукно по HSV, затем уточняет границы
 * по нескольким горизонтальным и вертикальным сечениям.
 *
 * В отличие от обычного boundingRect, границы не определяются
 * по крайним пикселям всей связной цветовой области.
 */
private fun findTableBounds(bitmap: Bitmap): RectF? {
    val w = bitmap.width
    val h = bitmap.height

    if (w < 100 || h < 100) return null

    val hsv = FloatArray(3)

    // Образцы берём из центральной области.
    val hues = mutableListOf<Float>()
    val saturations = mutableListOf<Float>()
    val values = mutableListOf<Float>()

    for (sy in 0..6) {
        for (sx in 0..6) {
            val x = (w * (0.36f + sx * 0.046f))
                .toInt().coerceIn(0, w - 1)

            val y = (h * (0.34f + sy * 0.053f))
                .toInt().coerceIn(0, h - 1)

            android.graphics.Color.colorToHSV(
                bitmap.getPixel(x, y), hsv
            )

            hues.add(hsv[0])
            saturations.add(hsv[1])
            values.add(hsv[2])
        }
    }

    val feltHue = median(hues)
    val feltSat = median(saturations)
    val feltValue = median(values)

    if (feltSat < 0.12f || feltValue < 0.08f) return null

    fun matchesFelt(x: Int, y: Int): Boolean {
        if (x !in 0 until w || y !in 0 until h) return false

        android.graphics.Color.colorToHSV(
            bitmap.getPixel(x, y), hsv
        )

        val hueDiff = abs(hsv[0] - feltHue)
        val hueDistance = min(hueDiff, 360f - hueDiff)

        val saturationDiff = abs(hsv[1] - feltSat)

        val valueMatches =
            hsv[2] >= max(0.06f, feltValue * 0.30f) &&
            hsv[2] <= min(1f, feltValue * 1.65f + 0.08f)

        return hueDistance <= 13f &&
            saturationDiff <= 0.30f &&
            valueMatches
    }

    /*
     * Ищем границу не по одному пикселю, а по устойчивому
     * переходу цвета: три последовательных несовпадения.
     */
    fun scanHorizontal(y: Int, direction: Int): Int? {
        val center = w / 2
        var misses = 0

        for (distance in 0 until w / 2) {
            val x = center + distance * direction

            if (matchesFelt(x, y)) {
                misses = 0
            } else {
                misses++

                if (misses >= 3) {
                    return x - (misses - 1) * direction
                }
            }
        }

        return null
    }

    fun scanVertical(x: Int, direction: Int): Int? {
        val center = h / 2
        var misses = 0

        for (distance in 0 until h / 2) {
            val y = center + distance * direction

            if (matchesFelt(x, y)) {
                misses = 0
            } else {
                misses++

                if (misses >= 3) {
                    return y - (misses - 1) * direction
                }
            }
        }

        return null
    }

    fun medianInt(items: List<Int>): Int? {
        if (items.isEmpty()) return null
        val sorted = items.sorted()
        return sorted[sorted.size / 2]
    }

    // Несколько сечений уменьшают влияние шаров и разметки.
    val horizontalY = listOf(
        0.28f, 0.36f, 0.44f, 0.56f, 0.64f, 0.72f
    ).map { (h * it).toInt() }

    val verticalX = listOf(
        0.25f, 0.35f, 0.42f, 0.58f, 0.65f, 0.75f
    ).map { (w * it).toInt() }

    val leftCandidates = horizontalY.mapNotNull {
        scanHorizontal(it, -1)
    }

    val rightCandidates = horizontalY.mapNotNull {
        scanHorizontal(it, 1)
    }

    val topCandidates = verticalX.mapNotNull {
        scanVertical(it, -1)
    }

    val bottomCandidates = verticalX.mapNotNull {
        scanVertical(it, 1)
    }

    val left = medianInt(leftCandidates) ?: return null
    val right = medianInt(rightCandidates) ?: return null
    val top = medianInt(topCandidates) ?: return null
    val bottom = medianInt(bottomCandidates) ?: return null

    val rect = RectF(
        left.toFloat(),
        top.toFloat(),
        right.toFloat(),
        bottom.toFloat()
    )

    if (rect.width() <= 0f || rect.height() <= 0f) return null

    val ratio = rect.width() / rect.height()

    if (ratio !in 1.25f..3.0f) return null
    if (rect.width() < w * 0.35f) return null
    if (rect.height() < h * 0.25f) return null

    return rect
}


    /**
     * Морфологическое замыкание:
     * сначала расширение маски, затем сужение.
     *
     * Убирает небольшие отверстия и разрывы в области сукна.
     */
    private fun closeMask(
        source: BooleanArray,
        width: Int,
        height: Int
    ): BooleanArray {

        val dilated = BooleanArray(source.size)
        val result = BooleanArray(source.size)

        // Dilate.
        for (y in 1 until height - 1) {
            for (x in 1 until width - 1) {
                var found = false

                for (dy in -1..1) {
                    for (dx in -1..1) {
                        if (source[(y + dy) * width + x + dx]) {
                            found = true
                        }
                    }
                }

                dilated[y * width + x] = found
            }
        }

        // Erode.
        for (y in 1 until height - 1) {
            for (x in 1 until width - 1) {
                var filled = true

                for (dy in -1..1) {
                    for (dx in -1..1) {
                        if (!dilated[(y + dy) * width + x + dx]) {
                            filled = false
                        }
                    }
                }

                result[y * width + x] = filled
            }
        }

        return result
    }

    private fun median(values: List<Float>): Float {
        if (values.isEmpty()) return 0f

        val sorted = values.sorted()
        return sorted[sorted.size / 2]
    }

    /**
     * Сглаживает небольшие скачки границ между контрольными кадрами.
     */
    private fun smoothTableBounds(
        previous: RectF?,
        detected: RectF
    ): RectF {

        if (previous == null) {
            return RectF(detected)
        }

        val oldWeight = 0.72f
        val newWeight = 1f - oldWeight

        return RectF(
            previous.left * oldWeight + detected.left * newWeight,
            previous.top * oldWeight + detected.top * newWeight,
            previous.right * oldWeight + detected.right * newWeight,
            previous.bottom * oldWeight + detected.bottom * newWeight
        )
    }

    /**
     * Ищет шары внутри игровой области по контрасту относительно сукна.
     */
    private fun findBalls(
        bitmap: Bitmap,
        table: RectF
    ): List<Ball> {

        val step = 2

        // tableRect теперь соответствует области сукна.
        // Не используем прежний большой отступ, чтобы не терять шары
        // рядом с бортами.
        val insetX = max(2f, table.width() * 0.008f)
        val insetY = max(2f, table.height() * 0.008f)

        val startX = (table.left + insetX)
            .toInt()
            .coerceAtLeast(0)

        val endX = (table.right - insetX)
            .toInt()
            .coerceAtMost(bitmap.width - 1)

        val startY = (table.top + insetY)
            .toInt()
            .coerceAtLeast(0)

        val endY = (table.bottom - insetY)
            .toInt()
            .coerceAtMost(bitmap.height - 1)

        val gridW = ((endX - startX) / step).coerceAtLeast(1)
        val gridH = ((endY - startY) / step).coerceAtLeast(1)

        if (gridW <= 4 || gridH <= 4) {
            return emptyList()
        }

        // Цвет сукна берём из центра игровой области.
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

            val diff =
                abs(r - feltR) +
                abs(g - feltG) +
                abs(b - feltB)

            val isBlackHole =
                r < 32 && g < 32 && b < 32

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

        // Удаляем мелкий шум.
        val cleanMask = BooleanArray(gridW * gridH)

        for (gy in 1 until gridH - 1) {
            for (gx in 1 until gridW - 1) {
                var neighbors = 0

                for (dy in -1..1) {
                    val rowOffset = (gy + dy) * gridW

                    for (dx in -1..1) {
                        if (rawMask[rowOffset + gx + dx]) {
                            neighbors++
                        }
                    }
                }

                cleanMask[gy * gridW + gx] = neighbors >= 4
            }
        }

        val visited = BooleanArray(gridW * gridH)
        val balls = mutableListOf<Ball>()
        val queue = ArrayDeque<Int>()

        val minR = (min(table.width(), table.height()) * 0.015f)
            .coerceAtLeast(5f)

        val maxR = (min(table.width(), table.height()) * 0.055f)
            .coerceAtLeast(26f)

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

                    val sat = if (maxC > 0f) {
                        (maxC - minC) / maxC
                    } else {
                        0f
                    }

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

                        val rowOffset = ny * gridW

                        for (dx in -1..1) {
                            val nx = cx + dx
                            if (nx < 0 || nx >= gridW) continue

                            val nIdx = rowOffset + nx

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

                if (
                    radius in minR..maxR &&
                    aspect in 0.65f..1.45f &&
                    fillRatio in 0.42f..0.96f &&
                    count >= 4
                ) {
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

                val dist = hypot(
                    cur.x - other.x,
                    cur.y - other.y
                )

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
