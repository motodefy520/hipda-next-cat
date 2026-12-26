package net.jejer.hipda.feature.threaddetail.ocr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OcrImageCompressionTest {

    @Test
    fun toJpegBytes_compressesLargeScreenshotUnder200KB() {
        val bitmap = Bitmap.createBitmap(3000, 4000, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val paint = Paint().apply {
            color = Color.BLACK
            textSize = 40f
        }
        repeat(140) { line ->
            canvas.drawText("OCR compression payload line $line 0123456789 abcdefghijklmnopqrstuvwxyz", 40f, 80f + line * 28f, paint)
        }
        val bytes = CloudOcrServices.run { bitmap.toJpegBytes() }
        assertTrue("压缩结果不应为空", bytes.isNotEmpty())
        assertTrue("上传前压缩后必须 <= 200KB，实际=${bytes.size}B", bytes.size <= 200_000)
    }
}
