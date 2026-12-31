package com.kairowan.flowdownload.sample.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kairowan.flowdownload.FlowDownloadActionType
import com.kairowan.flowdownload.FlowDownloadActions
import com.kairowan.flowdownload.FlowDownloadClient
import com.kairowan.flowdownload.compose.collectSnapshotAsState
import com.kairowan.flowdownload.download.model.DownloadId
import com.kairowan.flowdownload.download.model.DownloadSnapshot
import com.kairowan.flowdownload.download.model.DownloadStatus
import com.kairowan.flowdownload.download.model.DownloadSummary
import com.kairowan.flowdownload.sample.QueueFilter
import com.kairowan.flowdownload.sample.SampleController
import com.kairowan.flowdownload.sample.actionLabel
import com.kairowan.flowdownload.sample.formatBytes
import com.kairowan.flowdownload.sample.formatEta
import com.kairowan.flowdownload.sample.formatSpeed
import com.kairowan.flowdownload.task

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun QueueScreen(
    controller: SampleController,
    onJumpToScenarios: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val client by controller.client.collectAsState()
    val allDownloads by controller.allDownloads.collectAsState()
    val summary by controller.summary.collectAsState()
    val speedHistory by controller.speedHistory.collectAsState()
    val packGroupDownloads by controller.packGroupDownloads.collectAsState()
    val packGroupProgress by controller.packGroupProgress.collectAsState()
    val packGroupSummary by controller.packGroupSummary.collectAsState()
    val spotlightId by controller.spotlightTaskId.collectAsState()

    var filter by rememberSaveable { mutableStateOf(QueueFilter.ALL) }
    var expandedId by rememberSaveable { mutableStateOf<String?>(null) }

    val filteredDownloads = remember(allDownloads, filter) {
        when (filter) {
            QueueFilter.ALL -> allDownloads
            QueueFilter.ACTIVE -> allDownloads.filter { it.isActiveLike }
            QueueFilter.TERMINAL -> allDownloads.filter { it.isTerminal }
            QueueFilter.GROUP_PACK -> allDownloads.filter { it.group == SampleController.PACK_GROUP }
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "summary-dashboard") {
            SummaryDashboardCard(
                summary = summary,
                speedHistory = speedHistory,
                onPauseAll = controller::pauseAll,
                onResumeAll = controller::resumeAll,
                onRetryFailed = controller::retryAllFailed,
                onClearTerminal = controller::clearTerminalRecords,
            )
        }

        if (spotlightId != null) {
            item(key = "compose-spotlight") {
                ComposeSpotlightCard(
                    client = client,
                    taskId = spotlightId!!,
                    onDismiss = { controller.selectSpotlight(null) },
                )
            }
        }

        if (packGroupDownloads.isNotEmpty()) {
            item(key = "group-progress-card") {
                GroupProgressCard(
                    groupName = SampleController.PACK_GROUP,
                    progressPercent = packGroupProgress,
                    groupSummary = packGroupSummary,
                    onPauseGroup = controller::pausePackGroup,
                    onResumeGroup = controller::resumePackGroup,
                    onCancelGroup = controller::cancelPackGroup,
                    onRemoveGroup = controller::removePackGroup,
                )
            }
        }

        item(key = "filter-row") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                QueueFilter.entries.forEach { option ->
                    val count = when (option) {
                        QueueFilter.ALL -> allDownloads.size
                        QueueFilter.ACTIVE -> summary.activeCount
                        QueueFilter.TERMINAL -> summary.terminalCount
                        QueueFilter.GROUP_PACK -> packGroupDownloads.size
                    }
                    FilterChip(
                        selected = filter == option,
                        onClick = { filter = option },
                        label = { Text("${option.label} ($count)") },
                    )
                }
            }
        }

        if (filteredDownloads.isEmpty()) {
            item(key = "empty-state") {
                EmptyQueueCard(
                    onStartStandard = controller::startStandardRangeDemo,
                    onStartBatch = controller::startBatchPriorityGroupDemo,
                    onOpenScenarios = onJumpToScenarios,
                )
            }
        } else {
            items(
                items = filteredDownloads,
                key = { it.id.value },
            ) { snapshot ->
                DownloadTaskCard(
                    snapshot = snapshot,
                    expanded = expandedId == snapshot.id.value,
                    isSpotlight = spotlightId == snapshot.id,
                    onToggleExpand = {
                        expandedId = if (expandedId == snapshot.id.value) null else snapshot.id.value
                    },
                    onFocusSpotlight = { controller.selectSpotlight(snapshot.id) },
                    onAction = { action -> controller.executeTaskAction(context, snapshot, action) },
                    onPriorityDelta = { delta ->
                        controller.adjustPriority(snapshot.id, (snapshot.priority + delta).coerceIn(0, 200))
                    },
                    onRemove = { deleteFinal -> controller.removeTask(snapshot.id, deleteFinal) },
                    modifier = Modifier.animateItem(),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SummaryDashboardCard(
    summary: DownloadSummary,
    speedHistory: List<Long>,
    onPauseAll: () -> Unit,
    onResumeAll: () -> Unit,
    onRetryFailed: () -> Unit,
    onClearTerminal: () -> Unit,
) {
    val activeProgress = remember(summary) {
        val total = summary.activeKnownTotalBytes
        when {
            total != null && total > 0L -> (summary.activeBytesDownloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f)
            summary.totalCount > 0 && summary.activeCount == 0 ->
                (summary.successCount.toFloat() / summary.totalCount.toFloat()).coerceIn(0f, 1f)
            else -> 0f
        }
    }

    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 2.dp),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                AnimatedSummaryRing(
                    progress = activeProgress,
                    activeCount = summary.activeCount,
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "队列实时总览",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "总速度 ${formatSpeed(summary.runningBytesPerSecond)} · 活跃已下 ${formatBytes(summary.activeBytesDownloaded)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        MetricChip("运行", "${summary.runningCount}", accent = FlowColors.EmeraldBright)
                        MetricChip("排队", "${summary.queuedCount}", accent = FlowColors.Slate)
                        MetricChip("退避", "${summary.retryWaitingCount}", accent = FlowColors.Indigo)
                        MetricChip("暂停", "${summary.pausedCount}", accent = FlowColors.Amber)
                        MetricChip("完成", "${summary.successCount}", accent = FlowColors.Emerald)
                        if (summary.failedCount > 0) {
                            MetricChip("失败", "${summary.failedCount}", accent = FlowColors.Crimson)
                        }
                    }
                }
            }

            LiveSpeedSparkline(samples = speedHistory)

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilledTonalButton(onClick = onPauseAll, enabled = summary.activeCount > 0) { Text("全部暂停") }
                FilledTonalButton(onClick = onResumeAll, enabled = summary.pausedCount > 0) { Text("全部继续") }
                OutlinedButton(onClick = onRetryFailed, enabled = summary.failedCount > 0) { Text("重试失败") }
                TextButton(onClick = onClearTerminal, enabled = summary.terminalCount > 0) { Text("清理终态") }
            }
        }
    }
}

/**
 * 重点演示 `flowdownload-compose` 模块的 `task.collectSnapshotAsState()` 扩展。
 */
@Composable
private fun ComposeSpotlightCard(
    client: FlowDownloadClient,
    taskId: DownloadId,
    onDismiss: () -> Unit,
) {
    val task = remember(client, taskId) { client.task(taskId) }
    val snapshot by task.collectSnapshotAsState()
    val current = snapshot ?: return

    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
        shape = RoundedCornerShape(16.dp),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Compose 绑定焦点 · task.collectSnapshotAsState()",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                Text(
                    text = "收起",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.clickable(onClick = onDismiss),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = current.displayName ?: current.id.value.take(8),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                AnimatedStatusPill(status = current.status)
            }
            AnimatedFlowProgressBar(
                fraction = current.progressFraction,
                status = current.status,
                height = 6.dp,
            )
            Text(
                text = buildString {
                    append("${formatBytes(current.bytesDownloaded)} / ${current.totalBytes?.let(::formatBytes) ?: "未知"}")
                    current.progressPercent?.let { append(" · $it%") }
                    current.bytesPerSecond?.let { append(" · ${formatSpeed(it)}") }
                    current.remainingTimeMillis?.takeIf { it > 0L }?.let { append(" · ETA ${formatEta(it)}") }
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}

@Composable
private fun GroupProgressCard(
    groupName: String,
    progressPercent: Int?,
    groupSummary: DownloadSummary,
    onPauseGroup: () -> Unit,
    onResumeGroup: () -> Unit,
    onCancelGroup: () -> Unit,
    onRemoveGroup: () -> Unit,
) {
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "分组加权进度 · groupProgress(\"$groupName\")",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = progressPercent?.let { "$it%" } ?: "计算中…",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            AnimatedFlowProgressBar(
                fraction = progressPercent?.div(100f),
                status = if (groupSummary.runningCount > 0) DownloadStatus.Running(null) else DownloadStatus.Success,
                height = 7.dp,
            )
            Text(
                text = "共 ${groupSummary.totalCount} 项 · 完成 ${groupSummary.successCount} · 运行 ${groupSummary.runningCount} · 排队 ${groupSummary.queuedCount} · 暂停 ${groupSummary.pausedCount}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(onClick = onPauseGroup, label = { Text("暂停分组") })
                AssistChip(onClick = onResumeGroup, label = { Text("继续分组") })
                AssistChip(onClick = onCancelGroup, label = { Text("取消分组") })
                AssistChip(onClick = onRemoveGroup, label = { Text("移除分组") })
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DownloadTaskCard(
    snapshot: DownloadSnapshot,
    expanded: Boolean,
    isSpotlight: Boolean,
    onToggleExpand: () -> Unit,
    onFocusSpotlight: () -> Unit,
    onAction: (FlowDownloadActionType) -> Unit,
    onPriorityDelta: (Int) -> Unit,
    onRemove: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val actions = remember(snapshot) {
        FlowDownloadActions.availableActionTypes(snapshot, includeShare = true)
    }

    ElevatedCard(
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize()
            .clickable(onClick = onToggleExpand),
        shape = RoundedCornerShape(16.dp),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = snapshot.displayName ?: snapshot.id.value.take(10),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val meta = buildList {
                        add("P${snapshot.priority}")
                        snapshot.tag?.let { add("#$it") }
                        snapshot.group?.let { add("group:$it") }
                        if (snapshot.expectedSha256 != null) add("SHA-256")
                    }.joinToString(" · ")
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                AnimatedStatusPill(status = snapshot.status)
            }

            AnimatedFlowProgressBar(
                fraction = snapshot.progressFraction,
                status = snapshot.status,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${formatBytes(snapshot.bytesDownloaded)} / ${snapshot.totalBytes?.let(::formatBytes) ?: "未知"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = buildString {
                        snapshot.progressPercent?.let { append("$it%") }
                        if (snapshot.status is DownloadStatus.Running) {
                            append(" · ${formatSpeed(snapshot.bytesPerSecond)}")
                            snapshot.remainingTimeMillis?.let { append(" · 剩 ${formatEta(it)}") }
                        }
                    },
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            val nextAttempt = snapshot.nextAttemptAtEpochMs
            if (nextAttempt != null && nextAttempt > System.currentTimeMillis()) {
                val prefix = if (snapshot.status is DownloadStatus.RetryWaiting) {
                    "自动退避第 ${snapshot.retryCount}/${snapshot.maxRetries} 次"
                } else {
                    "定时预约"
                }
                CountdownBadge(prefix = prefix, targetEpochMs = nextAttempt)
            }

            val failed = snapshot.status as? DownloadStatus.Failed
            if (failed != null) {
                Surface(
                    color = FlowColors.Crimson.copy(alpha = 0.10f),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Text(
                        text = "${failed.failure.category.name}: ${failed.failure.message}",
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = FlowColors.Crimson,
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                actions.forEach { action ->
                    val isPrimaryAction = action == FlowDownloadActionType.RESUME ||
                        action == FlowDownloadActionType.RETRY ||
                        action == FlowDownloadActionType.OPEN ||
                        action == FlowDownloadActionType.INSTALL
                    if (isPrimaryAction) {
                        Button(
                            onClick = { onAction(action) },
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        ) { Text(actionLabel(action)) }
                    } else {
                        FilledTonalButton(
                            onClick = { onAction(action) },
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        ) { Text(actionLabel(action)) }
                    }
                }
                if (!snapshot.isTerminal) {
                    OutlinedButton(
                        onClick = { onPriorityDelta(+20) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    ) { Text("P+20") }
                }
                TextButton(onClick = { onRemove(false) }) { Text("移除") }
            }

            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    DetailLine("任务 ID", snapshot.id.value)
                    DetailLine("脱敏 URL", snapshot.url)
                    DetailLine("落盘目标", snapshot.destination)
                    snapshot.mimeType?.let { DetailLine("MIME", it) }
                    snapshot.eTag?.let { DetailLine("ETag", it) }
                    snapshot.expectedSha256?.let { DetailLine("SHA-256", "${it.take(20)}…") }
                    DetailLine("重试统计", "${snapshot.retryCount} / ${snapshot.maxRetries} (剩余 ${snapshot.remainingRetries})")
                    if (snapshot.extras.isNotEmpty()) {
                        DetailLine("Extras", snapshot.extras.entries.joinToString { "${it.key}=${it.value}" })
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!isSpotlight) {
                            AssistChip(onClick = onFocusSpotlight, label = { Text("设为 Compose 焦点") })
                        }
                        AssistChip(onClick = { onRemove(true) }, label = { Text("移除并删文件") })
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailLine(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun EmptyQueueCard(
    onStartStandard: () -> Unit,
    onStartBatch: () -> Unit,
    onOpenScenarios: () -> Unit,
) {
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
    ) {
        Column(
            modifier = Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "当前队列为空",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "内置离线演示服务器已就绪，点击下方按钮立即体验断点续传、批量优先级调度与动画进度条。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = onStartStandard) { Text("体验单任务") }
                FilledTonalButton(onClick = onStartBatch) { Text("批量 4 任务") }
                OutlinedButton(onClick = onOpenScenarios) { Text("全部场景") }
            }
        }
    }
}
