package net.jejer.hipda.feature.threaddetail.muse

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import net.jejer.hipda.R

/**
 * 分享回传解析失败时的兜底弹窗：
 * - 最近导出过帖子且能提取候选草稿：展示目标帖子与草稿预览，用户确认后回填到该帖快速回复；
 * - 否则展示收到的内容节选，提示如何让 Muse 保留编号，避免「分享后毫无反应」。
 */
@Composable
fun MuseSharePromptDialog(
    prompt: MuseSharePrompt,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val targetTid = prompt.targetTid?.takeIf { it.isNotBlank() }
    val draft = prompt.draft?.trim()?.takeIf { it.isNotBlank() }
    val canFill = targetTid != null && draft != null
    val targetLabel = prompt.targetTitle.trim().ifBlank { targetTid.orEmpty() }
    val rawPreview = prompt.rawText.trim().take(600)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(
                    if (canFill) R.string.thread_detail_muse_prompt_title_fill
                    else R.string.thread_detail_muse_prompt_title_unknown,
                ),
            )
        },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (canFill) {
                    Text(
                        stringResource(R.string.thread_detail_muse_prompt_target, targetLabel),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        stringResource(R.string.thread_detail_muse_prompt_draft_label),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Text(
                        draft.orEmpty().take(600),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        stringResource(R.string.thread_detail_muse_prompt_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text(
                        stringResource(R.string.thread_detail_muse_prompt_unknown),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (rawPreview.isNotEmpty()) {
                        Text(
                            stringResource(R.string.thread_detail_muse_prompt_received_label),
                            style = MaterialTheme.typography.labelLarge,
                        )
                        Text(
                            rawPreview,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (canFill) {
                TextButton(onClick = onConfirm) {
                    Text(stringResource(R.string.thread_detail_muse_prompt_confirm))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    stringResource(
                        if (canFill) R.string.thread_detail_muse_task_cancel
                        else R.string.thread_detail_muse_prompt_close,
                    ),
                )
            }
        },
    )
}
