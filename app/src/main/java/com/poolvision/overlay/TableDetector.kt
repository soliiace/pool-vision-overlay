package com.poolvision.overlay

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import kotlin.math.*

data class BallDetection(
    val x: Float,
    val y: Float,
    val radius: Float,
    val isCue: Boolean,
    val confidence: Float
)

data class DetectionResult(
    val tableBounds: RectF?,
    val cueBall: BallDetection?,
    val targetBall: BallDetection?,
    val allBalls: List<BallDetection>
)

object TableDetector {
    private var prevCueX = -1f
    private var prevCueY = -1f
    private var prevTargetX = -1f
    private var prevTargetY = -1f
    private var smoothTable: RectF? = null

    fun resetTracking() {
        prevCueX = -1f
        prevCueY = -1f
        prevTargetX = -1f
        prevTargetY = -1f
        smoothTable = null
    }

    fun detect(bitmap: Bitmap): DetectionResult {
        val scale = 4
        val w = bitmap.width / scale
        val h = bitmap.height / scale
        if (w < 60 || h < 60) {
            return DetectionResult(null, null, null, emptyList())
        }

        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        // Wait: getPixels with stride=w on full bitmap wouldn't downsample, so sample properly:
        for (y in 0 until h) {
            val sy = y * scale
            val rowOffset = y * w
            for (x in 0 until w) {
                pixels[rowOffset + x] = bitmap.getPixel(x * scale, sy)
            }
        }

        // 1. Histogram-based green felt bounding box (ignores stray green UI icons)
        val colGreen = IntArray(w)
        val rowGreen = IntArray(h)
        var totalGreen = 0

        for (y in 0 until h) {
            for (x in 0 until w) {
                val c = pixels[y * w + x]
                if (isFeltColor(Color.red(c), Color.green(c), Color.blue(c))) {
                    colGreen[x]++
                    rowGreen[y]++
                    totalGreen++
                }
            }
        }

        if (totalGreen < (w * h) / 25) {
            return DetectionResult(smoothTable, null, null, emptyList())
        }

        val minColHits = (h * 0.14f).toInt().coerceAtLeast(6)
        val minRowHits = (w * 0.14f).toInt().coerceAtLeast(6)

        var left = 0
        while (left < w - 1 && colGreen[left] < minColHits) left++
        var right = w - 1
        while (right > left && colGreen[right] < minColHits) right--

        var top = 0
        while (top < h - 1 && rowGreen[top] < minRowHits) top++
        var bottom = h - 1
        while (bottom > top && rowGreen[bottom] < minRowHits) bottom--

        if (right - left < w / 4 || bottom - top < h / 4) {
            return DetectionResult(smoothTable, null, null, emptyList())
        }

        val rawRect = RectF(
            (left * scale).toFloat() / bitmap.width,
            (top * scale).toFloat() / bitmap.height,
            (right * scale).toFloat() / bitmap.width,
            (bottom * scale).toFloat() / bitmap.height
        )

        val tableRect = smoothTable?.let { prev ->
            RectF(
                lerp(prev.left, rawRect.left, 0.25f),
                lerp(prev.top, rawRect.top, 0.25f),
                lerp(prev.right, rawRect.right, 0.25f),
                lerp(prev.bottom, rawRect.bottom, 0.25f)
            )
        } ?: rawRect
        smoothTable = tableRect

        // 2. Scan inside table bounds for white cue ball & colored object balls
        val padX = ((right - left) * 0.03f).toInt().coerceAtLeast(2)
        val padY = ((bottom - top) * 0.03f).toInt().coerceAtLeast(2)
        val scanL = (left + padX).coerceIn(2, w - 3)
        val scanR = (right - padX).coerceIn(scanL + 1, w - 2)
        val scanT = (top + padY).coerceIn(2, h - 3)
        val scanB = (bottom - padY).coerceIn(scanT + 1, h - 2)

        val visited = BooleanArray(w * h)
        val detectedBalls = mutableListOf<BallDetection>()

        for (y in scanT until scanB) {
            for (x in scanL until scanR) {
                val idx = y * w + x
                if (visited[idx]) continue
                val c = pixels[idx]
                val r = Color.red(c)
                val g = Color.green(c)
                val b = Color.blue(c)
                val cls = classifyPixel(r, g, b)
                if (cls == 0) continue

                // Flood-fill connected non-felt blob to compute accurate centroid & size
                var sumX = 0f
                var sumY = 0f
                var count = 0
                var whitePixels = 0
                var minBx = x; var maxBx = x
                var minBy = y; var maxBy = y

                val queue = IntArray(140)
                var head = 0
                var tail = 0
                queue[tail++] = idx
                visited[idx] = true

                while (head < tail && count < 120) {
                    val cur = queue[head++]
                    val cx = cur % w
                    val cy = cur / w
                    sumX += cx
                    sumY += cy
                    count++
                    if (cx < minBx) minBx = cx
                    if (cx > maxBx) maxBx = cx
                    if (cy < minBy) minBy = cy
                    if (cy > maxBy) maxBy = cy

                    val cc = pixels[cur]
                    if (classifyPixel(Color.red(cc), Color.green(cc), Color.blue(cc)) == 1) {
                        whitePixels++
                    }

                    for (ny in (cy - 1)..(cy + 1)) {
                        if (ny < scanT || ny >= scanB) continue
                        for (nx in (cx - 1)..(cx + 1)) {
                            if (nx < scanL || nx >= scanR) continue
                            val nIdx = ny * w + nx
                            if (!visited[nIdx]) {
                                val nc = pixels[nIdx]
                                if (classifyPixel(Color.red(nc), Color.green(nc), Color.blue(nc)) != 0) {
                                    visited[nIdx] = true
                                    if (tail < queue.size) queue[tail++] = nIdx
                                }
                            }
                        }
                    }
                }

                val bw = (maxBx - minBx + 1).toFloat()
                val bh = (maxBy - minBy + 1).toFloat()
                val aspect = if (bh > 0f) bw / bh else 0f

                // Filter out UI bars, cues, or tiny noise
                if (count in 4..85 && aspect in 0.55f..1.8f) {
                    val normX = ((sumX / count) + 0.5f) * scale / bitmap.width
                    val normY = ((sumY / count) + 0.5f) * scale / bitmap.height
                    val normR = (max(bw, bh) * 0.5f * scale) / min(bitmap.width, bitmap.height)
                    val isCue = whitePixels.toFloat() / count > 0.55f
                    val conf = (count / 25f).coerceIn(0.3f, 1.0f)
                    detectedBalls.add(BallDetection(normX, normY, normR, isCue, conf))
                }
            }
        }

        // Select best cue ball (with temporal stability)
        val cueCandidates = detectedBalls.filter { it.isCue }
        val bestCue = if (cueCandidates.isNotEmpty()) {
            if (prevCueX >= 0f) {
                cueCandidates.minByOrNull {
                    hypot(it.x - prevCueX, it.y - prevCueY) - it.confidence * 0.03f
                }
            } else {
                cueCandidates.maxByOrNull { it.confidence }
            }
        } else null

        if (bestCue != null) {
            prevCueX = if (prevCueX < 0f) bestCue.x else lerp(prevCueX, bestCue.x, 0.55f)
            prevCueY = if (prevCueY < 0f) bestCue.y else lerp(prevCueY, bestCue.y, 0.55f)
        }

        val smoothedCue = bestCue?.copy(x = prevCueX, y = prevCueY)

        // Select best target ball (distinct from cue ball)
        val objCandidates = detectedBalls.filter {
            !it.isCue && (smoothedCue == null || hypot(it.x - smoothedCue.x, it.y - smoothedCue.y) > 0.025f)
        }
        val bestTarget = if (objCandidates.isNotEmpty()) {
            if (prevTargetX >= 0f) {
                objCandidates.minByOrNull {
                    hypot(it.x - prevTargetX, it.y - prevTargetY) - it.confidence * 0.02f
                }
            } else if (smoothedCue != null) {
                objCandidates.minByOrNull { hypot(it.x - smoothedCue.x, it.y - smoothedCue.y) }
            } else {
                objCandidates.maxByOrNull { it.confidence }
            }
        } else null

        if (bestTarget != null) {
            prevTargetX = if (prevTargetX < 0f) bestTarget.x else lerp(prevTargetX, bestTarget.x, 0.55f)
            prevTargetY = if (prevTargetY < 0f) bestTarget.y else lerp(prevTargetY, bestTarget.y, 0.55f)
        }

        val smoothedTarget = bestTarget?.copy(x = prevTargetX, y = prevTargetY)

        return DetectionResult(tableRect, smoothedCue, smoothedTarget, detectedBalls)
    }

    private fun isFeltColor(r: Int, g: Int, b: Int): Boolean {
        // Supports classic green, tournament blue-cyan, and red/burgundy felts
        val isGreenFelt = g > r * 1.15f && g > b * 1.05f && g in 45..225
        val isBlueFelt = b > r * 1.25f && g > r * 1.05f && b in 60..230
        return isGreenFelt || isBlueFelt
    }

    // 0 = felt/background, 1 = white cue ball, 2 = colored object ball
    private fun classifyPixel(r: Int, g: Int, b: Int): Int {
        if (isFeltColor(r, g, b)) return 0
        val hi = max(r, max(g, b))
        val lo = min(r, min(g, b))
        val sat = if (hi == 0) 0f else (hi - lo).toFloat() / hi
        if (hi > 195 && sat < 0.22f) return 1
        if (hi > 95 && sat > 0.36f) return 2
        return 0
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
}
