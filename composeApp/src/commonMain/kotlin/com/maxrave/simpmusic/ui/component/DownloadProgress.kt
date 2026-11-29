package com.maxrave.simpmusic.ui.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.maxrave.domain.mediaservice.handler.DownloadBatch
import com.maxrave.domain.mediaservice.handler.DownloadHandler
import com.maxrave.domain.mediaservice.handler.DownloadTransfer
import com.maxrave.simpmusic.ui.theme.typo
import org.koin.compose.koinInject
import kotlin.math.roundToInt

/**
 * A slim "Downloading 3 of 12 · 45 %" bar shown above the mini player while anything is
 * downloading; tapping it opens every song's progress (percent, MB of MB, speed).
 * Hidden where the platform's downloader does not report transfers.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadProgressStrip(modifier: Modifier = Modifier) {
    val handler = koinInject<DownloadHandler>()
    val transfers by handler.transfers.collectAsState()
    val batch by handler.batch.collectAsState()
    var showSheet by remember { mutableStateOf(false) }
    val active = transfers.values.sortedWith(compareBy<DownloadTransfer> { it.waiting }.thenBy { it.title })

    AnimatedVisibility(
        visible = active.isNotEmpty(),
        modifier = modifier,
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .clickable { showSheet = true },
        ) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = summaryTitle(batch, active),
                        style = typo().labelMedium,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${(overallFraction(batch, active) * 100).roundToInt()}%",
                        style = typo().labelMedium,
                    )
                }
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { overallFraction(batch, active) },
                    modifier = Modifier.fillMaxWidth().height(4.dp),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = summaryBytes(batch, active),
                    style = typo().bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }

    if (showSheet && active.isNotEmpty()) {
        ModalBottomSheet(
            onDismissRequest = { showSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
                Text(summaryTitle(batch, active), style = typo().titleMedium)
                Spacer(Modifier.height(4.dp))
                Text(
                    summaryBytes(batch, active),
                    style = typo().bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                LazyColumn(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(active, key = { it.videoId }) { t -> TransferRow(t) }
                }
            }
        }
    }
}

@Composable
private fun TransferRow(t: DownloadTransfer) {
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                t.title,
                style = typo().labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                if (t.waiting || t.bytesTotal == 0L) "Waiting" else "${(t.fraction * 100).roundToInt()}%",
                style = typo().labelMedium,
            )
        }
        Spacer(Modifier.height(4.dp))
        if (t.waiting || t.bytesTotal == 0L) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(3.dp))
        } else {
            LinearProgressIndicator(progress = { t.fraction }, modifier = Modifier.fillMaxWidth().height(3.dp))
        }
        if (!t.waiting && t.bytesTotal > 0) {
            Spacer(Modifier.height(2.dp))
            Text(
                "${mb(t.bytesDone)} of ${mb(t.bytesTotal)}" + if (t.bytesPerSecond > 0) " · ${mb(t.bytesPerSecond)}/s" else "",
                style = typo().bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun summaryTitle(
    batch: DownloadBatch,
    active: List<DownloadTransfer>,
): String {
    val total = maxOf(batch.total, active.size)
    return if (total <= 1) {
        "Downloading ${active.firstOrNull()?.title.orEmpty()}"
    } else {
        "Downloading ${minOf(total, batch.done + batch.failed + 1)} of $total songs"
    }
}

/** Finished songs count whole; running ones by their bytes; waiting ones as nothing yet. */
private fun overallFraction(
    batch: DownloadBatch,
    active: List<DownloadTransfer>,
): Float {
    val total = maxOf(batch.total, batch.done + batch.failed + active.size)
    if (total == 0) return 0f
    val running = active.sumOf { it.fraction.toDouble() }
    return ((batch.done + batch.failed + running) / total).toFloat().coerceIn(0f, 1f)
}

private fun summaryBytes(
    batch: DownloadBatch,
    active: List<DownloadTransfer>,
): String {
    val done = batch.doneBytes + active.sumOf { it.bytesDone }
    val known = batch.doneBytes + active.sumOf { it.bytesTotal }
    val speed = active.sumOf { it.bytesPerSecond }
    val waiting = active.any { it.waiting || it.bytesTotal == 0L }
    val size = if (waiting) "" else " of ${mb(known)}"
    val rate = if (speed > 0) " · ${mb(speed)}/s" else ""
    val failed = if (batch.failed > 0) " · ${batch.failed} failed" else ""
    return "${mb(done)}$size downloaded$rate$failed"
}

private fun mb(bytes: Long): String {
    val tenths = (bytes / 1024.0 / 1024.0 * 10).roundToInt()
    return "${tenths / 10}.${tenths % 10} MB"
}
