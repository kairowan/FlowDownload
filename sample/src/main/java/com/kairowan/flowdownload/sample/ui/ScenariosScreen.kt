package com.kairowan.flowdownload.sample.ui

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.kairowan.flowdownload.DownloadRuntimeMode
import com.kairowan.flowdownload.download.model.DownloadConflictPolicy
import com.kairowan.flowdownload.sample.CustomDownloadForm
import com.kairowan.flowdownload.sample.SampleController
import com.kairowan.flowdownload.sample.TargetStorage

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ScenariosScreen(
    controller: SampleController,
    onPickSafDocument: () -> Unit,
    onJumpToQueue: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val config by controller.config.collectAsState()
    val awaitResult by controller.awaitResultLabel.collectAsState()
    val conflictResult by controller.conflictResultLabel.collectAsState()
    var throttleKiB by remember { mutableIntStateOf(160) }
    var form by remember { mutableStateOf(CustomDownloadForm()) }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "header") {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "全功能交互案例实验室",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "内置离线服务 ${controller.demoServer.baseUrl} 运行中 · 所有案例均可一键触发并在「队列」页观察实时状态与动画。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
        }

        item(key = "scenario-transfer") {
            ScenarioSectionCard(
                title = "1. 核心传输、多路分片与 SHA-256 完整性",
                subtitle = "验证 Range 206 断点续传、parallelism = 4 并发分片及错误摘要拦截。",
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(onClick = {
                        controller.startStandardRangeDemo()
                        onJumpToQueue()
                    }) { Text("标准 Range 续传") }

                    FilledTonalButton(onClick = {
                        controller.startParallel4xDemo()
                        onJumpToQueue()
                    }) { Text("4 路分片 + SHA-256") }

                    OutlinedButton(onClick = {
                        controller.startSha256MismatchDemo()
                        onJumpToQueue()
                    }) { Text("错误 SHA-256 拦截") }
                }
            }
        }

        item(key = "scenario-schedule-retry") {
            ScenarioSectionCard(
                title = "2. 限速控制、自动退避重试与定时启动",
                subtitle = "覆盖 limitBytesPerSecond、503 + Retry-After 退避倒计时、startAtEpochMs 预约。",
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("限速阈值：$throttleKiB KiB/s", style = MaterialTheme.typography.labelLarge)
                        FilledTonalButton(onClick = {
                            controller.startRateLimitedDemo(throttleKiB)
                            onJumpToQueue()
                        }) { Text("启动限速任务") }
                    }
                    Slider(
                        value = throttleKiB.toFloat(),
                        onValueChange = { throttleKiB = (it.toInt() / 32) * 32 },
                        valueRange = 64f..512f,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(onClick = {
                            controller.startAutoRetryDemo()
                            onJumpToQueue()
                        }) { Text("503 + Retry-After 自动重试") }

                        FilledTonalButton(onClick = {
                            controller.startDelayedScheduleDemo(5)
                            onJumpToQueue()
                        }) { Text("5 秒后定时启动") }
                    }
                }
            }
        }

        item(key = "scenario-batch-await") {
            ScenarioSectionCard(
                title = "3. 批量优先级队列、分组进度与 downloadAndAwait",
                subtitle = "演示 enqueue(listOf(...)) 优先级抢占、groupProgress 加权聚合与挂起等待 DownloadResult。",
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(onClick = {
                        controller.startBatchPriorityGroupDemo()
                        onJumpToQueue()
                    }) { Text("批量 4 任务（P10~P100）") }

                    FilledTonalButton(onClick = controller::startDownloadAndAwaitDemo) {
                        Text("downloadAndAwait 报告")
                    }
                }
                awaitResult?.let { resultText ->
                    ResultBanner(resultText)
                }
            }
        }

        item(key = "scenario-conflict") {
            ScenarioSectionCard(
                title = "4. 目标冲突策略（enqueueDetailed）",
                subtitle = "对同一目标文件连续触发入队，直观对比 REJECT / REUSE_EXISTING / REPLACE_EXISTING 的返回结果。",
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AssistChip(
                        onClick = { controller.testConflictPolicy(DownloadConflictPolicy.REJECT) },
                        label = { Text("REJECT 拒绝") },
                    )
                    AssistChip(
                        onClick = { controller.testConflictPolicy(DownloadConflictPolicy.REUSE_EXISTING) },
                        label = { Text("REUSE 复用") },
                    )
                    AssistChip(
                        onClick = { controller.testConflictPolicy(DownloadConflictPolicy.REPLACE_EXISTING) },
                        label = { Text("REPLACE 替换") },
                    )
                }
                conflictResult?.let { ResultBanner(it) }
            }
        }

        item(key = "scenario-storage") {
            ScenarioSectionCard(
                title = "5. 快捷目录、MediaStore 与 SAF content://",
                subtitle = "一键演示 downloadToCache / Downloads / Pictures / Movies、MediaStore 查询与系统文档选择器。",
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AssistChip(
                        onClick = { controller.startQuickDirectoryDemo(TargetStorage.CACHE) },
                        label = { Text("Cache 缓存") },
                    )
                    AssistChip(
                        onClick = { controller.startQuickDirectoryDemo(TargetStorage.DOWNLOADS) },
                        label = { Text("MediaStore Downloads") },
                    )
                    AssistChip(
                        onClick = { controller.startQuickDirectoryDemo(TargetStorage.PICTURES) },
                        label = { Text("Pictures 封面图") },
                    )
                    AssistChip(
                        onClick = { controller.startQuickDirectoryDemo(TargetStorage.MOVIES) },
                        label = { Text("Movies 媒体") },
                    )
                    FilledTonalButton(onClick = onPickSafDocument) { Text("SAF 选择保存位置") }
                    OutlinedButton(onClick = controller::inspectMediaStoreDownloads) { Text("查询同名 MediaStore") }
                }
            }
        }

        item(key = "scenario-custom-composer") {
            ScenarioSectionCard(
                title = "6. 自定义请求 DSL 构建器（含镜像 / 请求头 / 系统约束）",
                subtitle = "输入外部 HTTPS 链接（留空则使用本地演示包），测试 mirrorUrls、header() 及 WorkManager 约束校验。",
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = form.url,
                        onValueChange = { form = form.copy(url = it) },
                        label = { Text("下载 URL（留空使用本地演示文件）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedTextField(
                            value = form.fileName,
                            onValueChange = { form = form.copy(fileName = it) },
                            label = { Text("文件名") },
                            singleLine = true,
                            modifier = Modifier.weight(1.3f),
                        )
                        OutlinedTextField(
                            value = form.tag,
                            onValueChange = { form = form.copy(tag = it) },
                            label = { Text("Tag") },
                            singleLine = true,
                            modifier = Modifier.weight(0.9f),
                        )
                    }
                    OutlinedTextField(
                        value = form.expectedSha256,
                        onValueChange = { form = form.copy(expectedSha256 = it) },
                        label = { Text("可选 expectedSha256（64 位十六进制）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = form.mirrorUrl,
                        onValueChange = { form = form.copy(mirrorUrl = it) },
                        label = { Text("可选镜像地址（HTTPS，需同时填写 SHA-256）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedTextField(
                            value = form.headerKey,
                            onValueChange = { form = form.copy(headerKey = it) },
                            label = { Text("Header 键") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = form.headerValue,
                            onValueChange = { form = form.copy(headerValue = it) },
                            label = { Text("Header 值") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        FilterChip(
                            selected = form.wifiOnly,
                            onClick = { form = form.copy(wifiOnly = !form.wifiOnly, unmeteredOnly = false) },
                            label = { Text("wifiOnly()") },
                        )
                        FilterChip(
                            selected = form.unmeteredOnly,
                            onClick = { form = form.copy(unmeteredOnly = !form.unmeteredOnly, wifiOnly = false) },
                            label = { Text("unmeteredOnly()") },
                        )
                        FilterChip(
                            selected = form.requiresCharging,
                            onClick = { form = form.copy(requiresCharging = !form.requiresCharging) },
                            label = { Text("充电时执行") },
                        )
                        FilterChip(
                            selected = form.requiresBatteryNotLow,
                            onClick = { form = form.copy(requiresBatteryNotLow = !form.requiresBatteryNotLow) },
                            label = { Text("电量充足") },
                        )
                    }

                    val hasConstraints = form.wifiOnly || form.unmeteredOnly || form.requiresCharging || form.requiresBatteryNotLow
                    if (hasConstraints && config.runtimeMode == DownloadRuntimeMode.IN_PROCESS) {
                        Text(
                            text = "提示：当前处于 IN_PROCESS 模式，提交系统约束将被库主动拒绝（可前往「引擎」页切换至 WORK_MANAGER 模式验证）。",
                            style = MaterialTheme.typography.bodySmall,
                            color = FlowColors.Amber,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("允许覆盖已有文件（overwriteExisting）", style = MaterialTheme.typography.bodySmall)
                        Switch(
                            checked = form.overwriteExisting,
                            onCheckedChange = { form = form.copy(overwriteExisting = it) },
                        )
                    }

                    Button(
                        onClick = {
                            controller.startCustomDownload(form)
                            onJumpToQueue()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("提交自定义下载任务") }
                }
            }
        }
    }
}

@Composable
private fun ScenarioSectionCard(
    title: String,
    subtitle: String,
    content: @Composable () -> Unit,
) {
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(text = title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            content()
        }
    }
}

@Composable
private fun ResultBanner(text: String) {
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(10.dp),
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
        )
    }
}
