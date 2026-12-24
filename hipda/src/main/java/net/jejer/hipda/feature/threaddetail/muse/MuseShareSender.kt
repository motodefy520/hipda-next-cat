package net.jejer.hipda.feature.threaddetail.muse

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

/**
 * 把全帖导出文本写入应用私有缓存并通过 `FileProvider` + 系统 `ACTION_SEND` 分享给 Muse。
 * 同时附带 `EXTRA_TEXT`（兼容直接读纯文本的分享目标）；全程本地文件，不经过服务器。
 */
fun shareThreadToMuse(
    context: Context,
    exportText: String,
    fileName: String,
    subject: String,
    chooserTitle: String,
    startIntent: (Intent) -> Unit = { intent ->
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    },
): Boolean {
    val dir = File(context.cacheDir, "muse_share")
    if (!dir.exists() && !dir.mkdirs()) return false
    runCatching { dir.listFiles()?.forEach { it.delete() } }
    val file = File(dir, fileName)
    if (runCatching { file.writeText(exportText, Charsets.UTF_8) }.isFailure) return false
    val uri = runCatching {
        FileProvider.getUriForFile(context, "${context.packageName}.provider", file)
    }.getOrNull() ?: return false

    val sendIntent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, subject)
        putExtra(Intent.EXTRA_TEXT, exportText)
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri(fileName, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val chooser = Intent.createChooser(sendIntent, chooserTitle)
    return runCatching { startIntent(chooser) }.isSuccess
}
