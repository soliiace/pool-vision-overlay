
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
     * Выделяет игровую поверхность по цвету сукна.
     *
     * Ищется крупнейшая связная область, похожая на цвет сукна,
     * а не внешний силуэт стола.
     *
     * Используется HSV:
     * - Hue — основной цвет сукна;
     * - Saturation — насыщенность;
     * - Value — яркость с допуском на тени.
     *
     * Результат возвращается как RectF для совместимости
     * с существующей геометрией PoolOverlayView.
     */
    private fun findTableBounds(bitmap: Bitmap): RectF? {
        val w = bitmap.width
        val h = bitmap.height
        val step = 2

        val cols = (w + step - 1) / step
        val rows = (h + step - 1) / step

        if (cols < 40 || rows < 30) return null

        // Собираем несколько образцов цвета из центральной области.
        // Медиана помогает не учитывать случайно попавшие в выборку шары.
        val sampleHues = mutableListOf<Float>()
        val sampleSaturations = mutableListOf<Float>()
        val sampleValues = mutableListOf<Float>()

        val hsv = FloatArray(3)

        for (sy in 0..8) {
            for (sx in 0..8) {
                val x = (w * (0.35f + sx * 0.0375f))
                    .toInt()
                    .coerceIn(0, w - 1)

                val y = (h * (0.30f + sy * 0.05f))
                    .toInt()
                    .coerceIn(0, h - 1)

                android.graphics.Color.colorToHSV(
                    bitmap.getPixel(x, y),
                    hsv
                )

                sampleHues.add(hsv[0])
                sampleSaturations.add(hsv[1])
                sampleValues.add(hsv[2])
            }
        }

        val feltHue = median(sampleHues)
        val feltSaturation = median(sampleSaturations)
        val feltValue = median(sampleValues)

        // Не принимаем практически бесцветную или слишком тёмную область
        // за достоверный образец сукна.
        if (feltSaturation < 0.12f || feltValue < 0.08f) {
            return null
        }

        // Формируем маску пикселей, похожих на цвет сукна.
        val rawMask = BooleanArray(cols * rows)

        for (gy in 0 until rows) {
            val y = (gy * step).coerceAtMost(h - 1)

            for (gx in 0 until cols) {
                val x = (gx * step).coerceAtMost(w - 1)

                android.graphics.Color.colorToHSV(
                    bitmap.getPixel(x, y),
                    hsv
                )

                val hueDifference = abs(hsv[0] - feltHue)
                val hueDistance = min(
                    hueDifference,
                    360f - hueDifference
                )

                val saturationMatches =
                    abs(hsv[1] - feltSaturation) <= 0.42f

                // Широкий допуск по яркости позволяет сохранить
                // участки сукна, затемнённые тенями от бортов.
                val valueMatches =
                    hsv[2] >= max(0.06f, feltValue * 0.28f) &&
                    hsv[2] <= min(1f, feltValue * 1.85f + 0.10f)

                rawMask[gy * cols + gx] =
                    hueDistance <= 18f &&
                    saturationMatches &&
                    valueMatches
            }
        }

        // Заполняем небольшие разрывы от бликов, текстуры и шаров.
        val mask = closeMask(rawMask, cols, rows)

        // Ищем крупнейшую связную область сукна.
        val visited = BooleanArray(mask.size)
        val queue = IntArray(mask.size)

        var bestCount = 0
        var bestMinX = 0
        var bestMaxX = 0
        var bestMinY = 0
        var bestMaxY = 0

        for (index in mask.indices) {
            if (!mask[index] || visited[index]) continue

            var head = 0
            var tail = 0

            queue[tail++] = index
            visited[index] = true

            var count = 0

            var minX = index % cols
            var maxX = minX
            var minY = index / cols
            var maxY = minY

            while (head < tail) {
                val current = queue[head++]

                val x = current % cols
                val y = current / cols

                count++

                minX = min(minX, x)
                maxX = max(maxX, x)
                minY = min(minY, y)
                maxY = max(maxY, y)

                // 8-связность.
                for (dy in -1..1) {
                    for (dx in -1..1) {
                        if (dx == 0 && dy == 0) continue

                        val nx = x + dx
                        val ny = y + dy

                        if (nx !in 0 until cols || ny !in 0 until rows) {
                            continue
                        }

                        val next = ny * cols + nx

                        if (mask[next] && !visited[next]) {
                            visited[next] = true
                            queue[tail++] = next
                        }
                    }
                }
            }

            if (count > bestCount) {
                bestCount = count
                bestMinX = minX
                bestMaxX = maxX
                bestMinY = minY
                bestMaxY = maxY
            }
        }

        // Слишком маленькая область не может быть игровым полем.
        if (bestCount < mask.size * 0.08f) {
            return null
        }

        val rect = RectF(
            (bestMinX * step).toFloat(),
            (bestMinY * step).toFloat(),
            min(((bestMaxX + 1) * step).toFloat(), w.toFloat()),
            min(((bestMaxY + 1) * step).toFloat(), h.toFloat())
        )

        // Проверяем примерные пропорции игрового поля.
        val ratio = rect.width() / rect.height().coerceAtLeast(1f)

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
