
package com.poolvision.overlay

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.Log
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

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

    private data class EdgeLine(
        val position: Int,
        val support: Int,
        val strength: Long
    )

    private var cachedTable: RectF? = null
    private var frameCounter = 0

    private var lastVerticalLines: List<EdgeLine> = emptyList()
    private var lastHorizontalLines: List<EdgeLine> = emptyList()
    private var lastDetectedRect: RectF? = null

    private const val TAG = "TableDetector"

    private const val DETECTION_INTERVAL = 1

    // Минимальная протяжённость линии относительно стороны изображения.
    private const val MIN_LINE_SUPPORT = 0.50f

    // Минимальный порог градиента Собеля.
    private const val MIN_GRADIENT = 45

    // Адаптивный порог относительно максимального градиента.
    private const val GRADIENT_FACTOR = 0.20f

    // Минимальное расстояние между найденными линиями.
    private const val MIN_LINE_DISTANCE = 0.012f

    private const val OLD_WEIGHT = 0.72f

    fun resetTracking() {
        cachedTable = null
        frameCounter = 0

        lastVerticalLines = emptyList()
        lastHorizontalLines = emptyList()
        lastDetectedRect = null

        Log.d(TAG, "Tracking reset")
    }

    /**
     * Основной метод анализа кадра.
     */
    fun analyze(bitmap: Bitmap): SceneState {
        if (bitmap.width < 100 || bitmap.height < 100) {
            Log.w(TAG, "Frame too small: ${bitmap.width}x${bitmap.height}")
            return SceneState()
        }

        frameCounter++

        lastVerticalLines = emptyList()
        lastHorizontalLines = emptyList()
        lastDetectedRect = null

        val detected = if (
            cachedTable == null ||
            frameCounter % DETECTION_INTERVAL == 0
        ) {
            findTableBounds(bitmap)
        } else {
            null
        }

        if (detected != null) {
            cachedTable = smoothTableBounds(cachedTable, detected)
        }

        val table = cachedTable ?: run {
            Log.w(TAG, "Table not detected")
            drawDetectedLines(bitmap)
            return SceneState()
        }

        val balls = findBalls(bitmap, table)

        // Отрисовываем линии после поиска шаров,
        // чтобы диагностические линии не влияли на их обнаружение.
        drawDetectedLines(bitmap)

        val cueBall = balls
            .filter { it.isWhiteCue }
            .maxByOrNull {
                it.radius * 2f + it.brightness * 0.05f
            }
            ?: balls.maxByOrNull { it.brightness }

        return SceneState(
            tableRect = RectF(table),
            cueBall = cueBall,
            balls = balls
        )
    }

    /**
     * Ищет границы игрового поля по вертикальным
     * и горизонтальным линиям Собеля.
     *
     * Выбираются две наиболее протяжённые линии
     * каждого направления.
     */
    private fun findTableBounds(bitmap: Bitmap): RectF? {
        val width = bitmap.width
        val height = bitmap.height

        Log.d(TAG, "========== TABLE EDGE DETECTION ==========")
        Log.d(TAG, "Frame #$frameCounter, image: ${width}x${height}")

        val gray = toGrayscale(bitmap)
        val blurred = boxBlur(gray, width, height)

        val gxValues = IntArray(width * height)
        val gyValues = IntArray(width * height)

        var maxGx = 0
        var maxGy = 0

        // 1. Вычисляем градиенты Собеля.
        for (y in 1 until height - 1) {
            for (x in 1 until width - 1) {
                val i = y * width + x

                val gx =
                    -blurred[i - width - 1] +
                            blurred[i - width + 1] -
                            2 * blurred[i - 1] +
                            2 * blurred[i + 1] -
                            blurred[i + width - 1] +
                            blurred[i + width + 1]

                val gy =
                    -blurred[i - width - 1] -
                            2 * blurred[i - width] -
                            blurred[i - width + 1] +
                            blurred[i + width - 1] +
                            2 * blurred[i + width] +
                            blurred[i + width + 1]

                val absGx = abs(gx)
                val absGy = abs(gy)

                gxValues[i] = absGx
                gyValues[i] = absGy

                maxGx = max(maxGx, absGx)
                maxGy = max(maxGy, absGy)
            }
        }

        Log.d(TAG, "Max Sobel X: $maxGx")
        Log.d(TAG, "Max Sobel Y: $maxGy")

        if (maxGx == 0 || maxGy == 0) {
            Log.w(TAG, "No gradients detected")
            return null
        }

        val thresholdX = max(
            MIN_GRADIENT,
            (maxGx * GRADIENT_FACTOR).toInt()
        )

        val thresholdY = max(
            MIN_GRADIENT,
            (maxGy * GRADIENT_FACTOR).toInt()
        )

        Log.d(TAG, "Threshold X: $thresholdX")
        Log.d(TAG, "Threshold Y: $thresholdY")

        // 2. Суммируем градиенты по столбцам и строкам.
        val verticalSupport = IntArray(width)
        val horizontalSupport = IntArray(height)

        val verticalStrength = LongArray(width)
        val horizontalStrength = LongArray(height)

        for (y in 1 until height - 1) {
            for (x in 1 until width - 1) {
                val i = y * width + x

                val gx = gxValues[i]
                val gy = gyValues[i]

                if (gx >= thresholdX) {
                    verticalSupport[x]++
                    verticalStrength[x] += gx.toLong()
                }

                if (gy >= thresholdY) {
                    horizontalSupport[y]++
                    horizontalStrength[y] += gy.toLong()
                }
            }
        }

        // 3. Ищем длинные вертикальные и горизонтальные линии.
        val verticalLines = findLines(
            support = verticalSupport,
            strength = verticalStrength,
            minSupport = (height * MIN_LINE_SUPPORT).toInt()
        )

        val horizontalLines = findLines(
            support = horizontalSupport,
            strength = horizontalStrength,
            minSupport = (width * MIN_LINE_SUPPORT).toInt()
        )

        lastVerticalLines = verticalLines
        lastHorizontalLines = horizontalLines

        // 4. Выводим все найденные линии в Logcat.
        Log.d(TAG, "---------- VERTICAL LINES ----------")
        Log.d(TAG, "Found: ${verticalLines.size}")

        verticalLines.forEachIndexed { index, line ->
            Log.d(
                TAG,
                "VERTICAL #$index: " +
                        "x=${line.position}, " +
                        "support=${line.support}/$height, " +
                        "strength=${line.strength}"
            )
        }

        Log.d(TAG, "---------- HORIZONTAL LINES ----------")
        Log.d(TAG, "Found: ${horizontalLines.size}")

        horizontalLines.forEachIndexed { index, line ->
            Log.d(
                TAG,
                "HORIZONTAL #$index: " +
                        "y=${line.position}, " +
                        "support=${line.support}/$width, " +
                        "strength=${line.strength}"
            )
        }

        /*
         * Требуются как минимум две линии каждого направления.
         * Берём две самые протяжённые линии.
         */
        if (verticalLines.size < 2 || horizontalLines.size < 2) {
            Log.w(
                TAG,
                "Not enough lines: " +
                        "vertical=${verticalLines.size}, " +
                        "horizontal=${horizontalLines.size}"
            )
            return null
        }

        val left = verticalLines[1].position
        val right = verticalLines[0].position

        val top = horizontalLines[1].position
        val bottom = horizontalLines[0].position

        // 5. Формируем прямоугольник.
        val rect = RectF(
            min(left, right).toFloat(),
            min(top, bottom).toFloat(),
            max(left, right).toFloat(),
            max(top, bottom).toFloat()
        )

        Log.d(
            TAG,
            "Candidate rectangle: " +
                    "left=${rect.left}, " +
                    "top=${rect.top}, " +
                    "right=${rect.right}, " +
                    "bottom=${rect.bottom}"
        )

        // Проверяем корректность геометрии.
        if (rect.width() < width * 0.35f) {
            Log.w(TAG, "Rejected: rectangle width too small")
            return null
        }

        if (rect.height() < height * 0.25f) {
            Log.w(TAG, "Rejected: rectangle height too small")
            return null
        }

        val ratio = rect.width() / rect.height()

        if (ratio !in 1.25f..3.0f) {
            Log.w(TAG, "Rejected: invalid aspect ratio $ratio")
            return null
        }

        if (rect.width() < width * 0.40f) {
            Log.w(TAG, "Rejected: rectangle width below final threshold")
            return null
        }

        if (rect.height() < height * 0.30f) {
            Log.w(TAG, "Rejected: rectangle height below final threshold")
            return null
        }

        lastDetectedRect = RectF(rect)

        Log.d(
            TAG,
            "ACCEPTED RECTANGLE: " +
                    "left=${rect.left}, " +
                    "top=${rect.top}, " +
                    "right=${rect.right}, " +
                    "bottom=${rect.bottom}, " +
                    "width=${rect.width()}, " +
                    "height=${rect.height()}, " +
                    "ratio=$ratio"
        )

        return rect
    }

    /**
     * Из профиля градиентов извлекает отдельные линии.
     *
     * Каждая линия характеризуется:
     * position — координата;
     * support — количество пикселей с сильным градиентом;
     * strength — суммарная сила градиента.
     */
    private fun findLines(
        support: IntArray,
        strength: LongArray,
        minSupport: Int
    ): List<EdgeLine> {

        if (support.size < 3) return emptyList()

        val minDistance = max(
            5,
            (support.size * MIN_LINE_DISTANCE).toInt()
        )

        val candidates = mutableListOf<EdgeLine>()

        for (i in 1 until support.size - 1) {
            val current = support[i]

            if (current < minSupport) continue

            if (
                current >= support[i - 1] &&
                current >= support[i + 1]
            ) {
                candidates.add(
                    EdgeLine(
                        position = i,
                        support = current,
                        strength = strength[i]
                    )
                )
            }
        }

        // Сначала самые протяжённые линии.
        candidates.sortWith(
            compareByDescending<EdgeLine> { it.support }
                .thenByDescending { it.strength }
        )

        val selected = mutableListOf<EdgeLine>()

        for (candidate in candidates) {
            val tooClose = selected.any {
                abs(it.position - candidate.position) < minDistance
            }

            if (!tooClose) {
                selected.add(candidate)
            }
        }

        return selected.sortedWith(
            compareByDescending<EdgeLine> { it.support }
                .thenByDescending { it.strength }
        )
    }

    /**
     * Перевод изображения в оттенки серого.
     */
    private fun toGrayscale(bitmap: Bitmap): IntArray {
        val width = bitmap.width
        val height = bitmap.height

        val pixels = IntArray(width * height)

        bitmap.getPixels(
            pixels,
            0,
            width,
            0,
            0,
            width,
            height
        )

        return IntArray(pixels.size) { i ->
            val color = pixels[i]

            val r = Color.red(color)
            val g = Color.green(color)
            val b = Color.blue(color)

            (r * 299 + g * 587 + b * 114) / 1000
        }
    }

    /**
     * Простое размытие 3x3 перед применением Собеля.
     */
    private fun boxBlur(
        source: IntArray,
        width: Int,
        height: Int
    ): IntArray {

        val result = source.copyOf()

        for (y in 1 until height - 1) {
            for (x in 1 until width - 1) {
                var sum = 0

                for (dy in -1..1) {
                    for (dx in -1..1) {
                        sum += source[
                            (y + dy) * width + x + dx
                        ]
                    }
                }

                result[y * width + x] = sum / 9
            }
        }

        return result
    }

    /**
     * Сглаживание положения стола между кадрами.
     */
    private fun smoothTableBounds(
        previous: RectF?,
        detected: RectF
    ): RectF {

        if (previous == null) {
            return RectF(detected)
        }

        val newWeight = 1f - OLD_WEIGHT

        return RectF(
            previous.left * OLD_WEIGHT + detected.left * newWeight,
            previous.top * OLD_WEIGHT + detected.top * newWeight,
            previous.right * OLD_WEIGHT + detected.right * newWeight,
            previous.bottom * OLD_WEIGHT + detected.bottom * newWeight
        )
    }

    /**
     * Отрисовка всех найденных линий непосредственно на Bitmap.
     *
     * Вертикальные:
     *   зелёный — остальные;
     *   красный — две выбранные.
     *
     * Горизонтальные:
     *   голубой — остальные;
     *   жёлтый — две выбранные.
     *
     * Итоговый прямоугольник:
     *   фиолетовый.
     */
    private fun drawDetectedLines(bitmap: Bitmap) {
        if (!bitmap.isMutable) {
            Log.w(TAG, "Bitmap is immutable: cannot draw diagnostic lines")
            return
        }

        val canvas = Canvas(bitmap)

        val normalStroke = max(2f, bitmap.width * 0.0025f)
        val selectedStroke = normalStroke * 2f

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }

        // Вертикальные линии.
        lastVerticalLines.forEachIndexed { index, line ->
            val selected = index < 2

            paint.color = if (selected) {
                Color.RED
            } else {
                Color.GREEN
            }

            paint.strokeWidth = if (selected) {
                selectedStroke
            } else {
                normalStroke
            }

            canvas.drawLine(
                line.position.toFloat(),
                0f,
                line.position.toFloat(),
                bitmap.height.toFloat(),
                paint
            )

            Log.d(
                TAG,
                "DRAW VERTICAL #$index at x=${line.position}, " +
                        "selected=$selected"
            )
        }

        // Горизонтальные линии.
        lastHorizontalLines.forEachIndexed { index, line ->
            val selected = index < 2

            paint.color = if (selected) {
                Color.YELLOW
            } else {
                Color.CYAN
            }

            paint.strokeWidth = if (selected) {
                selectedStroke
            } else {
                normalStroke
            }

            canvas.drawLine(
                0f,
                line.position.toFloat(),
                bitmap.width.toFloat(),
                line.position.toFloat(),
                paint
            )

            Log.d(
                TAG,
                "DRAW HORIZONTAL #$index at y=${line.position}, " +
                        "selected=$selected"
            )
        }

        // Итоговая рамка, если геометрия прошла проверки.
        lastDetectedRect?.let { rect ->
            paint.color = Color.MAGENTA
            paint.strokeWidth = selectedStroke * 1.5f

            canvas.drawRect(rect, paint)
        }

        Log.d(
            TAG,
            "Diagnostic drawing completed: " +
                    "${lastVerticalLines.size} vertical, " +
                    "${lastHorizontalLines.size} horizontal"
        )
    }

    /**
     * Поиск шаров внутри найденной области стола.
     */
    private fun findBalls(
        bitmap: Bitmap,
        table: RectF
    ): List<Ball> {

        val step = 2

        val insetX = max(2f, table.width() * 0.008f)
        val insetY = max(2f, table.height() * 0.008f)

        val startX = (table.left + insetX)
            .toInt().coerceAtLeast(0)

        val endX = (table.right - insetX)
            .toInt().coerceAtMost(bitmap.width - 1)

        val startY = (table.top + insetY)
            .toInt().coerceAtLeast(0)

        val endY = (table.bottom - insetY)
            .toInt().coerceAtMost(bitmap.height - 1)

        val gridW = ((endX - startX) / step).coerceAtLeast(1)
        val gridH = ((endY - startY) / step).coerceAtLeast(1)

        if (gridW <= 4 || gridH <= 4) {
            return emptyList()
        }

        val centerSample = bitmap.getPixel(
            ((startX + endX) / 2).coerceIn(0, bitmap.width - 1),
            ((startY + endY) / 2).coerceIn(0, bitmap.height - 1)
        )

        val feltR = Color.red(centerSample)
        val feltG = Color.green(centerSample)
        val feltB = Color.blue(centerSample)

        fun isDifferentFromFelt(pixel: Int): Boolean {
            val r = Color.red(pixel)
            val g = Color.green(pixel)
            val b = Color.blue(pixel)

            val diff =
                abs(r - feltR) +
                        abs(g - feltG) +
                        abs(b - feltB)

            val isBlackHole = r < 32 && g < 32 && b < 32

            return diff > 68 && !isBlackHole
        }

        val pixels = IntArray(gridW * gridH)
        val mask = BooleanArray(gridW * gridH)

        for (gy in 0 until gridH) {
            for (gx in 0 until gridW) {
                val px = startX + gx * step
                val py = startY + gy * step

                val index = gy * gridW + gx
                val pixel = bitmap.getPixel(px, py)

                pixels[index] = pixel
                mask[index] = isDifferentFromFelt(pixel)
            }
        }

        // Удаляем мелкий шум.
        val cleanMask = BooleanArray(mask.size)

        for (gy in 1 until gridH - 1) {
            for (gx in 1 until gridW - 1) {
                var neighbors = 0

                for (dy in -1..1) {
                    for (dx in -1..1) {
                        if (mask[(gy + dy) * gridW + gx + dx]) {
                            neighbors++
                        }
                    }
                }

                cleanMask[gy * gridW + gx] = neighbors >= 4
            }
        }

        val visited = BooleanArray(cleanMask.size)
        val balls = mutableListOf<Ball>()

        val minRadius = (min(table.width(), table.height()) * 0.015f)
            .coerceAtLeast(5f)

        val maxRadius = (min(table.width(), table.height()) * 0.055f)
            .coerceAtLeast(26f)

        val queue = IntArray(cleanMask.size)

        for (gy in 1 until gridH - 1) {
            for (gx in 1 until gridW - 1) {

                val startIndex = gy * gridW + gx

                if (visited[startIndex] || !cleanMask[startIndex]) {
                    continue
                }

                var head = 0
                var tail = 0

                queue[tail++] = startIndex
                visited[startIndex] = true

                var count = 0
                var sumX = 0f
                var sumY = 0f

                var minGx = gx
                var maxGx = gx
                var minGy = gy
                var maxGy = gy

                var whitePixels = 0
                var totalBrightness = 0f

                while (head < tail) {
                    val current = queue[head++]

                    val cx = current % gridW
                    val cy = current / gridW

                    val pixel = pixels[current]

                    val r = Color.red(pixel) / 255f
                    val g = Color.green(pixel) / 255f
                    val b = Color.blue(pixel) / 255f

                    val maxC = max(r, max(g, b))
                    val minC = min(r, min(g, b))

                    val saturation = if (maxC > 0f) {
                        (maxC - minC) / maxC
                    } else {
                        0f
                    }

                    val luminance = (r + g + b) / 3f

                    count++
                    sumX += cx
                    sumY += cy
                    totalBrightness += luminance

                    if (luminance > 0.72f && saturation < 0.30f) {
                        whitePixels++
                    }

                    minGx = min(minGx, cx)
                    maxGx = max(maxGx, cx)
                    minGy = min(minGy, cy)
                    maxGy = max(maxGy, cy)

                    for (dy in -1..1) {
                        for (dx in -1..1) {
                            val nx = cx + dx
                            val ny = cy + dy

                            if (
                                nx !in 0 until gridW ||
                                ny !in 0 until gridH
                            ) {
                                continue
                            }

                            val neighborIndex = ny * gridW + nx

                            if (
                                !visited[neighborIndex] &&
                                cleanMask[neighborIndex]
                            ) {
                                visited[neighborIndex] = true
                                queue[tail++] = neighborIndex
                            }
                        }
                    }
                }

                val blobW = (maxGx - minGx + 1) * step.toFloat()
                val blobH = (maxGy - minGy + 1) * step.toFloat()

                val radius = (blobW + blobH) * 0.25f

                val aspect = if (blobH > 0f) {
                    blobW / blobH
                } else {
                    0f
                }

                val area = count * step * step.toFloat()
                val boxArea = (blobW * blobH).coerceAtLeast(1f)
                val fillRatio = area / boxArea

                if (
                    radius in minRadius..maxRadius &&
                    aspect in 0.65f..1.45f &&
                    fillRatio in 0.42f..0.96f &&
                    count >= 4
                ) {
                    val centerX = startX + (sumX / count) * step
                    val centerY = startY + (sumY / count) * step

                    balls.add(
                        Ball(
                            x = centerX,
                            y = centerY,
                            radius = radius,
                            isWhiteCue = whitePixels.toFloat() / count > 0.35f,
                            brightness = totalBrightness / count * 255f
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

            var current = balls[i]
            used[i] = true

            for (j in i + 1 until balls.size) {
                if (used[j]) continue

                val other = balls[j]

                val dx = current.x - other.x
                val dy = current.y - other.y
                val distance = sqrt(dx * dx + dy * dy)

                if (distance < (current.radius + other.radius) * 0.72f) {
                    used[j] = true

                    current = Ball(
                        x = (current.x + other.x) * 0.5f,
                        y = (current.y + other.y) * 0.5f,
                        radius = max(current.radius, other.radius),
                        isWhiteCue = current.isWhiteCue || other.isWhiteCue,
                        brightness = max(current.brightness, other.brightness)
                    )
                }
            }

            merged.add(current)
        }

        return merged
    }
}
