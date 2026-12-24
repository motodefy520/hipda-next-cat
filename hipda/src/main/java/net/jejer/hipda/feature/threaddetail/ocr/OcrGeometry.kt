package net.jejer.hipda.feature.threaddetail.ocr

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** 2D point used by the pure-Kotlin DB text-detection post-processor. */
internal data class OcrPoint(val x: Float, val y: Float)

/** Connected component extracted from the binarized DB probability map. */
internal data class OcrComponent(
    val minX: Int,
    val minY: Int,
    val maxX: Int,
    val maxY: Int,
    val area: Int,
    val boundary: List<OcrPoint>,
)

/**
 * 4-connected component labelling on a binary mask.
 * Uses an explicit IntArray queue to stay stack-safe on large probability maps.
 */
internal fun labelBinaryMask(mask: ByteArray, width: Int, height: Int): List<OcrComponent> {
    val visited = BooleanArray(width * height)
    val queue = IntArray(width * height)
    val components = ArrayList<OcrComponent>(64)

    for (y in 0 until height) {
        val row = y * width
        for (x in 0 until width) {
            val start = row + x
            if (mask[start] == 0.toByte() || visited[start]) continue
            var head = 0
            var tail = 0
            queue[tail++] = start
            visited[start] = true
            var minX = x
            var maxX = x
            var minY = y
            var maxY = y
            var area = 0
            val boundary = ArrayList<OcrPoint>(64)

            while (head < tail) {
                val idx = queue[head++]
                val cx = idx % width
                val cy = idx / width
                area++
                if (cx < minX) minX = cx
                if (cx > maxX) maxX = cx
                if (cy < minY) minY = cy
                if (cy > maxY) maxY = cy

                val leftEmpty = cx == 0 || mask[idx - 1] == 0.toByte()
                val rightEmpty = cx == width - 1 || mask[idx + 1] == 0.toByte()
                val topEmpty = cy == 0 || mask[idx - width] == 0.toByte()
                val bottomEmpty = cy == height - 1 || mask[idx + width] == 0.toByte()
                if (leftEmpty || rightEmpty || topEmpty || bottomEmpty) {
                    boundary.add(OcrPoint(cx.toFloat(), cy.toFloat()))
                }
                if (!leftEmpty && !visited[idx - 1]) {
                    visited[idx - 1] = true
                    queue[tail++] = idx - 1
                }
                if (!rightEmpty && !visited[idx + 1]) {
                    visited[idx + 1] = true
                    queue[tail++] = idx + 1
                }
                if (!topEmpty && !visited[idx - width]) {
                    visited[idx - width] = true
                    queue[tail++] = idx - width
                }
                if (!bottomEmpty && !visited[idx + width]) {
                    visited[idx + width] = true
                    queue[tail++] = idx + width
                }
            }
            components.add(OcrComponent(minX, minY, maxX, maxY, area, boundary))
        }
    }
    return components
}

/** Andrew monotone chain convex hull; returns points in counter-clockwise order. */
internal fun convexHull(points: List<OcrPoint>): List<OcrPoint> {
    if (points.size <= 3) return points
    val sorted = points.sortedWith(compareBy<OcrPoint> { it.x }.thenBy { it.y })
    val lower = ArrayList<OcrPoint>(sorted.size)
    for (p in sorted) {
        while (lower.size >= 2 && cross(lower[lower.size - 2], lower.last(), p) <= 0f) lower.removeAt(lower.size - 1)
        lower.add(p)
    }
    val upper = ArrayList<OcrPoint>(sorted.size)
    for (p in sorted.asReversed()) {
        while (upper.size >= 2 && cross(upper[upper.size - 2], upper.last(), p) <= 0f) upper.removeAt(upper.size - 1)
        upper.add(p)
    }
    lower.removeAt(lower.size - 1)
    upper.removeAt(upper.size - 1)
    lower.addAll(upper)
    return lower
}

private fun cross(o: OcrPoint, a: OcrPoint, b: OcrPoint): Float =
    (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x)

/** Minimum-area enclosing rectangle of a convex polygon via rotating calipers. */
internal fun minimumAreaRect(hull: List<OcrPoint>): List<OcrPoint>? {
    if (hull.size < 3) return null
    var bestArea = Float.MAX_VALUE
    var bestShortSide = Float.MAX_VALUE
    var bestQuad: List<OcrPoint>? = null

    for (i in hull.indices) {
        val a = hull[i]
        val b = hull[(i + 1) % hull.size]
        val dx = b.x - a.x
        val dy = b.y - a.y
        val len = kotlin.math.sqrt(dx * dx + dy * dy)
        if (len < 1e-4f) continue
        val ux = dx / len
        val uy = dy / len
        val vx = -uy
        val vy = ux
        var minU = Float.MAX_VALUE
        var maxU = -Float.MAX_VALUE
        var minV = Float.MAX_VALUE
        var maxV = -Float.MAX_VALUE
        for (p in hull) {
            val u = (p.x - a.x) * ux + (p.y - a.y) * uy
            val v = (p.x - a.x) * vx + (p.y - a.y) * vy
            if (u < minU) minU = u
            if (u > maxU) maxU = u
            if (v < minV) minV = v
            if (v > maxV) maxV = v
        }
        val w = maxU - minU
        val h = maxV - minV
        val area = w * h
        if (area < bestArea) {
            bestArea = area
            bestShortSide = min(w, h)
            bestQuad = listOf(
                OcrPoint(a.x + minU * ux + minV * vx, a.y + minU * uy + minV * vy),
                OcrPoint(a.x + maxU * ux + minV * vx, a.y + maxU * uy + minV * vy),
                OcrPoint(a.x + maxU * ux + maxV * vx, a.y + maxU * uy + maxV * vy),
                OcrPoint(a.x + minU * ux + maxV * vx, a.y + minU * uy + maxV * vy),
            )
        }
    }
    return bestQuad?.takeIf { bestShortSide >= 0f }
}

internal fun polygonArea(points: List<OcrPoint>): Float {
    var sum = 0f
    for (i in points.indices) {
        val a = points[i]
        val b = points[(i + 1) % points.size]
        sum += a.x * b.y - b.x * a.y
    }
    return abs(sum) * 0.5f
}

internal fun polygonPerimeter(points: List<OcrPoint>): Float {
    var sum = 0f
    for (i in points.indices) {
        val a = points[i]
        val b = points[(i + 1) % points.size]
        sum += kotlin.math.sqrt((a.x - b.x) * (a.x - b.x) + (a.y - b.y) * (a.y - b.y))
    }
    return sum
}

/** Point-in-convex-polygon test for CCW or CW quads (all cross products share sign). */
internal fun pointInConvexQuad(px: Float, py: Float, quad: List<OcrPoint>): Boolean {
    var positive = false
    var negative = false
    for (i in quad.indices) {
        val a = quad[i]
        val b = quad[(i + 1) % quad.size]
        val c = (b.x - a.x) * (py - a.y) - (b.y - a.y) * (px - a.x)
        if (c > 0f) positive = true
        if (c < 0f) negative = true
        if (positive && negative) return false
    }
    return true
}

/**
 * Expand a convex quad outward by [distance] along every edge normal (DB unclip approximation).
 * Falls back to centroid scaling if offset lines are degenerate.
 */
internal fun unclipQuad(quad: List<OcrPoint>, distance: Float): List<OcrPoint> {
    if (quad.size < 3 || distance <= 0f) return quad
    val expanded = ArrayList<OcrPoint>(quad.size)
    // Shoelace sign: >0 means CCW in screen coordinates (y down), so outward is right-hand normal.
    var shoelace = 0f
    for (i in quad.indices) {
        val a = quad[i]
        val b = quad[(i + 1) % quad.size]
        shoelace += a.x * b.y - b.x * a.y
    }
    val sign = if (shoelace >= 0f) 1f else -1f
    for (i in quad.indices) {
        val prev = quad[(i - 1 + quad.size) % quad.size]
        val curr = quad[i]
        val next = quad[(i + 1) % quad.size]
        val e1 = OcrPoint(curr.x - prev.x, curr.y - prev.y)
        val e2 = OcrPoint(next.x - curr.x, next.y - curr.y)
        val l1 = kotlin.math.sqrt(e1.x * e1.x + e1.y * e1.y)
        val l2 = kotlin.math.sqrt(e2.x * e2.x + e2.y * e2.y)
        if (l1 < 1e-4f || l2 < 1e-4f) return scaleQuadFromCentroid(quad, 1.4f)
        val n1 = OcrPoint(sign * e1.y / l1 * distance, sign * -e1.x / l1 * distance)
        val n2 = OcrPoint(sign * e2.y / l2 * distance, sign * -e2.x / l2 * distance)
        val p1 = OcrPoint(prev.x + n1.x, prev.y + n1.y)
        val p2 = OcrPoint(curr.x + n1.x, curr.y + n1.y)
        val p3 = OcrPoint(curr.x + n2.x, curr.y + n2.y)
        val p4 = OcrPoint(next.x + n2.x, next.y + n2.y)
        val intersected = intersectLines(p1, p2, p3, p4)
        expanded.add(intersected ?: OcrPoint(curr.x + (n1.x + n2.x) * 0.5f, curr.y + (n1.y + n2.y) * 0.5f))
    }
    return expanded
}

private fun intersectLines(a1: OcrPoint, a2: OcrPoint, b1: OcrPoint, b2: OcrPoint): OcrPoint? {
    val denom = (a2.x - a1.x) * (b2.y - b1.y) - (a2.y - a1.y) * (b2.x - b1.x)
    if (abs(denom) < 1e-5f) return null
    val t = ((b1.x - a1.x) * (b2.y - b1.y) - (b1.y - a1.y) * (b2.x - b1.x)) / denom
    return OcrPoint(a1.x + t * (a2.x - a1.x), a1.y + t * (a2.y - a1.y))
}

private fun scaleQuadFromCentroid(quad: List<OcrPoint>, factor: Float): List<OcrPoint> {
    val cx = quad.map { it.x }.average().toFloat()
    val cy = quad.map { it.y }.average().toFloat()
    return quad.map { OcrPoint(cx + (it.x - cx) * factor, cy + (it.y - cy) * factor) }
}

internal fun quadBoundingBox(quad: List<OcrPoint>): FloatArray =
    floatArrayOf(
        quad.minOf { it.x }, quad.minOf { it.y },
        quad.maxOf { it.x }, quad.maxOf { it.y },
    )

/** Groups detected boxes into visual lines (top-to-bottom, left-to-right). */
internal fun sortBoxesInReadingOrder(boxes: List<OcrBox>): List<OcrBox> {
    if (boxes.size <= 1) return boxes
    val sorted = boxes.sortedBy { (it.quad.minOf { p -> p.y } + it.quad.maxOf { p -> p.y }) * 0.5f }
    val lines = ArrayList<MutableList<OcrBox>>()
    for (box in sorted) {
        val cy = (box.quad.minOf { p -> p.y } + box.quad.maxOf { p -> p.y }) * 0.5f
        val h = box.quad.maxOf { p -> p.y } - box.quad.minOf { p -> p.y }
        val line = lines.lastOrNull()
        val lineAvgY = line?.map { (it.quad.minOf { p -> p.y } + it.quad.maxOf { p -> p.y }) * 0.5f }?.average()
        val lineH = line?.maxOf { (it.quad.maxOf { p -> p.y } - it.quad.minOf { p -> p.y }) } ?: h
        if (line != null && lineAvgY != null && abs(cy - lineAvgY) < 0.55f * max(h, lineH)) {
            line.add(box)
        } else {
            lines.add(mutableListOf(box))
        }
    }
    return lines.flatMap { it.sortedBy { b -> b.quad.minOf { p -> p.x } } }
}

internal data class OcrBox(
    val quad: List<OcrPoint>,
    val score: Float,
)

/**
 * Padding around a detected box in the crop step.
 * Must be based on the SHORT side: long, thin English lines have a huge width, so
 * deriving padding from max(width, height) would inflate line height several times
 * and squash the recognition input horizontally.
 */
internal fun computeCropPadding(boxWidth: Float, boxHeight: Float): Float =
    max(2f, 0.03f * min(boxWidth, boxHeight))

internal data class OcrRecResize(
    val width: Int,
    val height: Int,
    val inputWidth: Int,
    val yOffset: Int,
)

/**
 * Geometry for CRNN recognition input (height 48, dynamic width, right-padded with blank).
 * Preserves the crop aspect ratio: when a line is wider than [MAX_REC_WIDTH], scale height
 * down proportionally and center-pad vertically instead of squashing the text horizontally.
 */
internal fun computeOcrRecResize(cropWidth: Int, cropHeight: Int): OcrRecResize {
    val targetH = 48
    val maxW = 2048
    val minInputW = 320
    if (cropWidth <= 0 || cropHeight <= 0) return OcrRecResize(1, targetH, minInputW, 0)
    val desiredW = targetH * (cropWidth.toFloat() / cropHeight.toFloat())
    val width = min(maxW, max(1, kotlin.math.ceil(desiredW).toInt()))
    val height = if (desiredW > maxW) {
        max(8, min(targetH, (targetH * maxW / desiredW).roundToInt()))
    } else {
        targetH
    }
    val inputW = max(minInputW, width)
    return OcrRecResize(width, height, inputW, (targetH - height) / 2)
}
