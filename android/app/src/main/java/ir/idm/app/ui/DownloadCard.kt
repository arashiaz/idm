package ir.idm.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ir.idm.app.R
import ir.idm.app.data.ChunkEntity
import ir.idm.app.data.DownloadEntity
import ir.idm.app.ui.theme.LocalStatusColors
import ir.idm.core.DownloadState
import kotlinx.coroutines.delay

/**
 * One download, in the order a person reads it: what is being downloaded, how far it got,
 * how fast, and then the two things you can do about it. Colours carry the state so the
 * list is scannable without reading a word.
 */
@Composable
fun DownloadCard(
    download: DownloadEntity,
    segments: List<ChunkEntity>,
    onOpen: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onRemove: () -> Unit,
    onShare: () -> Unit,
    onDetails: () -> Unit,
) {
    val total = download.totalBytes
    val running = download.state == DownloadState.RUNNING.name
    val completed = download.state == DownloadState.COMPLETED.name
    val failed = download.state == DownloadState.FAILED.name

    // A one-second tick keeps the stopwatch moving while bytes are flowing.
    var tick by remember(download.id) { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(running, download.runningSince) {
        while (running) {
            tick = System.currentTimeMillis()
            delay(1_000L)
        }
    }
    val elapsedMillis = download.elapsedMillis +
        if (running) (download.runningSince?.let { (tick - it).coerceAtLeast(0L) } ?: 0L) else 0L
    val speedBps = if (running) download.liveBps else download.averageBps
    val etaMillis = if (running && speedBps > 0 && total != null && total > download.downloadedBytes) {
        (((total - download.downloadedBytes) / speedBps) * 1000).toLong()
    } else {
        null
    }
    val fraction = remember(download.downloadedBytes, total) {
        if (total != null && total > 0) {
            (download.downloadedBytes.toFloat() / total).coerceIn(0f, 1f)
        } else {
            null
        }
    }

    val note = download.fallbackReason
    val status = LocalStatusColors.current
    val palette = when {
        completed -> status.successContainer to status.onSuccessContainer
        failed -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
        running -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
        else -> status.neutralContainer to status.onNeutralContainer
    }
    val percentage = fraction?.let { "${(it * 100).toInt()}%" }
    val speedText = formatMegabytes(download.downloadedBytes) +
        (total?.let { " / " + formatMegabytes(it) } ?: "")
    val conns = if (running) download.connections else download.peakConnections
    // Resolved up front: stringResource is @Composable, the builders below are not.
    val etaLabel = stringResource(R.string.card_eta, formatDuration(etaMillis ?: 0L))
    val connsLabel = stringResource(
        if (running) R.string.card_conns else R.string.card_peak_conns,
        conns,
    )
    val requestsLabel = stringResource(R.string.card_requests, download.requests)
    val sourcesLabel = stringResource(R.string.card_sources, download.mirrorsUsed + 1)
    val noteLabel = stringResource(R.string.card_note, note.orEmpty())
    val statusLabel = stringResource(statusRes(download.state))

    val meta = buildList {
        if (percentage != null) add(percentage)
        add(speedText)
        if (elapsedMillis > 0) add("\u23F1 " + formatDuration(elapsedMillis))
        if (speedBps > 0) add("%.2f MB/s".format(speedBps / 1e6))
        if (etaMillis != null && etaMillis > 0) add(etaLabel)
        if (conns > 0) add(connsLabel)
    }.joinToString("  ·  ")

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onDetails)
                .padding(14.dp),
        ) {
            Row(verticalAlignment = Alignment.Top) {
                FileBadge(extensionOf(download.fileName), palette.first, palette.second)
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = download.fileName,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                StateChip(statusLabel, palette.first, palette.second)
            }

            Spacer(Modifier.height(12.dp))
            if (segments.size > 1 && !completed) {
                // One block per connection: the parallel split made visible.
                SegmentedProgressBar(
                    segments = segments,
                    total = total,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                LinearProgressIndicator(
                    progress = { fraction ?: if (completed) 1f else 0f },
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                    color = if (completed) status.success else MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                )
            }

            Spacer(Modifier.height(8.dp))
            Text(
                text = ltr(meta),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (download.requests > 0 || download.mirrorsUsed > 0 || download.sha256 != null) {
                val extra = buildList {
                    download.sha256?.let { add("sha256 " + it.take(12) + "… ✓") }
                    if (download.requests > 0) add(requestsLabel)
                    if (download.mirrorsUsed > 0) add(sourcesLabel)
                }.joinToString("  ·  ")
                Text(
                    text = ltr(extra),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (note != null) {
                Text(
                    text = ltr(noteLabel),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            download.error?.let {
                Text(
                    text = ltr(it),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                when {
                    running -> {
                        FilledTonalButton(onClick = onPause) {
                            Icon(
                                painter = painterResource(R.drawable.ic_pause),
                                contentDescription = stringResource(R.string.cd_pause),
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.action_pause))
                        }
                        IconButton(onClick = onCancel) {
                            Icon(Icons.Default.Close, stringResource(R.string.cd_cancel))
                        }
                    }

                    download.state == DownloadState.QUEUED.name -> {
                        IconButton(onClick = onCancel) {
                            Icon(Icons.Default.Close, stringResource(R.string.cd_cancel))
                        }
                    }

                    completed -> {
                        FilledTonalButton(onClick = onOpen, enabled = download.uri != null) {
                            Text(stringResource(R.string.action_open))
                        }
                        if (download.uri != null) {
                            IconButton(onClick = onShare) {
                                Icon(Icons.Default.Share, stringResource(R.string.cd_share))
                            }
                        }
                        IconButton(onClick = onRemove) {
                            Icon(Icons.Default.Delete, stringResource(R.string.cd_delete))
                        }
                    }

                    failed -> {
                        FilledTonalButton(onClick = onResume) {
                            Text(stringResource(R.string.action_retry))
                        }
                        IconButton(onClick = onRemove) {
                            Icon(Icons.Default.Delete, stringResource(R.string.cd_delete))
                        }
                    }

                    else -> {
                        // Paused and cancelled: stopped, resumable, not broken.
                        FilledTonalButton(onClick = onResume) {
                            Icon(
                                Icons.Default.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.action_resume))
                        }
                        IconButton(onClick = onRemove) {
                            Icon(Icons.Default.Delete, stringResource(R.string.cd_delete))
                        }
                    }
                }
            }
        }
    }
}

/** `APK`, `MKV`, …: the file type at a glance, tinted like the row's state. */
@Composable
private fun FileBadge(extension: String, container: Color, content: Color) {
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(RoundedCornerShape(13.dp))
            .background(container),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = extension.ifEmpty { "FILE" },
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = content,
            maxLines = 1,
        )
    }
}

@Composable
private fun StateChip(label: String, container: Color, content: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(container)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            color = content,
            maxLines = 1,
        )
    }
}

/** One drawn block: how much of the file it covers, and how much of that is done. */
private data class Band(val bytes: Long, val doneBytes: Long) {
    val fill: Float get() = if (bytes <= 0L) 0f else (doneBytes.toFloat() / bytes).toFloat()
}

private const val MAX_BANDS = 24

/**
 * A hundred chunks means a hundred boxes twice a second, per card - enough recomposition work
 * to starve a mid-range phone (and the network threads with it, which showed up as a download
 * stuck at 0.00 MB/s). Chunks are merged into at most [MAX_BANDS] bands; the picture is the same.
 */
private fun bandsOf(segments: List<ChunkEntity>, total: Long?): List<Band> {
    if (segments.isEmpty()) return emptyList()
    val perBand = (segments.size + MAX_BANDS - 1) / MAX_BANDS
    return segments.chunked(perBand.coerceAtLeast(1)).map { group ->
        var bytes = 0L
        var done = 0L
        group.forEach { segment ->
            val upper = segment.end ?: total ?: segment.start
            val span = (upper - segment.start).coerceAtLeast(1L)
            bytes += span
            done += segment.progress.coerceIn(0L, span)
        }
        Band(bytes, done)
    }
}

/**
 * ADM draws one green block per connection; we do the same, in at most [MAX_BANDS] blocks.
 * Width is the byte span, fill is the progress, so a stalled piece is visible at a glance.
 */
@Composable
private fun SegmentedProgressBar(
    segments: List<ChunkEntity>,
    total: Long?,
    modifier: Modifier = Modifier,
) {
    val bands = remember(segments, total) { bandsOf(segments, total) }
    Row(
        modifier = modifier.height(6.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        bands.forEach { band ->
            Box(
                modifier = Modifier
                    .weight(band.bytes.toFloat().coerceAtLeast(1f))
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(3.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(band.fill)
                        .fillMaxHeight()
                        .background(MaterialTheme.colorScheme.primary),
                )
            }
        }
    }
}
