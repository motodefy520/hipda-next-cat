package net.jejer.hipda.feature.threaddetail.ocr

import android.content.Context
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

internal data class ModelSpec(
    val fileName: String,
    val expectedBytes: Long,
    val expectedSha256: String,
)

/**
 * PP-OCRv5 Chinese ONNX model bundle (det + rec + dictionary), ~21.38 MB total.
 * Source: ModelScope `farming789/pp-ocrv5-ch` (Apache-2.0, converted from PaddleOCR PP-OCRv5 mobile).
 * Files are only downloaded when the user enables the feature, and enabled only after
 * size + SHA-256 verification succeeds for all three files.
 */
internal object PpOcrv5ModelSpec {
    const val BASE_URL = "https://www.modelscope.cn/models/farming789/pp-ocrv5-ch/resolve/master/"
    val DET = ModelSpec(
        fileName = "model.onnx",
        expectedBytes = 4_748_769L,
        expectedSha256 = "d7fe3ea74652890722c0f4d02458b7261d9f5ae6c92904d05707c9eb155c7924",
    )
    val REC = ModelSpec(
        fileName = "recognition.onnx",
        expectedBytes = 16_559_278L,
        expectedSha256 = "d253c3cbee6e507828a5271a30ab0ec8ae7c2a99d0cc8e6f844fe380809d22b3",
    )
    val DICT = ModelSpec(
        fileName = "dictionary.txt",
        expectedBytes = 74_014L,
        expectedSha256 = "9dfc80c50b6cb07399a47a7cf25d11db475fb4ad0e1fc96b2eff6467c8166ff3",
    )
    val ALL = listOf(DET, REC, DICT)
    val TOTAL_BYTES = ALL.sumOf { it.expectedBytes }
}

enum class OcrModelStatus {
    IDLE,
    DOWNLOADING,
    READY,
    FAILED,
}

data class OcrModelState(
    val status: OcrModelStatus = OcrModelStatus.IDLE,
    val progressPercent: Int = 0,
    val message: String? = null,
)

internal class PpOcrv5ModelManager(context: Context) {
    val modelDir: File = File(context.filesDir, "ppocrv5")
    private val downloadLock = Mutex()
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(180, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val _state = MutableStateFlow(OcrModelState())
    val state: StateFlow<OcrModelState> = _state.asStateFlow()

    @Volatile
    private var verifiedReady = false

    fun isReady(): Boolean {
        if (verifiedReady) return true
        val ready = PpOcrv5ModelSpec.ALL.all { spec ->
            val file = File(modelDir, spec.fileName)
            file.isFile && file.length() == spec.expectedBytes && sha256(file).equals(spec.expectedSha256, ignoreCase = true)
        }
        verifiedReady = ready
        if (ready) _state.value = OcrModelState(OcrModelStatus.READY, 100)
        return ready
    }

    suspend fun ensureDownloaded(force: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        downloadLock.withLock {
            if (!force && isReady()) return@withLock true
            if (!modelDir.exists() && !modelDir.mkdirs()) {
                _state.value = OcrModelState(OcrModelStatus.FAILED, message = "无法创建模型目录")
                return@withLock false
            }
            _state.value = OcrModelState(OcrModelStatus.DOWNLOADING, 0)
            try {
                PpOcrv5ModelSpec.ALL.forEachIndexed { index, spec ->
                    val file = File(modelDir, spec.fileName)
                    if (!force && file.isFile && file.length() == spec.expectedBytes &&
                        sha256(file).equals(spec.expectedSha256, ignoreCase = true)
                    ) {
                        return@forEachIndexed
                    }
                    downloadVerified(spec, file) { fraction ->
                        val overall = ((index + fraction) / PpOcrv5ModelSpec.ALL.size * 100).toInt().coerceIn(0, 99)
                        _state.value = OcrModelState(OcrModelStatus.DOWNLOADING, overall)
                    }
                }
                if (!isReady()) {
                    _state.value = OcrModelState(OcrModelStatus.FAILED, message = "模型完整性校验失败")
                    return@withLock false
                }
                _state.value = OcrModelState(OcrModelStatus.READY, 100)
                true
            } catch (e: Exception) {
                _state.value = OcrModelState(
                    OcrModelStatus.FAILED,
                    message = e.message?.take(80) ?: "网络异常",
                )
                false
            }
        }
    }

    private suspend fun downloadVerified(
        spec: ModelSpec,
        target: File,
        onProgress: (Float) -> Unit,
    ) {
        val partial = File(modelDir, "${spec.fileName}.part")
        val request = Request.Builder()
            .url(PpOcrv5ModelSpec.BASE_URL + spec.fileName)
            .get()
            .build()
        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IllegalStateException("HTTP ${response.code}")
            val body = response.body ?: throw IllegalStateException("空响应")
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            FileOutputStream(partial).use { out ->
                body.byteStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        total += read
                        onProgress(total.toFloat() / spec.expectedBytes.toFloat())
                    }
                }
            }
            if (total != spec.expectedBytes) throw IllegalStateException("文件大小不符")
            val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
            if (!actualHash.equals(spec.expectedSha256, ignoreCase = true)) {
                throw IllegalStateException("SHA-256 校验失败")
            }
        }
        if (target.exists()) target.delete()
        if (!partial.renameTo(target)) throw IllegalStateException("模型写入失败")
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
