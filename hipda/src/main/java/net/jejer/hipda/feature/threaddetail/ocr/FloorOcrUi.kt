package net.jejer.hipda.feature.threaddetail.ocr

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import net.jejer.hipda.R
import net.jejer.hipda.feature.common.LocalPaneSnackbarController
import net.jejer.hipda.feature.common.PaneSnackbarTarget
import net.jejer.hipda.ui.designsystem.state.HiLoadingSpinner
import kotlinx.coroutines.launch
import net.jejer.hipda.ui.designsystem.HiShapeTokens

val LocalFloorOcrEnabled = staticCompositionLocalOf { false }
val LocalFloorOcrResults = staticCompositionLocalOf<Map<String, FloorOcrResult>> { emptyMap() }
val LocalFloorOcrCoordinator = staticCompositionLocalOf<ThreadOcrCoordinator?> { null }

/** OCR result block rendered directly below the image it belongs to (long-press triggered). */
@Composable
internal fun ImageOcrResultCard(
    result: FloorOcrResult?,
    modifier: Modifier = Modifier,
) {
    if (result == null) return
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarController = LocalPaneSnackbarController.current
    val copiedMessage = stringResource(R.string.thread_detail_snackbar_copied)
    if (result.original.isBlank() && !result.recognizing && !result.noText) return
    val originalText = result.original
    val translationText = result.translation.orEmpty()
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = HiShapeTokens.Small,
        color = cs.surfaceContainerLow,
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            if (result.recognizing) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    HiLoadingSpinner(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.thread_detail_ocr_recognizing),
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                    )
                }
            }
            if (result.noText) {
                Text(
                    text = stringResource(R.string.thread_detail_ocr_no_text),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                )
            }
            if (result.original.isNotBlank()) {
                // OCR text itself: line breaks flattened, text blocks separated by six spaces.
                // Wrapped in SelectionContainer so both OCR text and translation can be selected/copied.
                SelectionContainer {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = result.original,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurface,
                        )
                        if (result.translating) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                HiLoadingSpinner(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.thread_detail_ocr_translating),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                        } else if (!result.translation.isNullOrBlank()) {
                            // Translation starts on a new line below the OCR text once ready.
                            Text(
                                text = result.translation,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurface,
                            )
                        }
                    }
                }
            }
            if (result.translationUnavailable) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.thread_detail_ocr_translation_unavailable),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                )
            }
            if (originalText.isNotBlank() || translationText.isNotBlank()) {
                fun copyAndNotify(text: String) {
                    if (copyOcrTextToClipboard(context, text)) {
                        scope.launch { snackbarController.show(copiedMessage, PaneSnackbarTarget.DetailPane) }
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (originalText.isNotBlank()) {
                        TextButton(
                            onClick = { copyAndNotify(originalText) },
                            shape = HiShapeTokens.Small,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 36.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.thread_detail_ocr_copy_original),
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                    if (translationText.isNotBlank()) {
                        TextButton(
                            onClick = { copyAndNotify(translationText) },
                            shape = HiShapeTokens.Small,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 36.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.thread_detail_ocr_copy_translation),
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Copies OCR original and/or translated text into the system clipboard as plain text. */
internal fun copyOcrTextToClipboard(context: Context, text: String): Boolean {
    if (text.isBlank()) return false
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return false
    return runCatching { clipboard.setPrimaryClip(ClipData.newPlainText("HiPDA OCR", text)) }.isSuccess
}
