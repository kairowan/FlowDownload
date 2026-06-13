# FlowDownload

`FlowDownload` 是一个纯 Kotlin + Coroutines + Flow 的 Android 下载库模块，支持前台进程内下载，也支持通过 `WorkManager` 在后台继续执行。

当前库已经内置：

- 队列入队、暂停、恢复、取消、重试
- 活跃目标地址冲突处理：拒绝、复用已有任务、替换已有任务
- 单任务查询、全量查询、按 URL / 目标地址 / 标签 / 分组查询、活跃/终态分组查询
- 队列汇总查询与 `Flow` 汇总观察
- 宿主可消费 `DownloadEvent` 事件流做自定义 UI、通知和埋点
- 批量暂停、批量恢复、批量取消、批量重试
- 批量入队与动态优先级更新
- Room 持久化状态与应用重启恢复
- `.part` 临时文件与 HTTP Range 断点续传
- SHA-256 校验
- 失败后的指数退避自动重试与 `RetryWaiting` 状态
- 进程内模式下基于 `priority` 的真实队列调度
- OkHttp 下载栈
- Retrofit 下载栈
- Uri / MediaStore / SAF 目标写入
- WorkManager 前台服务通知
- 宿主自定义 `OkHttpClient` / `Retrofit` 注入
- 宿主自定义通知渲染

## 模块依赖

如果是同工程模块依赖：

```kotlin
dependencies {
    implementation(project(":flowdownload"))
}
```

## 基础初始化

默认使用 `OkHttp + IN_PROCESS`：

```kotlin
FlowDownload.initialize(
    context = applicationContext,
    config = FlowDownloadConfig(),
)
```

基础下载示例：

```kotlin
val id = FlowDownload.get(applicationContext).enqueue(
    DownloadRequest(
        url = "https://example.com/files/demo.apk",
        destination = File(filesDir, "downloads/demo.apk").absolutePath,
        displayName = "demo.apk",
        tag = "apk",
        group = "upgrade",
        extras = mapOf(
            "scene" to "splash",
            "entry" to "auto-check",
        ),
        conflictPolicy = DownloadConflictPolicy.REJECT,
        overwriteExisting = true,
        maxRetries = 2,
        priority = 10,
    ),
)
```

## 宿主页面如何拿状态和进度

如果宿主有自己的下载列表页、详情页、进度条和成功失败提示，直接消费 `Flow<DownloadSnapshot>` 即可，不需要依赖库内置 UI。

观察单任务状态：

```kotlin
FlowDownload.get(applicationContext)
    .observe(id)
```

观察全部任务：

```kotlin
FlowDownload.get(applicationContext)
    .observeAll()
```

按标签和分组观察：

```kotlin
FlowDownload.get(applicationContext)
    .observeByTag("apk")

FlowDownload.get(applicationContext)
    .observeByGroup("upgrade")
```

```kotlin
FlowDownload.get(applicationContext)
    .observeSummaryByTag("apk")

FlowDownload.get(applicationContext)
    .observeSummaryByGroup("upgrade")
```

按 URL 和目标地址观察：

```kotlin
FlowDownload.get(applicationContext)
    .observeByUrl("https://example.com/files/demo.apk")

FlowDownload.get(applicationContext)
    .observeByDestination(File(filesDir, "downloads/demo.apk").absolutePath)
```

一次性读取快照：

```kotlin
val client = FlowDownload.get(applicationContext)

val snapshot = client.get(id)
val allSnapshots = client.getAll()
val urlSnapshots = client.getByUrl("https://example.com/files/demo.apk")
val destinationSnapshots = client.getByDestination(
    File(filesDir, "downloads/demo.apk").absolutePath,
)
val tagSnapshots = client.getByTag("apk")
val groupSnapshots = client.getByGroup("upgrade")
val latestByUrl = client.findByUrl("https://example.com/files/demo.apk")
val latestByDestination = client.findByDestination(
    File(filesDir, "downloads/demo.apk").absolutePath,
)
val activeSnapshots = client.getActive()
val terminalSnapshots = client.getTerminal()
val summary = client.getSummary()
val tagSummary = client.getSummaryByTag("apk")
val groupSummary = client.getSummaryByGroup("upgrade")
```

典型页面渲染方式：

```kotlin
viewModelScope.launch {
    FlowDownload.get(applicationContext)
        .observe(id)
        .filterNotNull()
        .collect { snapshot ->
            progressBar.progress = snapshot.progressPercent ?: 0

            when (val status = snapshot.status) {
                is DownloadStatus.Queued -> showQueued()
                is DownloadStatus.Starting -> showStarting()
                is DownloadStatus.Running -> {
                    showRunning(
                        downloaded = snapshot.bytesDownloaded,
                        total = snapshot.totalBytes,
                        fraction = snapshot.progressFraction,
                    )
                }

                is DownloadStatus.Paused -> showPaused()
                is DownloadStatus.Success -> showSuccess()
                is DownloadStatus.Cancelled -> showCancelled()
                is DownloadStatus.RetryWaiting -> showRetryWaiting(status.nextAttemptAtEpochMs)
                is DownloadStatus.Failed -> showFailed(status.failure.message)
            }
        }
}
```

如果宿主需要“一次性事件”而不是持续状态，比如成功弹 Toast、失败弹窗、埋点上报、驱动你自己的下载通知 UI，可以直接消费 `DownloadEvent`：

```kotlin
viewModelScope.launch {
    val client = FlowDownload.get(applicationContext)

    client.observeEvents(id).collect { event ->
        when (event) {
            is DownloadEvent.Enqueued -> logQueued(event.snapshot.id)
            is DownloadEvent.Started -> showStartHint()
            is DownloadEvent.Progress -> {
                renderProgress(
                    downloaded = event.snapshot.bytesDownloaded,
                    total = event.snapshot.totalBytes,
                )
            }

            is DownloadEvent.RetryWaiting -> showRetryHint(event.nextAttemptAtEpochMs)
            is DownloadEvent.Paused -> showPausedHint()
            is DownloadEvent.Cancelled -> showCancelledHint()
            is DownloadEvent.Success -> showSuccessHint()
            is DownloadEvent.Failed -> showFailedHint(event.failure.message)
            is DownloadEvent.PriorityChanged -> syncPriorityBadge(event.currentPriority)
            is DownloadEvent.Removed -> removeDownloadCard(event.snapshot.id)
        }
    }
}
```

当前事件流会发出这些一次性事件：

- `Enqueued`
- `Started`
- `Progress`
- `RetryWaiting`
- `Paused`
- `Cancelled`
- `Success`
- `Failed`
- `PriorityChanged`
- `Removed`

页面通常会直接用到这些字段：

- `snapshot.status`：判断成功、失败、暂停、取消、等待重试等状态
- `snapshot.bytesDownloaded` / `snapshot.totalBytes`：渲染字节级进度
- `snapshot.progressPercent` / `snapshot.progressFraction`：绑定进度条
- `snapshot.mimeType`：用于渲染文件类型、打开 Intent 或分享逻辑
- `snapshot.createdAtEpochMs` / `snapshot.updatedAtEpochMs`：用于排序、时间显示和列表历史
- `snapshot.retryCount` / `snapshot.maxRetries` / `snapshot.nextAttemptAtEpochMs`：渲染重试信息
- `snapshot.tag` / `snapshot.group` / `snapshot.extras`：做业务归类和页面筛选
- `snapshot.expectedSha256` / `snapshot.overwriteExisting`：用于展示任务策略和校验信息
- `snapshot.canPause` / `snapshot.canResume` / `snapshot.canCancel` / `snapshot.canRetry`：控制操作按钮

## 重复入队与目标冲突

当宿主多次对同一个目标地址发起下载时，可以通过 `conflictPolicy` 控制行为：

- `DownloadConflictPolicy.REJECT`
- `DownloadConflictPolicy.REUSE_EXISTING`
- `DownloadConflictPolicy.REPLACE_EXISTING`

如果你继续使用原来的 `enqueue(...)`，当策略为 `REUSE_EXISTING` 时，它会直接返回已有任务的 `DownloadId`。

如果宿主需要知道本次到底是“新建任务”、“复用旧任务”还是“替换旧任务”，可以改用 `enqueueDetailed(...)`：

```kotlin
val result = FlowDownload.get(applicationContext).enqueueDetailed(
    DownloadRequest(
        url = "https://example.com/files/demo.apk",
        destination = File(filesDir, "downloads/demo.apk").absolutePath,
        conflictPolicy = DownloadConflictPolicy.REUSE_EXISTING,
        overwriteExisting = true,
    ),
)

when (result) {
    is DownloadEnqueueResult.Created -> bindDownload(result.downloadId)
    is DownloadEnqueueResult.ReusedExisting -> {
        bindDownload(result.downloadId)
        showAlreadyDownloadingHint(result.existingSnapshot.displayName)
    }

    is DownloadEnqueueResult.ReplacedExisting -> {
        bindDownload(result.downloadId)
        logReplaced(result.replacedDownloadId)
    }
}
```

这组策略当前解决的是“活跃任务已经占用了同一目标地址”的冲突；如果目标文件已经存在，是否允许覆盖仍然由 `overwriteExisting` 控制。

## 业务标识能力

当前请求支持以下业务标识字段：

- `tag`：适合同类型任务聚合，例如 `apk`、`image`、`video`
- `group`：适合同一业务批次分组，例如 `upgrade`、`album-sync`
- `extras`：适合放宿主自定义元数据，例如来源页面、埋点场景、业务 ID

示例：

```kotlin
DownloadRequest(
    url = "https://example.com/album/a.jpg",
    destination = File(filesDir, "images/a.jpg").absolutePath,
    tag = "image",
    group = "album-sync",
    extras = mapOf(
        "albumId" to "9527",
        "fromPage" to "gallery",
    ),
)
```

## Uri / MediaStore / SAF 目标

除了文件路径，当前版本也支持直接写入 `content://` 目标，包括 MediaStore 和用户通过 SAF 选择得到的 `Uri`。

如果宿主只是已经拿到了一个现成的 `Uri`，可以继续直接用 `DownloadRequest.contentUri(...)`：

```kotlin
val downloadUri: Uri = pickedDocumentUri

val id = FlowDownload.get(applicationContext).enqueue(
    DownloadRequest.contentUri(
        url = "https://example.com/files/demo.apk",
        destinationUri = downloadUri,
        displayName = "demo.apk",
        tag = "apk",
        group = "picked-target",
        overwriteExisting = true,
    ),
)
```

如果宿主想直接让库帮你创建 MediaStore 目标，而不是自己写 `ContentResolver.insert(...)`，现在可以使用 `FlowDownloadMediaStore`：

```kotlin
val request = FlowDownloadMediaStore.downloads(
    context = applicationContext,
    url = "https://example.com/files/demo.apk",
    displayName = "demo.apk",
    relativePath = "Download/FlowDownload",
    mimeType = "application/vnd.android.package-archive",
    tag = "apk",
    group = "media-store",
    overwriteExisting = true,
)

FlowDownload.get(applicationContext).enqueue(request)
```

也支持图片、视频、音频集合：

```kotlin
val imageRequest = FlowDownloadMediaStore.images(
    context = applicationContext,
    url = "https://example.com/image/banner.webp",
    displayName = "banner.webp",
    relativePath = "Pictures/FlowDownload",
    mimeType = "image/webp",
)
```

如果宿主需要一次性为多个 MediaStore 目标创建下载请求，可以使用 `createRequests(...)`：

```kotlin
val requests = FlowDownloadMediaStore.createRequests(
    context = applicationContext,
    specs = listOf(
        FlowDownloadMediaStore.RequestSpec(
            url = "https://example.com/image/a.webp",
            displayName = "a.webp",
            collection = FlowDownloadMediaStore.Collection.IMAGES,
            relativePath = "Pictures/FlowDownload",
            mimeType = "image/webp",
            tag = "album",
        ),
        FlowDownloadMediaStore.RequestSpec(
            url = "https://example.com/video/b.mp4",
            displayName = "b.mp4",
            collection = FlowDownloadMediaStore.Collection.VIDEOS,
            relativePath = "Movies/FlowDownload",
            mimeType = "video/mp4",
            tag = "album",
        ),
    ),
)

FlowDownload.get(applicationContext).enqueue(requests)
```

如果宿主在入队前想先查询或清理某个 MediaStore 目录下的同名条目，也可以直接使用辅助 API：

```kotlin
val existingUris = FlowDownloadMediaStore.findExisting(
    context = applicationContext,
    collection = FlowDownloadMediaStore.Collection.DOWNLOADS,
    displayName = "demo.apk",
    relativePath = "Download/FlowDownload",
)

val deletedCount = FlowDownloadMediaStore.deleteExisting(
    context = applicationContext,
    collection = FlowDownloadMediaStore.Collection.DOWNLOADS,
    displayName = "demo.apk",
    relativePath = "Download/FlowDownload",
)
```

说明：

- 对于文件路径目标，库仍然使用“最终文件 + 同名 `.part` 临时文件”的落盘模式
- 对于 `content://` 目标，库会先下载到应用缓存中的临时文件，支持断点续传后，再在成功时写入目标 `Uri`
- `FlowDownloadMediaStore` 会先预创建一个 MediaStore `content://` 目标，并在下载成功后自动把对应条目标记为非 pending
- `FlowDownloadMediaStore.createRequests(...)` 会在批量请求里拒绝重复的目标组合，避免同一批次内生成多个相同 MediaStore 目标
- `FlowDownloadMediaStore` 的便捷 builder 当前要求 Android 10（API 29）及以上；更低版本请继续传入宿主自己创建好的文件路径或 `content://` 目标
- 如果宿主想自行约束临时文件位置，可以通过 `tempFilePath` 指定自定义临时文件路径
- 对于 SAF 目标，宿主需要自行持有并管理对应 `Uri` 的读写权限或持久化权限

## 下载约束

`DownloadRequest` 支持按任务声明约束条件：

```kotlin
DownloadRequest(
    url = "https://example.com/files/big.zip",
    destination = File(filesDir, "downloads/big.zip").absolutePath,
    constraints = DownloadConstraints(
        networkType = DownloadNetworkType.UNMETERED,
        requiresCharging = true,
        requiresBatteryNotLow = true,
    ),
)
```

当前约束字段包括：

- `networkType = CONNECTED`
- `networkType = UNMETERED`
- `networkType = NOT_ROAMING`
- `networkType = METERED`
- `requiresCharging`
- `requiresBatteryNotLow`
- `requiresStorageNotLow`
- `requiresDeviceIdle`

注意：

- 这些约束依赖系统调度器能力，当前要求 `runtimeMode = DownloadRuntimeMode.WORK_MANAGER`
- 如果你在 `IN_PROCESS` 模式下提交了非默认约束，库会直接拒绝入队，避免宿主误以为约束已生效

## 切换下载栈

### OkHttp

```kotlin
FlowDownload.initialize(
    context = applicationContext,
    config = FlowDownloadConfig(
        httpStack = DownloadHttpStack.OKHTTP,
    ),
)
```

### Retrofit

```kotlin
FlowDownload.initialize(
    context = applicationContext,
    config = FlowDownloadConfig(
        httpStack = DownloadHttpStack.RETROFIT,
    ),
)
```

`Retrofit` 模式仍然复用同一套 `OkHttpClient`，因此认证、Cookie、拦截器等策略可以保持一致。

## 宿主注入网络组件

如果宿主需要统一加鉴权、刷新 token、共享 Cookie、接入埋点，可以实现 `FlowDownloadHttpComponentFactory`。

```kotlin
object HostDownloadHttpFactory : FlowDownloadHttpComponentFactory {
    override fun createOkHttpClient(
        config: FlowDownloadConfig,
        builder: OkHttpClient.Builder,
    ): OkHttpClient {
        return builder
            .addInterceptor(AuthHeaderInterceptor())
            .build()
    }

    override fun createRetrofit(
        config: FlowDownloadConfig,
        okHttpClient: OkHttpClient,
        builder: Retrofit.Builder,
    ): Retrofit {
        return builder
            .client(okHttpClient)
            .build()
    }
}
```

进程内直接安装：

```kotlin
FlowDownload.installHttpComponentFactory(HostDownloadHttpFactory)
```

然后初始化：

```kotlin
FlowDownload.initialize(
    context = applicationContext,
    config = FlowDownloadConfig(
        httpStack = DownloadHttpStack.RETROFIT,
    ),
)
```

## 宿主自定义通知渲染

如果宿主已经有自己的通知样式，不想使用库默认通知，可以实现 `FlowDownloadNotificationRenderer`，接管前台通知、进程内活动通知、终态通知和通知取消逻辑。

```kotlin
object HostDownloadNotificationRenderer : FlowDownloadNotificationRenderer {
    override fun createForegroundInfo(
        context: Context,
        config: FlowDownloadNotificationConfig,
        snapshot: DownloadSnapshot,
    ): ForegroundInfo {
        val notification = NotificationCompat.Builder(context, config.channelId)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(snapshot.displayName ?: "下载中")
            .setContentText("${snapshot.progressPercent ?: 0}%")
            .setProgress(100, snapshot.progressPercent ?: 0, snapshot.totalBytes == null)
            .build()
        return ForegroundInfo(snapshot.id.value.hashCode(), notification)
    }

    override fun showActiveNotification(
        context: Context,
        config: FlowDownloadNotificationConfig,
        snapshot: DownloadSnapshot,
    ) {
        // 这里渲染 IN_PROCESS 模式下的活动通知
    }

    override fun showTerminalNotification(
        context: Context,
        config: FlowDownloadNotificationConfig,
        snapshot: DownloadSnapshot,
    ) {
        // 这里渲染宿主自己的成功/失败通知
    }

    override fun cancelNotification(
        context: Context,
        config: FlowDownloadNotificationConfig,
        downloadId: DownloadId,
    ) {
        NotificationManagerCompat.from(context).cancel(downloadId.value.hashCode())
    }
}
```

进程内直接安装：

```kotlin
FlowDownload.installNotificationRenderer(HostDownloadNotificationRenderer)
```

或者在初始化时传入：

```kotlin
FlowDownload.initialize(
    context = applicationContext,
    config = FlowDownloadConfig(),
    notificationRenderer = HostDownloadNotificationRenderer,
)
```

补充说明：

- 如果你只是要做宿主页面自己的下载卡片、弹窗、进度条、埋点，优先消费 `observe(...)` / `observeAll()` / `observeEvents()` 即可
- 如果你启用了 `FlowDownloadNotificationConfig.enabled = true`，现在 `IN_PROCESS` 和 `WORK_MANAGER` 两种模式都会自动驱动系统通知
- `createForegroundInfo(...)` 主要服务 `WORK_MANAGER` 前台通知；`showActiveNotification(...)` 主要服务 `IN_PROCESS` 活动通知
- 如果你启用了 `WorkManager` 持久后台下载，Android 前台服务仍然需要通知，此时建议通过 `FlowDownloadNotificationRenderer` 接管系统通知渲染

如果你使用 `WorkManager`，并且希望在进程被系统回收后仍然恢复宿主自己的通知渲染器，建议把类名配置进去：

```kotlin
FlowDownload.initialize(
    context = applicationContext,
    config = FlowDownloadConfig(
        runtimeMode = DownloadRuntimeMode.WORK_MANAGER,
        notification = FlowDownloadNotificationConfig(
            rendererClassName = HostDownloadNotificationRenderer::class.java.name,
        ),
    ),
)
```

## 后台持久下载

如果任务需要在页面退出或进程回收后继续运行，建议启用 `WorkManager` 模式。

```kotlin
FlowDownload.initialize(
    context = applicationContext,
    config = FlowDownloadConfig(
        runtimeMode = DownloadRuntimeMode.WORK_MANAGER,
        httpStack = DownloadHttpStack.OKHTTP,
        httpComponentFactoryClassName = HostDownloadHttpFactory::class.java.name,
        notification = FlowDownloadNotificationConfig(
            rendererClassName = HostDownloadNotificationRenderer::class.java.name,
        ),
    ),
)
```

注意：

- `WORK_MANAGER` 模式下，建议 `httpComponentFactoryClassName` 指向一个可反射恢复的类
- 推荐使用 Kotlin `object` 单例，或者提供公开无参构造
- 如果后台任务要复用鉴权链路，不要只在界面层临时创建下载客户端

## 常用命令

```kotlin
val client = FlowDownload.get(applicationContext)

client.enqueue(
    listOf(
        DownloadRequest(
            url = "https://example.com/a.bin",
            destination = File(filesDir, "downloads/a.bin").absolutePath,
            tag = "batch",
            group = "task-group-1",
        ),
        DownloadRequest(
            url = "https://example.com/b.bin",
            destination = File(filesDir, "downloads/b.bin").absolutePath,
            tag = "batch",
            group = "task-group-1",
        ),
    ),
)

client.pause(id)
client.pauseAll()
client.pauseByTag("batch")
client.pauseByGroup("task-group-1")
client.resume(id)
client.resumeAll()
client.resumeByTag("batch")
client.resumeByGroup("task-group-1")
client.cancel(id, deletePartialFile = true)
client.cancelAll(deletePartialFiles = true)
client.cancelByTag("batch", deletePartialFiles = true)
client.cancelByGroup("task-group-1", deletePartialFiles = true)
client.retry(id)
client.retryAllFailed()
client.retryByTag("batch")
client.retryByGroup("task-group-1")
client.updatePriority(id, priority = 100)
client.remove(id, deleteFinalFile = false, deletePartialFile = true)
client.remove(listOf(id1, id2), deleteFinalFile = false, deletePartialFile = true)
client.removeByTag("batch", deleteFinalFiles = false, deletePartialFiles = true)
client.removeByGroup("task-group-1", deleteFinalFiles = false, deletePartialFiles = true)
client.clearTerminalRecords(deleteFinalFiles = false, deletePartialFiles = true)
client.clearTerminalRecordsByTag("batch", deleteFinalFiles = false, deletePartialFiles = true)
client.clearTerminalRecordsByGroup("task-group-1", deleteFinalFiles = false, deletePartialFiles = true)
client.clearAllRecords(deleteFinalFiles = false, deletePartialFiles = true)
client.clearAllRecordsByTag("batch", deleteFinalFiles = false, deletePartialFiles = true)
client.clearAllRecordsByGroup("task-group-1", deleteFinalFiles = false, deletePartialFiles = true)
```

如果任务进入 `RetryWaiting`，宿主仍然可以正常：

- `pause(id)` 暂停自动重试
- `cancel(id)` 取消等待中的任务
- 通过 `observe(id)` / `observeAll()` 读取 `nextAttemptAtEpochMs`

## 状态辅助字段

`DownloadSnapshot` 当前额外提供：

- `isTerminal`
- `isActiveLike`
- `canPause`
- `canResume`
- `canCancel`
- `canRetry`
- `remainingRetries`
- `progressFraction`

`DownloadSummary` 当前提供：

- `totalCount`
- `activeCount`
- `terminalCount`
- `queuedCount`
- `retryWaitingCount`
- `runningCount`
- `pausedCount`
- `successCount`
- `failedCount`
- `cancelledCount`
- `activeBytesDownloaded`
- `activeKnownTotalBytes`
- `runningBytesPerSecond`

## 当前模块结构

- `com.example.flowdownload`：对外入口与配置
- `download/model`：请求、快照、状态、失败模型、约束模型
- `download/data`：仓库、调度器、Room 存储
- `download/network`：OkHttp / Retrofit 下载引擎
- `download/storage`：文件路径与 Uri 目标落盘抽象
- `download/worker`：WorkManager 后台执行与通知
