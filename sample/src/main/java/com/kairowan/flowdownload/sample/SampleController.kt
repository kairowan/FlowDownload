package com.kairowan.flowdownload.sample

import android.content.Context
import android.net.Uri
import android.os.Build
import com.kairowan.flowdownload.DownloadHttpStack
import com.kairowan.flowdownload.DownloadResult
import com.kairowan.flowdownload.DownloadRuntimeMode
import com.kairowan.flowdownload.FlowDownload
import com.kairowan.flowdownload.FlowDownloadActionExecutionResult
import com.kairowan.flowdownload.FlowDownloadActionType
import com.kairowan.flowdownload.FlowDownloadActions
import com.kairowan.flowdownload.FlowDownloadClient
import com.kairowan.flowdownload.FlowDownloadConfig
import com.kairowan.flowdownload.FlowDownloadMediaStore
import com.kairowan.flowdownload.FlowDownloadNotificationConfig
import com.kairowan.flowdownload.download
import com.kairowan.flowdownload.downloadAndAwait
import com.kairowan.flowdownload.downloadToCache
import com.kairowan.flowdownload.downloadToDownloads
import com.kairowan.flowdownload.downloadToMovies
import com.kairowan.flowdownload.downloadToPictures
import com.kairowan.flowdownload.download.model.DownloadConflictPolicy
import com.kairowan.flowdownload.download.model.DownloadConstraints
import com.kairowan.flowdownload.download.model.DownloadEnqueueResult
import com.kairowan.flowdownload.download.model.DownloadEvent
import com.kairowan.flowdownload.download.model.DownloadId
import com.kairowan.flowdownload.download.model.DownloadNetworkType
import com.kairowan.flowdownload.download.model.DownloadRequest
import com.kairowan.flowdownload.download.model.DownloadSnapshot
import com.kairowan.flowdownload.download.model.DownloadSummary
import com.kairowan.flowdownload.groupProgress
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class QueueFilter(val label: String) {
    ALL("全部"),
    ACTIVE("进行中"),
    TERMINAL("已结束"),
    GROUP_PACK("资源包分组"),
}

enum class TargetStorage(val label: String) {
    APP_FILES("私有目录"),
    CACHE("应用缓存"),
    DOWNLOADS("Downloads"),
    PICTURES("Pictures"),
    MOVIES("Movies"),
}

data class CustomDownloadForm(
    val url: String = "",
    val fileName: String = "custom-asset.bin",
    val storage: TargetStorage = TargetStorage.APP_FILES,
    val tag: String = "custom",
    val group: String = "",
    val priority: Int = 50,
    val parallelism: Int = 1,
    val limitKiBPerSecond: Int = 0,
    val delaySeconds: Int = 0,
    val expectedSha256: String = "",
    val mirrorUrl: String = "",
    val headerKey: String = "",
    val headerValue: String = "",
    val overwriteExisting: Boolean = true,
    val wifiOnly: Boolean = false,
    val unmeteredOnly: Boolean = false,
    val requiresCharging: Boolean = false,
    val requiresBatteryNotLow: Boolean = false,
)

@OptIn(ExperimentalCoroutinesApi::class)
class SampleController(
    private val appContext: Context,
    val demoServer: LocalDemoServer,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _client = MutableStateFlow(FlowDownload.get(appContext))
    val client: StateFlow<FlowDownloadClient> = _client.asStateFlow()

    private val _config = MutableStateFlow(_client.value.config)
    val config: StateFlow<FlowDownloadConfig> = _config.asStateFlow()

    private val _spotlightTaskId = MutableStateFlow<DownloadId?>(null)
    val spotlightTaskId: StateFlow<DownloadId?> = _spotlightTaskId.asStateFlow()

    private val _bannerMessage = MutableStateFlow<String?>(null)
    val bannerMessage: StateFlow<String?> = _bannerMessage.asStateFlow()

    private val _awaitResultLabel = MutableStateFlow<String?>(null)
    val awaitResultLabel: StateFlow<String?> = _awaitResultLabel.asStateFlow()

    private val _conflictResultLabel = MutableStateFlow<String?>(null)
    val conflictResultLabel: StateFlow<String?> = _conflictResultLabel.asStateFlow()

    private val _pageInspectLabel = MutableStateFlow<String?>(null)
    val pageInspectLabel: StateFlow<String?> = _pageInspectLabel.asStateFlow()

    private val _speedHistory = MutableStateFlow(List(24) { 0L })
    val speedHistory: StateFlow<List<Long>> = _speedHistory.asStateFlow()

    val allDownloads: StateFlow<List<DownloadSnapshot>> = _client
        .flatMapLatest { it.observeAll() }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    val summary: StateFlow<DownloadSummary> = _client
        .flatMapLatest { it.observeSummary() }
        .stateIn(scope, SharingStarted.Eagerly, DownloadSummary.fromSnapshots(emptyList()))

    val packGroupDownloads: StateFlow<List<DownloadSnapshot>> = _client
        .flatMapLatest { it.observeByGroup(PACK_GROUP) }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    val packGroupProgress: StateFlow<Int?> = _client
        .flatMapLatest { it.groupProgress(PACK_GROUP) }
        .stateIn(scope, SharingStarted.Eagerly, null)

    val packGroupSummary: StateFlow<DownloadSummary> = _client
        .flatMapLatest { it.observeSummaryByGroup(PACK_GROUP) }
        .stateIn(scope, SharingStarted.Eagerly, DownloadSummary.fromSnapshots(emptyList()))

    init {
        scope.launch {
            _client.flatMapLatest { it.observeEvents() }.collect { event ->
                SampleDiagnostics.record(source = "EVENT", message = formatEvent(event))
            }
        }
        scope.launch {
            summary.collect { current ->
                val speed = current.runningBytesPerSecond ?: 0L
                val updated = (_speedHistory.value.drop(1) + speed)
                _speedHistory.value = updated
            }
        }
    }

    fun dismissBanner() {
        _bannerMessage.value = null
    }

    fun selectSpotlight(id: DownloadId?) {
        _spotlightTaskId.value = id
    }

    fun startStandardRangeDemo() = launchSafely("已启动 Range 断点续传示例，可随时暂停再继续") {
        val asset = demoServer.assetInfo(LocalDemoServer.STANDARD_PATH)
        val file = File(demoFilesDir(), "standard-${shortSuffix()}.bin")
        val task = _client.value.download(demoServer.urlFor(asset.path), file) {
            tag = "standard"
            priority = 60
            expectedSha256 = asset.sha256
            overwriteExisting = true
            header("X-Demo-Scenario", "range-resume")
        }
        _spotlightTaskId.value = task.id
    }

    fun startParallel4xDemo() = launchSafely("已启动 4 路分片并发下载 + SHA-256 校验") {
        val asset = demoServer.assetInfo(LocalDemoServer.PARALLEL_PATH)
        val file = File(demoFilesDir(), "parallel-4x-${shortSuffix()}.bin")
        val task = _client.value.download(demoServer.urlFor(asset.path), file) {
            tag = "parallel"
            priority = 90
            parallelism = 4
            expectedSha256 = asset.sha256
            overwriteExisting = true
        }
        _spotlightTaskId.value = task.id
    }

    fun startSha256MismatchDemo() = launchSafely("已提交故意错误 SHA-256 任务，等待校验拦截") {
        val asset = demoServer.assetInfo(LocalDemoServer.NOTE_PATH)
        val file = File(demoFilesDir(), "bad-sha-${shortSuffix()}.txt")
        val task = _client.value.download(demoServer.urlFor(asset.path), file) {
            tag = "integrity"
            expectedSha256 = LocalDemoServer.WRONG_SHA256
            overwriteExisting = true
            maxRetries = 0
        }
        _spotlightTaskId.value = task.id
    }

    fun startRateLimitedDemo(limitKiBPerSec: Int) = launchSafely("已启动限速任务（${limitKiBPerSec} KiB/s）") {
        val asset = demoServer.assetInfo(LocalDemoServer.THROTTLED_PATH)
        val file = File(demoFilesDir(), "throttled-${limitKiBPerSec}k-${shortSuffix()}.bin")
        val task = _client.value.download(demoServer.urlFor(asset.path), file) {
            tag = "throttle"
            limitBytesPerSecond = limitKiBPerSec.toLong() * 1024L
            expectedSha256 = asset.sha256
            overwriteExisting = true
        }
        _spotlightTaskId.value = task.id
    }

    fun startAutoRetryDemo() = launchSafely("已提交 503 + Retry-After 自动退避示例（前 2 次 503，第 3 次成功）") {
        val token = shortSuffix()
        val url = "${demoServer.urlFor(LocalDemoServer.FLAKY_PATH)}?run=$token"
        val asset = demoServer.assetInfo(LocalDemoServer.FLAKY_PATH)
        val file = File(demoFilesDir(), "auto-retry-$token.bin")
        val task = _client.value.download(url, file) {
            tag = "retry"
            maxRetries = 3
            expectedSha256 = asset.sha256
            overwriteExisting = true
        }
        _spotlightTaskId.value = task.id
    }

    fun startDelayedScheduleDemo(delaySeconds: Int = 5) = launchSafely("已预约 ${delaySeconds} 秒后自动启动下载") {
        val asset = demoServer.assetInfo(LocalDemoServer.DELAYED_PATH)
        val file = File(demoFilesDir(), "scheduled-${shortSuffix()}.bin")
        val task = _client.value.download(demoServer.urlFor(asset.path), file) {
            tag = "scheduled"
            startAtEpochMs = System.currentTimeMillis() + delaySeconds * 1000L
            expectedSha256 = asset.sha256
            overwriteExisting = true
        }
        _spotlightTaskId.value = task.id
    }

    fun startBatchPriorityGroupDemo() = launchSafely("已批量入队 4 个不同优先级任务（group = $PACK_GROUP）") {
        val suffix = shortSuffix()
        val items = listOf(
            Triple(LocalDemoServer.PACK_1_PATH, 10, "低优先级 · 核心包"),
            Triple(LocalDemoServer.PACK_2_PATH, 40, "中优先级 · 主题包"),
            Triple(LocalDemoServer.PACK_3_PATH, 80, "高优先级 · 音频包"),
            Triple(LocalDemoServer.PACK_4_PATH, 100, "最高优先级 · 高清贴图"),
        )
        val requests = items.mapIndexed { index, (path, priority, scene) ->
            val asset = demoServer.assetInfo(path)
            DownloadRequest(
                url = demoServer.urlFor(path),
                destination = File(demoFilesDir(), "pack-$suffix-${index + 1}-${asset.displayName}").absolutePath,
                displayName = "${asset.displayName} (P$priority)",
                tag = "batch-pack",
                group = PACK_GROUP,
                extras = mapOf("scene" to scene, "priorityTier" to "P$priority"),
                expectedSha256 = asset.sha256,
                overwriteExisting = true,
                priority = priority,
            )
        }
        val ids = _client.value.enqueue(requests)
        ids.lastOrNull()?.let { _spotlightTaskId.value = it }
    }

    fun startDownloadAndAwaitDemo() {
        _awaitResultLabel.value = "等待 downloadAndAwait(...) 返回中…"
        scope.launch {
            try {
                val asset = demoServer.assetInfo(LocalDemoServer.NOTE_PATH)
                val file = File(demoFilesDir(), "report-${shortSuffix()}.txt")
                val result = _client.value.downloadAndAwait(demoServer.urlFor(asset.path), file) {
                    tag = "await"
                    expectedSha256 = asset.sha256
                    overwriteExisting = true
                }
                _awaitResultLabel.value = when (result) {
                    is DownloadResult.Success -> {
                        _spotlightTaskId.value = result.snapshot.id
                        "DownloadResult.Success · ${result.snapshot.displayName} (${formatBytes(result.snapshot.bytesDownloaded)})"
                    }
                    is DownloadResult.Failure -> "DownloadResult.Failure · ${result.failure.message}"
                    DownloadResult.Cancelled -> "DownloadResult.Cancelled"
                    DownloadResult.Removed -> "DownloadResult.Removed"
                }
                _bannerMessage.value = "downloadAndAwait 完成：可点击报告卡片测试「打开 / 分享」"
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                _awaitResultLabel.value = "异常：${error.message}"
            }
        }
    }

    fun testConflictPolicy(policy: DownloadConflictPolicy) {
        scope.launch {
            try {
                val asset = demoServer.assetInfo(LocalDemoServer.CONFLICT_PATH)
                val sharedFile = File(demoFilesDir(), "shared-conflict-target.bin")
                val request = DownloadRequest(
                    url = demoServer.urlFor(asset.path),
                    destination = sharedFile.absolutePath,
                    displayName = "shared-conflict-target.bin",
                    tag = "conflict",
                    conflictPolicy = policy,
                    overwriteExisting = true,
                    expectedSha256 = asset.sha256,
                )
                val result = _client.value.enqueueDetailed(request)
                val summaryText = when (result) {
                    is DownloadEnqueueResult.Created ->
                        "Created · 新建任务 #${result.downloadId.value.take(8)}"
                    is DownloadEnqueueResult.ReusedExisting ->
                        "ReusedExisting · 复用活跃任务 #${result.downloadId.value.take(8)} (${statusLabel(result.existingSnapshot.status)})"
                    is DownloadEnqueueResult.ReplacedExisting ->
                        "ReplacedExisting · 替换旧任务 #${result.replacedDownloadId.value.take(8)} -> #${result.downloadId.value.take(8)}"
                }
                _conflictResultLabel.value = summaryText
                _spotlightTaskId.value = result.downloadId
                _bannerMessage.value = summaryText
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                val msg = "策略 ${policy.name} 拒绝入队：${error.message}"
                _conflictResultLabel.value = msg
                _bannerMessage.value = msg
            }
        }
    }

    fun startQuickDirectoryDemo(storage: TargetStorage) = launchSafely("已提交快捷目录下载（${storage.label}）") {
        val current = _client.value
        val suffix = shortSuffix()
        val task = when (storage) {
            TargetStorage.CACHE -> current.downloadToCache(
                demoServer.urlFor(LocalDemoServer.NOTE_PATH),
                "cache-note-$suffix.txt",
            )
            TargetStorage.DOWNLOADS -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val request = FlowDownloadMediaStore.downloads(
                        context = appContext,
                        url = demoServer.urlFor(LocalDemoServer.NOTE_PATH),
                        displayName = "flow-demo-$suffix.txt",
                        relativePath = "Download/FlowDownload",
                        mimeType = "text/plain",
                        tag = "mediastore",
                        overwriteExisting = true,
                    )
                    current.download(request)
                } else {
                    current.downloadToDownloads(
                        demoServer.urlFor(LocalDemoServer.NOTE_PATH),
                        "flow-demo-$suffix.txt",
                    )
                }
            }
            TargetStorage.PICTURES -> current.downloadToPictures(
                demoServer.urlFor(LocalDemoServer.IMAGE_PATH),
                "flow-cover-$suffix.png",
            )
            TargetStorage.MOVIES -> current.downloadToMovies(
                demoServer.urlFor(LocalDemoServer.STANDARD_PATH),
                "flow-preview-$suffix.mp4",
            )
            TargetStorage.APP_FILES -> current.download(
                demoServer.urlFor(LocalDemoServer.NOTE_PATH),
                File(demoFilesDir(), "files-note-$suffix.txt"),
            ) {
                tag = "files"
                overwriteExisting = true
            }
        }
        _spotlightTaskId.value = task.id
    }

    fun startSafContentUriDownload(uri: Uri) = launchSafely("已提交 SAF content:// 写入任务") {
        val asset = demoServer.assetInfo(LocalDemoServer.NOTE_PATH)
        val task = _client.value.download(demoServer.urlFor(asset.path), uri) {
            tag = "saf"
            expectedSha256 = asset.sha256
            overwriteExisting = true
        }
        _spotlightTaskId.value = task.id
    }

    fun startCustomDownload(form: CustomDownloadForm) = launchSafely("已提交自定义配置下载任务") {
        val url = form.url.trim().ifBlank { demoServer.urlFor(LocalDemoServer.STANDARD_PATH) }
        val safeName = form.fileName.trim().ifBlank { "custom-${shortSuffix()}.bin" }
        val networkType = when {
            form.wifiOnly -> DownloadNetworkType.WIFI
            form.unmeteredOnly -> DownloadNetworkType.UNMETERED
            else -> DownloadNetworkType.CONNECTED
        }
        val constraints = DownloadConstraints(
            networkType = networkType,
            requiresCharging = form.requiresCharging,
            requiresBatteryNotLow = form.requiresBatteryNotLow,
        )
        val file = when (form.storage) {
            TargetStorage.CACHE -> File(appContext.cacheDir, safeName)
            else -> File(demoFilesDir(), safeName)
        }
        val task = _client.value.download(url, file) {
            tag = form.tag.trim().takeIf(String::isNotBlank)
            group = form.group.trim().takeIf(String::isNotBlank)
            priority = form.priority
            parallelism = form.parallelism
            limitBytesPerSecond = form.limitKiBPerSecond.toLong() * 1024L
            startAtEpochMs = if (form.delaySeconds > 0) System.currentTimeMillis() + form.delaySeconds * 1000L else 0L
            expectedSha256 = form.expectedSha256.trim().takeIf(String::isNotBlank)
            mirrorUrls = form.mirrorUrl.trim().takeIf(String::isNotBlank)?.let(::listOf).orEmpty()
            overwriteExisting = form.overwriteExisting
            this.constraints = constraints
            if (form.headerKey.isNotBlank()) {
                header(form.headerKey.trim(), form.headerValue.trim())
            }
        }
        _spotlightTaskId.value = task.id
    }

    fun executeTaskAction(activityContext: Context, snapshot: DownloadSnapshot, action: FlowDownloadActionType) {
        scope.launch {
            try {
                val result = FlowDownloadActions.executeAction(
                    context = activityContext,
                    client = _client.value,
                    snapshot = snapshot,
                    actionType = action,
                    deletePartialFileOnCancel = true,
                )
                when (result) {
                    is FlowDownloadActionExecutionResult.CommandDispatched ->
                        _bannerMessage.value = "已执行：${actionLabel(action)}"
                    is FlowDownloadActionExecutionResult.ActivityStarted ->
                        _bannerMessage.value = "已调起系统应用：${actionLabel(action)}"
                    is FlowDownloadActionExecutionResult.Unsupported ->
                        _bannerMessage.value = "无法执行 ${actionLabel(action)}：${result.message ?: result.reason.name}"
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                _bannerMessage.value = "执行失败：${error.message}"
            }
        }
    }

    fun adjustPriority(id: DownloadId, newPriority: Int) = launchSafely("已更新优先级 -> P$newPriority") {
        _client.value.updatePriority(id, newPriority)
    }

    fun removeTask(id: DownloadId, deleteFinalFile: Boolean = false) = launchSafely("已移除任务记录") {
        _client.value.remove(id, deleteFinalFile = deleteFinalFile, deletePartialFile = true)
        if (_spotlightTaskId.value == id) _spotlightTaskId.value = null
    }

    fun pauseAll() = launchSafely("已暂停全部进行中任务") { _client.value.pauseAll() }
    fun resumeAll() = launchSafely("已继续全部已暂停任务") { _client.value.resumeAll() }
    fun cancelAll() = launchSafely("已取消全部活跃任务") { _client.value.cancelAll(deletePartialFiles = true) }
    fun retryAllFailed() = launchSafely("已重试全部可重试失败任务") { _client.value.retryAllFailed() }

    fun pausePackGroup() = launchSafely("已暂停 $PACK_GROUP 分组") { _client.value.pauseByGroup(PACK_GROUP) }
    fun resumePackGroup() = launchSafely("已继续 $PACK_GROUP 分组") { _client.value.resumeByGroup(PACK_GROUP) }
    fun cancelPackGroup() = launchSafely("已取消 $PACK_GROUP 分组") { _client.value.cancelByGroup(PACK_GROUP, true) }
    fun removePackGroup() = launchSafely("已移除 $PACK_GROUP 分组记录") { _client.value.removeByGroup(PACK_GROUP) }

    fun updateMaxConcurrency(count: Int) = launchSafely("进程内最大并发已调整为 $count") {
        _client.value.setMaxConcurrentDownloads(count)
        _config.value = _config.value.copy(maxConcurrentDownloads = count)
    }

    fun reconfigureRuntime(
        runtimeMode: DownloadRuntimeMode = _config.value.runtimeMode,
        httpStack: DownloadHttpStack = _config.value.httpStack,
        notificationsEnabled: Boolean = _config.value.notification.enabled,
        maxConcurrent: Int = _config.value.maxConcurrentDownloads,
    ) {
        val nextConfig = _config.value.copy(
            runtimeMode = runtimeMode,
            httpStack = httpStack,
            maxConcurrentDownloads = maxConcurrent,
            httpComponentFactoryClassName = SampleHttpComponentFactory::class.java.name,
            notification = FlowDownloadNotificationConfig(
                enabled = notificationsEnabled,
                showTerminalNotifications = notificationsEnabled,
                showControlActions = true,
                showTerminalActions = true,
                includeShareActionInTerminalActions = true,
            ),
        )
        val newClient = FlowDownload.initialize(
            context = appContext,
            config = nextConfig,
            httpComponentFactory = SampleHttpComponentFactory,
        )
        _client.value = newClient
        _config.value = nextConfig
        SampleDiagnostics.record(
            source = "CONFIG",
            message = "Reinitialized: mode=${runtimeMode.name}, stack=${httpStack.name}, concurrency=$maxConcurrent, notify=$notificationsEnabled",
        )
        _bannerMessage.value = "配置已生效：${runtimeMode.name} · ${httpStack.name}"
    }

    fun inspectFirstPage() {
        scope.launch {
            val page = _client.value.getPage(limit = 5, offset = 0)
            _pageInspectLabel.value = if (page.isEmpty()) {
                "getPage(limit=5, offset=0) -> 暂无记录"
            } else {
                "getPage(limit=5, offset=0) -> 返回 ${page.size} 条：" +
                    page.joinToString(" | ") { "${it.displayName ?: it.id.value.take(6)}(${statusLabel(it.status)})" }
            }
        }
    }

    fun clearTerminalRecords() = launchSafely("已清理所有终态记录（保留最终文件）") {
        _client.value.clearTerminalRecords(deleteFinalFiles = false, deletePartialFiles = true)
    }

    fun clearExpiredRecords() = launchAction {
        val before = System.currentTimeMillis() - 60_000L
        val count = _client.value.clearExpired(before)
        "clearExpired 清理了 $count 条过期记录（保留最终文件）"
    }

    fun clearOrphanedParts() = launchAction {
        val count = _client.value.clearOrphanedParts(System.currentTimeMillis())
        "clearOrphanedParts 清理了 $count 个孤立临时分片"
    }

    fun clearAllRecords() = launchSafely("已清空所有记录与临时分片") {
        _client.value.clearAllRecords(deleteFinalFiles = false, deletePartialFiles = true)
        _spotlightTaskId.value = null
    }

    fun inspectMediaStoreDownloads() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            _bannerMessage.value = "FlowDownloadMediaStore 便捷查询需要 Android 10 (API 29) 及以上"
            return
        }
        scope.launch {
            runCatching {
                FlowDownloadMediaStore.findExisting(
                    context = appContext,
                    collection = FlowDownloadMediaStore.Collection.DOWNLOADS,
                    displayName = "flow-demo.txt",
                    relativePath = "Download/FlowDownload",
                )
            }.onSuccess { uris ->
                _bannerMessage.value = "MediaStore 查询 Download/FlowDownload/flow-demo.txt：找到 ${uris.size} 条"
            }.onFailure { error ->
                _bannerMessage.value = "MediaStore 查询失败：${error.message}"
            }
        }
    }

    fun close() {
        scope.cancel()
    }

    private fun demoFilesDir(): File = File(appContext.filesDir, "sample-downloads").apply { mkdirs() }

    private fun shortSuffix(): String = UUID.randomUUID().toString().take(6)

    private fun launchSafely(successHint: String, block: suspend () -> Unit) {
        launchAction {
            block()
            successHint
        }
    }

    private fun launchAction(block: suspend () -> String) {
        scope.launch {
            try {
                _bannerMessage.value = block()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                _bannerMessage.value = "操作失败：${error.message ?: error::class.simpleName}"
            }
        }
    }

    private fun formatEvent(event: DownloadEvent): String {
        val id = event.downloadId.value.take(6)
        return when (event) {
            is DownloadEvent.Enqueued -> "Enqueued #$id (${event.snapshot.displayName})"
            is DownloadEvent.Started -> "Started #$id"
            is DownloadEvent.Progress -> "Progress #$id ${event.snapshot.progressPercent ?: 0}% (+${formatBytes(event.deltaBytes)})"
            is DownloadEvent.RetryWaiting -> "RetryWaiting #$id (${event.failure.message})"
            is DownloadEvent.Paused -> "Paused #$id"
            is DownloadEvent.Cancelled -> "Cancelled #$id"
            is DownloadEvent.Success -> "Success #$id (${formatBytes(event.snapshot.bytesDownloaded)})"
            is DownloadEvent.Failed -> "Failed #$id (${event.failure.message})"
            is DownloadEvent.PriorityChanged -> "PriorityChanged #$id ${event.previousPriority} -> ${event.currentPriority}"
            is DownloadEvent.Removed -> "Removed #$id"
        }
    }

    companion object {
        const val PACK_GROUP = "demo-pack"
    }
}
