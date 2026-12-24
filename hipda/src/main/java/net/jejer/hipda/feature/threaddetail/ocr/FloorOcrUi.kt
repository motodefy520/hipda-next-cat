package net.jejer.hipda.feature.threaddetail.ocr

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import net.jejer.hipda.R
import net.jejer.hipda.ui.designsystem.HiShapeTokens
import net.jejer.hipda.ui.designsystem.state.HiLoadingSpinner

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
    if (result.original.isBlank() && !result.recognizing && !result.noText) return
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
                        text = stringResource(
                            if (result.modelDownloading) R.string.thread_detail_ocr_preparing_model
                            else R.string.thread_detail_ocr_recognizing,
                        ),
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
                Text(
                    text = result.original,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurface,
                )
                if (result.translating) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.thread_detail_ocr_translating),
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                    )
                } else if (!result.translation.isNullOrBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = result.translation,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        fontWeight = FontWeight.Medium,
                    )
                } else if (result.translationUnavailable) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.thread_detail_ocr_translation_unavailable),
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
