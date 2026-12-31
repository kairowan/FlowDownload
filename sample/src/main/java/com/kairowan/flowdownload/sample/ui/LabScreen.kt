package com.kairowan.flowdownload.sample.ui

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.kairowan.flowdownload.DownloadHttpStack
import com.kairowan.flowdownload.DownloadRuntimeMode
import com.kairowan.flowdownload.FlowDownloadActions
import com.kairowan.flowdownload.sample.DiagnosticEntry
import com.kairowan.flowdownload.sample.SampleController
import com.kairowan.flowdownload.sample.SampleDiagnostics
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LabScreen(
    controller: SampleController,
    onRequestNotificationPermission: () -> Unit,
    onOpenUnknownSourcesSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val config by controller.config.collectAsState()
    val pageResult by controller.pageInspectLabel.collectAsState()
    val logs by SampleDiagnostics.entries.collectAsState()
    var concurrencySlider by remember(config.maxConcurrentDownloads) {
        mutableFloatStateOf(config.maxConcurrentDownloads.toFloat())
    }
    val canInstallApk = remember(context) { FlowDownloadActions.canRequestPackageInstalls(context) }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "runtime-config") {
            ElevatedCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("运行模式与下载栈切换", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        text = "实时切换 IN_PROCESS / WORK_MANAGER 与 OKHTTP / RETROFIT，并动态调整并发数。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    Text("调度模式（DownloadRuntimeMode）", style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DownloadRuntimeMode.entries.forEach { mode ->
                            FilterChip(
                                selected = config.runtimeMode == mode,
                                onClick = { controller.reconfigureRuntime(runtimeMode = mode) },
                                label = { Text(mode.name) },
                            )
                        }
                    }

                    Text("HTTP 下载栈（DownloadHttpStack）", style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DownloadHttpStack.entries.forEach { stack ->
                            FilterChip(
                                selected = config.httpStack == stack,
                                onClick = { controller.reconfigureRuntime(httpStack = stack) },
                                label = { Text(stack.name) },
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "进程内并发上限：${concurrencySlider.roundToInt()}",
                            style = MaterialTheme.typography.labelLarge,
                        )
                        FilledTonalButton(
                            onClick = { controller.updateMaxConcurrency(concurrencySlider.roundToInt()) },
                        ) { Text("实时应用") }
                    }
                    Slider(
                        value = concurrencySlider,
                        onValueChange = { concurrencySlider = it },
                        valueRange = 1f..6f,
                        steps = 4,
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("启用库内系统通知", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = "含进度通知、控制按钮与终态打开/分享动作",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = config.notification.enabled,
                            onCheckedChange = { enabled ->
                                controller.reconfigureRuntime(notificationsEnabled = enabled)
                            },
                        )
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            OutlinedButton(onClick = onRequestNotificationPermission) {
                                Text("申请通知权限 (API 33+)")
                            }
                        }
                        OutlinedButton(onClick = onOpenUnknownSourcesSettings) {
                            Text(if (canInstallApk) "已允许安装 APK" else "前往授权未知来源安装")
                        }
                    }
                }
            }
        }

        item(key = "maintenance") {
            ElevatedCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("分页查询与存储维护", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        AssistChip(onClick = controller::inspectFirstPage, label = { Text("getPage(5, 0)") })
                        AssistChip(onClick = controller::clearTerminalRecords, label = { Text("clearTerminalRecords") })
                        AssistChip(onClick = controller::clearExpiredRecords, label = { Text("clearExpired(-1m)") })
                        AssistChip(onClick = controller::clearOrphanedParts, label = { Text("clearOrphanedParts") })
                        AssistChip(onClick = controller::clearAllRecords, label = { Text("clearAllRecords") })
                    }
                    pageResult?.let {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = it,
                                modifier = Modifier.padding(10.dp),
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
                }
            }
        }

        item(key = "diagnostics-header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text("实时事件与脱敏日志流", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        text = "汇总 observeEvents()、FlowDownload.logger 与 HTTP 拦截器",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = SampleDiagnostics::clear) { Text("清空") }
            }
        }

        if (logs.isEmpty()) {
            item(key = "logs-empty") {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "暂无诊断事件，启动任意下载任务后这里会实时滚动打印事件流。",
                        modifier = Modifier.padding(16.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            items(logs, key = { it.id }) { entry ->
                DiagnosticRow(entry)
            }
        }
    }
}

@Composable
private fun DiagnosticRow(entry: DiagnosticEntry) {
    val badgeColor = when (entry.source) {
        "EVENT" -> FlowColors.Emerald
        "HTTP" -> FlowColors.CyanAccent
        "SDK" -> FlowColors.Indigo
        "AUTH" -> FlowColors.Amber
        else -> FlowColors.Slate
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Surface(
                color = badgeColor.copy(alpha = 0.14f),
                shape = RoundedCornerShape(6.dp),
            ) {
                Text(
                    text = entry.source,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = badgeColor,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.message,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                )
                Text(
                    text = entry.timestamp,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))
    }
}
