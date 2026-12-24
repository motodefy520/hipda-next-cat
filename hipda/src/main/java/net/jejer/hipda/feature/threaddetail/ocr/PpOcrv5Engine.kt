package net.jejer.hipda.feature.threaddetail.ocr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.Closeable
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

internal data class OcrRecognitionResult(
    val text: String,
    val lineCount: Int,
    val averageConfidence: Float,
)

/**
 * Pure on-device PP-OCRv5 mobile pipeline powered by the ONNX Runtime engine bundled in the APK.
 * Detection (DBNet) + recognition (CRNN/CTC) run entirely locally; no image bytes leave the device.
 */
internal class PpOcrv5Engine(modelDir: File) : Closeable {

    private val env = OrtEnvironment.getEnvironment()
    private val options = OrtSession.SessionOptions().apply {
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        setIntraOpNumThreads(2)
        setInterOpNumThreads(1)
    }
    private val detSession: OrtSession = env.createSession(File(modelDir, PpOcrv5ModelSpec.DET.fileName).absolutePath, options)
    private val recSession: OrtSession = env.createSession(File(modelDir, PpOcrv5ModelSpec.REC.fileName).absolutePath, options)
    private val characters: List<String> = loadCharacters(File(modelDir, PpOcrv5ModelSpec.DICT.fileName))

    fun recognize(source: Bitmap): OcrRecognitionResult {
        val srcW = source.width
        val srcH = source.height
        if (srcW < 16 || srcH < 16) return OcrRecognitionResult("", 0, 0f)

        // 1) Detection resize: longest side 960, rounded to a multiple of 32 (official resize_long).
        val ratio = 960f / max(srcW, srcH).toFloat()
        var detW = max(32, (srcW * ratio / 32f).roundToInt() * 32)
        var detH = max(32, (srcH * ratio / 32f).roundToInt() * 32)
        if (detW.toLong() * detH > 960L * 960L) {
            val shrink = kotlin.math.sqrt(960f * 960f / (detW.toFloat() * detH))
            detW = max(32, (detW * shrink / 32f).roundToInt() * 32)
            detH = max(32, (detH * shrink / 32f).roundToInt() * 32)
        }
        val scaled = if (detW == srcW && detH == srcH) source else Bitmap.createScaledBitmap(source, detW, detH, true)
        val pixels = IntArray(detW * detH)
        try {
            scaled.getPixels(pixels, 0, detW, 0, 0, detW, detH)
            val detInput = FloatArray(3 * detH * detW)
            val plane = detH * detW
            for (y in 0 until detH) {
                val row = y * detW
                for (x in 0 until detW) {
                    val argb = pixels[row + x]
                    val idx = row + x
                    detInput[idx] = (((argb shr 16) and 0xFF) / 255f - 0.485f) / 0.229f
                    detInput[plane + idx] = (((argb shr 8) and 0xFF) / 255f - 0.456f) / 0.224f
                    detInput[plane * 2 + idx] = ((argb and 0xFF) / 255f - 0.406f) / 0.225f
                }
            }
            val prob = OnnxTensor.createTensor(env, FloatBuffer.wrap(detInput), longArrayOf(1, 3, detH.toLong(), detW.toLong())).use { tensor ->
                detSession.run(mapOf("x" to tensor)).use { result ->
                    val out = result[0] as OnnxTensor
                    val buffer = out.floatBuffer
                    val flat = FloatArray(buffer.remaining())
                    buffer.get(flat)
                    flat
                }
            }
            if (prob.size != detW * detH) return OcrRecognitionResult("", 0, 0f)

            val boxes = detectBoxes(prob, detW, detH, srcW, srcH)
            if (boxes.isEmpty()) return OcrRecognitionResult("", 0, 0f)

            val lines = ArrayList<String>(boxes.size)
            var confidenceSum = 0f
            var recognized = 0
            for (box in boxes) {
                val crop = cropBox(source, box.quad, srcW, srcH) ?: continue
                try {
                    val (text, conf) = recognizeCrop(crop)
                    if (text.isNotBlank()) {
                        lines.add(text)
                        confidenceSum += conf
                        recognized++
                    }
                } finally {
                    if (crop != source) crop.recycle()
                }
            }
            return OcrRecognitionResult(lines.joinToString("\n"), recognized, if (recognized > 0) confidenceSum / recognized else 0f)
        } finally {
            if (scaled != source) scaled.recycle()
        }
    }

    /** DBNet post-processing: binarize → connected components → minAreaRect → score → unclip. */
    private fun detectBoxes(
        prob: FloatArray,
        detW: Int,
        detH: Int,
        srcW: Int,
        srcH: Int,
    ): List<OcrBox> {
        val mask = ByteArray(detW * detH)
        for (i in prob.indices) mask[i] = if (prob[i] > 0.3f) 1 else 0
        val candidates = ArrayList<OcrBox>(64)
        for (component in labelBinaryMask(mask, detW, detH)) {
            if (component.area < 12) continue
            val hull = convexHull(component.boundary)
            val rect = minimumAreaRect(hull) ?: continue
            val shortSide = min(
                kotlin.math.sqrt((rect[1].x - rect[0].x) * (rect[1].x - rect[0].x) + (rect[1].y - rect[0].y) * (rect[1].y - rect[0].y)),
                kotlin.math.sqrt((rect[2].x - rect[1].x) * (rect[2].x - rect[1].x) + (rect[2].y - rect[1].y) * (rect[2].y - rect[1].y)),
            )
            if (shortSide < 3f) continue
            val score = boxScoreFast(prob, detW, detH, rect)
            if (score < 0.6f) continue
            val area = polygonArea(rect)
            val perimeter = polygonPerimeter(rect)
            if (perimeter <= 0f) continue
            val distance = area * 1.5f / perimeter
            val expanded = minimumAreaRect(unclipQuad(rect, distance)) ?: unclipQuad(rect, distance)
            val clamped = expanded.map { p ->
                OcrPoint(
                    (p.x.coerceIn(0f, detW.toFloat()) * srcW / detW).coerceIn(0f, srcW.toFloat()),
                    (p.y.coerceIn(0f, detH.toFloat()) * srcH / detH).coerceIn(0f, srcH.toFloat()),
                )
            }
            candidates.add(OcrBox(clamped, score))
        }
        return sortBoxesInReadingOrder(candidates.sortedByDescending { it.score }.take(1000))
    }

    private fun boxScoreFast(prob: FloatArray, width: Int, height: Int, quad: List<OcrPoint>): Float {
        val bb = quadBoundingBox(quad)
        val minX = max(0, bb[0].toInt())
        val maxX = min(width - 1, ceil(bb[2].toInt().toFloat()).toInt())
        val minY = max(0, bb[1].toInt())
        val maxY = min(height - 1, ceil(bb[3].toInt().toFloat()).toInt())
        if (minX > maxX || minY > maxY) return 0f
        var sum = 0f
        var count = 0
        for (y in minY..maxY) {
            for (x in minX..maxX) {
                if (pointInConvexQuad(x + 0.5f, y + 0.5f, quad)) {
                    sum += prob[y * width + x]
                    count++
                }
            }
        }
        return if (count > 0) sum / count else 0f
    }

    /** Crop the quad bounding box from the original bitmap and deskew obvious rotation. */
    private fun cropBox(source: Bitmap, quad: List<OcrPoint>, srcW: Int, srcH: Int): Bitmap? {
        val bb = quadBoundingBox(quad)
        val pad = computeCropPadding(bb[2] - bb[0], bb[3] - bb[1])
        val left = max(0f, bb[0] - pad).toInt()
        val top = max(0f, bb[1] - pad).toInt()
        val right = min(srcW.toFloat(), bb[2] + pad).toInt()
        val bottom = min(srcH.toFloat(), bb[3] + pad).toInt()
        val w = right - left
        val h = bottom - top
        if (w < 8 || h < 8) return null
        var crop = Bitmap.createBitmap(source, left, top, w, h)

        // Estimate tilt from the longest quad edge; deskew when clearly rotated.
        var longestAngle = 0f
        var longestLen = 0f
        for (i in quad.indices) {
            val a = quad[i]
            val b = quad[(i + 1) % quad.size]
            val len = kotlin.math.sqrt((b.x - a.x) * (b.x - a.x) + (b.y - a.y) * (b.y - a.y))
            if (len > longestLen) {
                longestLen = len
                longestAngle = kotlin.math.atan2((b.y - a.y).toDouble(), (b.x - a.x).toDouble()).toFloat() * 180f / Math.PI.toFloat()
            }
        }
        val normalizedAngle = when {
            longestAngle > 45f -> longestAngle - 90f
            longestAngle < -45f -> longestAngle + 90f
            else -> longestAngle
        }
        if (abs(normalizedAngle) > 6f && abs(normalizedAngle) < 40f) {
            val radians = Math.toRadians(normalizedAngle.toDouble()).toFloat()
            val rotW = abs(w * cos(radians)) + abs(h * sin(radians))
            val rotH = abs(w * sin(radians)) + abs(h * cos(radians))
            val rotated = Bitmap.createBitmap(ceil(rotW).toInt().coerceAtLeast(8), ceil(rotH).toInt().coerceAtLeast(8), Bitmap.Config.ARGB_8888)
            val canvas = Canvas(rotated)
            canvas.drawColor(0xFF000000.toInt())
            val matrix = Matrix().apply {
                postTranslate(-w / 2f, -h / 2f)
                postRotate(-normalizedAngle)
                postTranslate(rotW / 2f, rotH / 2f)
            }
            canvas.drawBitmap(crop, matrix, Paint(Paint.ANTI_ALIAS_FLAG))
            crop.recycle()
            crop = rotated
        }
        return crop
    }

    /** CRNN + CTC greedy decode for one text line. */
    private fun recognizeCrop(crop: Bitmap): Pair<String, Float> {
        val targetH = 48
        val geom = computeOcrRecResize(crop.width, crop.height)
        val resized = Bitmap.createScaledBitmap(crop, geom.width, geom.height, true)
        val pixels = IntArray(geom.width * geom.height)
        try {
            resized.getPixels(pixels, 0, geom.width, 0, 0, geom.width, geom.height)
            // Blank padding (-1 after /127.5 - 1) on the right and, for very wide lines, top/bottom.
            val input = FloatArray(3 * targetH * geom.inputWidth) { -1f }
            val plane = targetH * geom.inputWidth
            for (y in 0 until geom.height) {
                val row = y * geom.width
                val outRow = (geom.yOffset + y) * geom.inputWidth
                for (x in 0 until geom.width) {
                    val argb = pixels[row + x]
                    val idx = outRow + x
                    input[idx] = ((argb shr 16) and 0xFF) / 127.5f - 1f
                    input[plane + idx] = ((argb shr 8) and 0xFF) / 127.5f - 1f
                    input[plane * 2 + idx] = (argb and 0xFF) / 127.5f - 1f
                }
            }
            val output = OnnxTensor.createTensor(env, FloatBuffer.wrap(input), longArrayOf(1, 3, targetH.toLong(), geom.inputWidth.toLong())).use { tensor ->
                recSession.run(mapOf("x" to tensor)).use { result ->
                    val out = result[0] as OnnxTensor
                    val buffer = out.floatBuffer
                    val flat = FloatArray(buffer.remaining())
                    buffer.get(flat)
                    flat
                }
            }
            val classes = characters.size
            if (classes <= 1 || output.isEmpty() || output.size % classes != 0) return "" to 0f
            val steps = output.size / classes
            val sb = StringBuilder()
            var previous = -1
            var confidenceSum = 0f
            var count = 0
            for (t in 0 until steps) {
                val base = t * classes
                var bestIdx = 0
                var bestVal = output[base]
                for (c in 1 until classes) {
                    val v = output[base + c]
                    if (v > bestVal) {
                        bestVal = v
                        bestIdx = c
                    }
                }
                if (bestIdx != 0 && bestIdx != previous) {
                    val ch = characters.getOrNull(bestIdx).orEmpty()
                    if (ch.isNotEmpty() && ch != "\u3000") sb.append(ch)
                    confidenceSum += bestVal
                    count++
                }
                previous = bestIdx
            }
            return sb.toString().trim() to if (count > 0) confidenceSum / count else 0f
        } finally {
            resized.recycle()
        }
    }

    override fun close() {
        detSession.close()
        recSession.close()
    }

    companion object {
        private fun loadCharacters(dictFile: File): List<String> {
            val lines = dictFile.readLines(Charsets.UTF_8)
            // ModelScope bundle line 0 is U+3000 and line 1 is blank (the CTC blank slot).
            // Restore the official PP-OCRv5 character table: index 0 = blank, index 1 = U+3000.
            return if (lines.size == 18385 && lines[0] == "\u3000" && lines[1].isEmpty()) {
                ArrayList<String>(18385).apply {
                    add("")
                    add(lines[0])
                    addAll(lines.subList(2, lines.size))
                }
            } else {
                ArrayList<String>(lines.size + 1).apply {
                    add("")
                    addAll(lines)
                }
            }
        }
    }
}
