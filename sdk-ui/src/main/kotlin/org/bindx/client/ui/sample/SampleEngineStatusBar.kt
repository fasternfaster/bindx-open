package org.bindx.client.ui.sample

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import org.bindx.core.InferenceStatus
import org.bindx.core.InferenceStatusDetail

/**
 * Formats an IPC-01.2 [InferenceStatus] phase + optional [InferenceStatusDetail] payload into
 * a concise UI label, returning `null` when [InferenceStatus.IDLE] is reached.
 *
 * [InferenceStatus.WORKER_ALIVE] is a repeatable liveness beat, not a phase transition, so it
 * preserves [current].
 */
fun nextEngineStatus(
    current: String?,
    statusCode: Int,
    detailMessage: String = "",
    elapsedMillis: Long = 0L,
): String? {
    if (statusCode == InferenceStatus.IDLE) return null
    if (statusCode == InferenceStatus.WORKER_ALIVE) return current

    val detail = InferenceStatusDetail.decode(detailMessage)
    val base = when (statusCode) {
        InferenceStatus.LOADING_WEIGHTS -> when {
            detail?.isCrossModalitySwap == true ->
                "Swapping ${detail.swapFrom} → ${detail.swapTo}…"
            !detail?.modelId.isNullOrBlank() ->
                "Loading weights (${detail!!.modelId})…"
            else -> "Loading weights…"
        }
        InferenceStatus.COMPILING_SHADERS -> "Compiling shaders / NPU graph…"
        InferenceStatus.WARMING_UP -> "Warming up engine…"
        InferenceStatus.GENERATING -> "Generating…"
        else -> "Engine busy (code $statusCode)…"
    }

    return if (elapsedMillis >= 1000L) {
        String.format(Locale.US, "%s (%.1fs)", base, elapsedMillis / 1000.0)
    } else {
        base
    }
}

/**
 * Compact single-row banner showing the active inference engine lifecycle phase
 * (`LOADING_WEIGHTS`, `COMPILING_SHADERS`, `WARMING_UP`, `GENERATING`). Hidden when [statusText]
 * is null or blank.
 */
@Composable
fun SampleEngineStatusBar(
    statusText: String?,
    modifier: Modifier = Modifier,
) {
    if (statusText.isNullOrBlank()) return

    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(12.dp),
                strokeWidth = 1.5.dp,
            )
            Text(
                text = statusText,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
