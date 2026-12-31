<div align="center">

<img src="docs/assets/hero-banner.svg" alt="FlowDownload Hero Banner" width="100%" />

<p>
  <img src="https://img.shields.io/badge/Kotlin-2.3+-7F52FF?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin" />
  <img src="https://img.shields.io/badge/Android-API%2026+-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android API 26+" />
  <img src="https://img.shields.io/badge/Coroutines%20%26%20Flow-Reactive-006B58?style=flat-square" alt="Coroutines & Flow" />
  <img src="https://img.shields.io/badge/WorkManager-Background-0EA5E9?style=flat-square" alt="WorkManager" />
  <img src="https://img.shields.io/badge/Jetpack%20Compose-Optional-4F46E5?style=flat-square&logo=jetpackcompose&logoColor=white" alt="Jetpack Compose" />
  <a href="https://jitpack.io/#kairowan/FlowDownload"><img src="https://jitpack.io/v/kairowan/FlowDownload.svg" alt="JitPack" /></a>
</p>

**面向现代 Android 的纯 Kotlin + Coroutines + Flow 下载引擎**  
支持前台进程内优先级队列与 WorkManager 后台持久执行，开箱提供断点续传、多路分片、镜像容灾、SHA-256 校验、Keystore 加密存储与 Compose 响应式绑定。

[快速开始](#快速开始) · [核心能力](#核心能力矩阵) · [架构与状态流转](#架构与状态流转) · [Sample 全功能示例](#sample-全功能示例应用) · [宿主动作文档](docs/HOST_ACTIONS.md) · [变更记录](CHANGELOG.md)

</div>

---

## 动态能力演示

<p align="center">
  <img src="docs/assets/download-flow-demo.svg" alt="FlowDownload Live Capabilities Animation" width="100%" />
</p>

---

## 核心能力矩阵

| 分类 | 核心能力 | 关键 API / 特性 |
| --- | --- | --- |
| **极简接入** | 3 行启动、DSL 配置、挂起等待结果、Compose 扩展 | `client.download(...)`、`downloadAndAwait(...)`、`task.collectSnapshotAsState()` |
| **传输与容错** | Range 206 断点续传、1–8 路并发分片、HTTPS 镜像回退、单任务限速、401/403 同源刷新 | `parallelism`、`mirrorUrls`、`limitBytesPerSecond`、`FlowDownload.refreshUrl` |
| **调度与队列** | 进程内真实优先级调度、动态并发调整、定时预约、指数退避 + `Retry-After` | `priority`、`updatePriority`、`setMaxConcurrentDownloads`、`startAtEpochMs` |
| **后台与约束** | WorkManager 后台持久下载、系统网络/充电/电量/存储/空闲约束、前台通知 | `DownloadRuntimeMode.WORK_MANAGER`、`wifiOnly()`、`unmeteredOnly()` |
| **存储与安全** | File / MediaStore / SAF `content://` 写入、流式 SHA-256 校验、Keystore AES-GCM 加密 | `downloadToDownloads/Pictures/Movies/Cache`、`FlowDownloadMediaStore`、`expectedSha256` |
| **观测与运维** | 单任务/全量/Tag/Group/活跃/终态 Flow 观察、汇总统计、分组加权进度、分页与孤立分片清理 | `observeSummary()`、`groupProgress()`、`observeEvents()`、`getPage()`、`clearOrphanedParts()` |
| **宿主扩展** | OkHttp / Retrofit 双栈切换、自定义网络注入、自定义通知渲染、统一打开/安装/分享动作 | `FlowDownloadHttpComponentFactory`、`FlowDownloadNotificationRenderer`、`FlowDownloadActions` |

---

## 架构与状态流转

<p align="center">
  <img src="docs/assets/architecture.svg" alt="FlowDownload Architecture Diagram" width="100%" />
</p>

### 任务生命周期状态机

```mermaid
stateDiagram-v2
    [*] --> Queued: enqueue / download
    Queued --> Starting: 调度器分配名额
    Starting --> Running: HTTP 200 / 206 开始写入
    Running --> Paused: pause() / 进程中断自动暂停
    Queued --> Paused: pause()
    RetryWaiting --> Paused: pause()
    Paused --> Queued: resume()
    Running --> RetryWaiting: 408 / 429 / 5xx / 网络波动
    Starting --> RetryWaiting: 可重试异常 + Retry-After
    RetryWaiting --> Starting: 退避到期自动重试
    Running --> Success: 写入完成 + SHA-256 校验通过
    Running --> Failed: 不可重试错误 / 摘要不匹配 / 耗尽重试
    Failed --> Queued: retry() 手动重置本轮重试
    Queued --> Cancelled: cancel()
    Running --> Cancelled: cancel()
    Paused --> Cancelled: cancel()
    RetryWaiting --> Cancelled: cancel()
    Success --> [*]
    Cancelled --> [*]
```

---

## 模块依赖

### 方式一：通过 JitPack 引入（推荐）

在 `settings.gradle.kts` 中添加 JitPack 仓库：

```kotlin
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io")
    }
}
```

在模块的 `build.gradle.kts` 中添加依赖：

```kotlin
dependencies {
    // 核心下载引擎（不依赖 Compose）
    implementation("com.github.kairowan.FlowDownload:flowdownload:v1.0.0")

    // 可选：Jetpack Compose 响应式状态扩展（collectSnapshotAsState）
    implementation("com.github.kairowan.FlowDownload:flowdownload-compose:v1.0.0")
}
```

### 方式二：同工程源码模块依赖

```kotlin
dependencies {
    // 核心下载引擎（不依赖 Compose）
    implementation(project(":flowdownload"))

    // 可选：Jetpack Compose 响应式状态扩展（collectSnapshotAsState）
    implementation(project(":flowdownload-compose"))
}
```

> 最低支持 **Android 8.0 (API 26)**，包名与 Android namespace 均为 `com.kairowan.flowdownload`。发布版本标签与构建配置见 [jitpack.yml](jitpack.yml)。

---

## 快速开始

### 1. 三行发起下载并等待结果

默认使用 `OkHttp` 与进程内调度，首次调用 `FlowDownload.get(context)` 会自动初始化：

```kotlin
import com.kairowan.flowdownload.*
import java.io.File

val client = FlowDownload.get(applicationContext)
val task = client.download(url, File(filesDir, "downloads/demo.apk"))

// 只关心最终结果时，可直接挂起等待（取消等待协程不会中止下载）
val result = task.awaitResult()
when (result) {
    is DownloadResult.Success -> showFile(result.snapshot.destination)
    is DownloadResult.Failure -> showError(result.failure.message)
    DownloadResult.Cancelled -> showCancelled()
    DownloadResult.Removed -> hideTask()
}
```

> - 也可直接调用 `val snapshot = task.await()`：暂停或自动重试期间会继续等待，终态返回快照，记录移除返回 `null`。
> - 入队时的参数错误、路径冲突会由 `download()` 直接抛出异常。
> - 进度达到 100% 后可能仍处于 SHA-256 核验与落盘阶段，请始终以 `snapshot.status == DownloadStatus.Success` 判断成功。

### 2. 在页面或 Jetpack Compose 中绑定状态

```kotlin
// Jetpack Compose（引入 :flowdownload-compose）
import com.kairowan.flowdownload.compose.collectSnapshotAsState

val task = remember(client, downloadId) { client.task(downloadId) }
val snapshot by task.collectSnapshotAsState()
```

```kotlin
// View / ViewModel 收集进度与快照
viewModelScope.launch {
    task.progress.collect { percent -> renderProgress(percent) } // 未知总长时为 null
}
```

### 3. `DownloadTask` 常用速查

| 场景 | 调用 |
| --- | --- |
| 当前快照 / 持续状态流 / 一次性事件流 | `task.snapshot()`、`task.snapshots`、`task.events` |
| 暂停 / 继续 / 取消 / 手动重试 | `task.pause()`、`task.resume()`、`task.cancel(deletePartialFile)`、`task.retry()` |
| 动态调整队列优先级 | `task.updatePriority(100)` |
| 移除记录与临时文件（默认保留最终文件） | `task.remove()` |
| 用已有 ID 重建句柄（不会重复入队或自动恢复） | `client.task(id)` |

---

## 常用场景指南

### DSL 配置与快捷目录

`client.download(url, destination) { ... }` 与 `client.downloadAndAwait(url, destination) { ... }` 支持完整的配置 DSL；第二个参数兼容 `File`、路径字符串与 `content://` `Uri`（快捷入口默认 `overwriteExisting = false`）。

```kotlin
val result = client.downloadAndAwait(url, File(filesDir, "update.zip")) {
    tag = "upgrade"
    group = "assets"
    priority = 10
    maxRetries = 3
    limitBytesPerSecond = 2L * 1024 * 1024 // 单任务限速 2 MiB/s
    header("Authorization", "Bearer $token")
}
```

快捷目录入口（默认禁止覆盖，仅接收单个文件名）：

```kotlin
client.downloadToDownloads(url, "demo.zip")
client.downloadToPictures(imageUrl, "cover.jpg")
client.downloadToMovies(videoUrl, "preview.mp4")
client.downloadToCache(url, "asset.dat")
```

> 前 3 个入口在 API 29+ 自动使用 MediaStore，API 26–28 写入公共目录（宿主需自行申请权限）；`downloadToCache` 无需公共目录权限。取消或移除时，库仅清理本次创建且仍为空的 pending 条目。

### 多路分片、镜像回退、SHA-256 与定时调度

```kotlin
val task = client.download(url, file) {
    expectedSha256 = trustedSha256
    mirrorUrls = listOf("https://mirror-a.example.org/data.zip")
    parallelism = 4
    startAtEpochMs = System.currentTimeMillis() + 5_000L
}
```

- **完整性校验**：顺序传输边写边算 SHA-256；配置 `expectedSha256` 后校验通过才会落盘。删除已完成任务的目标文件前会校验提交摘要，避免误删已变更文件。
- **多路分片**：`parallelism` 默认 1、最高 8，要求可信 64 位十六进制 `expectedSha256`，且不与 `limitBytesPerSecond` 同时开启。先探测 `Range: bytes=0-0` 与强 `ETag`，不满足时安全回退单流。分片暂停后重新拉取区间并在完成后整文件校验。
- **镜像容灾**：最多 8 个 HTTPS 镜像，要求 `expectedSha256`。遇到超时、网络异常、404 或无等待指令的 5xx 时按顺序切换；切换时自动清空原站请求头（宿主拦截器仍应按域名隔离凭证）。
- **限速、测速与定时**：快照实时提供约 3 秒滑动窗口的 `bytesPerSecond` 与 `remainingTimeMillis`（ETA）；`startAtEpochMs` 在进程内模式要求进程存活，跨进程定时请使用 WorkManager 模式。
- **并发与重试**：`client.setMaxConcurrentDownloads(3)` 可运行时动态调整进程内并发上限（降低时等待已运行任务结束）。408、429 和 5xx 自动指数退避并尊重 `Retry-After`（取较晚值），手动 `retry()` 重新计算本轮次数。
- **日志与鉴权刷新**：`FlowDownload.logger = { event -> ... }` 输出不含敏感信息的脱敏事件名；`FlowDownload.refreshUrl = { id -> ... }` 可在 401/403 时提供一次同源 HTTPS 新链接（仅当次执行生效）。

---

## 队列观察、事件流与冲突策略

### 状态流与汇总观察

```kotlin
client.observeAll()                  // 全部任务快照列表
client.observeActive()               // 活跃任务（排队/连接/下载/暂停/退避）
client.observeTerminal()             // 终态任务（成功/失败/取消）
client.observeByTag("apk")           // 按业务标签观察
client.observeByGroup("upgrade")     // 按业务分组观察
client.observeByUrl(url)             // 按原始完整 URL 观察
client.observeByDestination(path)    // 按目标地址观察

client.observeSummary()              // 全局队列汇总（数量分布、活跃字节、总吞吐）
client.observeSummaryByTag("apk")    // 按标签汇总
client.observeSummaryByGroup("upgrade")
client.groupProgress("upgrade")      // 组内所有任务按字节加权总进度（0..100 或 null）
```

> 对应的挂起一次性读取 API：`get` / `getAll` / `getActive` / `getTerminal` / `getByTag` / `getByGroup` / `getByUrl` / `getByDestination` / `findByUrl` / `findByDestination` / `getSummary` / `getSummaryByTag` / `getSummaryByGroup` / `getPage(limit, offset)`。

### 一次性事件流（Toast / 埋点 / 动效触发）

`observeEvents()` / `task.events` 仅发射订阅之后的变化（不重放历史），包含：`Enqueued`、`Started`、`Progress`、`RetryWaiting`、`Paused`、`Cancelled`、`Success`、`Failed`、`PriorityChanged`、`Removed`。

```kotlin
viewModelScope.launch {
    client.observeEvents().collect { event ->
        when (event) {
            is DownloadEvent.RetryWaiting -> showRetryHint(event.nextAttemptAtEpochMs)
            is DownloadEvent.Success -> showSuccessToast(event.snapshot.displayName)
            is DownloadEvent.Failed -> reportError(event.failure)
            else -> Unit
        }
    }
}
```

### 目标冲突策略（`enqueueDetailed`）

当活跃任务已占用同一目标地址时，通过 `conflictPolicy` 精确控制行为：

- `DownloadConflictPolicy.REJECT`（默认）：拒绝入队并抛出异常
- `DownloadConflictPolicy.REUSE_EXISTING`：复用当前活跃任务
- `DownloadConflictPolicy.REPLACE_EXISTING`：暂停并替换旧任务（需新 ID）

```kotlin
when (val res = client.enqueueDetailed(request)) {
    is DownloadEnqueueResult.Created -> bind(res.downloadId)
    is DownloadEnqueueResult.ReusedExisting -> showAlreadyRunning(res.existingSnapshot)
    is DownloadEnqueueResult.ReplacedExisting -> logReplaced(res.replacedDownloadId)
}
```

---

## MediaStore、SAF 与系统约束

### MediaStore & SAF `content://`

```kotlin
// 1. 直接写入 SAF 选择的 content:// Uri
client.download(url, pickedDocumentUri) { overwriteExisting = true }

// 2. 通过 FlowDownloadMediaStore 预创建（API 29+）
val request = FlowDownloadMediaStore.downloads(
    context = applicationContext,
    url = url,
    displayName = "demo.apk",
    relativePath = "Download/FlowDownload",
    mimeType = "application/vnd.android.package-archive",
    tag = "apk",
    overwriteExisting = true,
)
client.enqueue(request)

// 3. 批量创建、查询与清理同名条目
val batch = FlowDownloadMediaStore.createRequests(applicationContext, specs)
val existing = FlowDownloadMediaStore.findExisting(
    context = applicationContext,
    collection = FlowDownloadMediaStore.Collection.DOWNLOADS,
    displayName = "demo.apk",
    relativePath = "Download/FlowDownload",
)
val deleted = FlowDownloadMediaStore.deleteExisting(
    context = applicationContext,
    collection = FlowDownloadMediaStore.Collection.DOWNLOADS,
    displayName = "demo.apk",
    relativePath = "Download/FlowDownload",
)
```

> - 本地文件默认使用隔离临时文件 `.flowdownload-<uuid>.part`，`content://` 目标先写入应用缓存支持断点续传，成功后发布至目标 `Uri`；覆盖已有内容前自动缓存备份并在发布失败时尝试回写。
> - 批量创建 `FlowDownloadMediaStore.createRequests(...)` 会自动拒绝重复目标组合；`DownloadRequest.contentUri(...)` 仍默认允许覆盖。

### WorkManager 后台持久与下载约束

```kotlin
FlowDownload.initialize(
    context = applicationContext,
    config = FlowDownloadConfig(
        runtimeMode = DownloadRuntimeMode.WORK_MANAGER,
        httpStack = DownloadHttpStack.OKHTTP, // 或 DownloadHttpStack.RETROFIT
        httpComponentFactoryClassName = HostDownloadHttpFactory::class.java.name,
        notification = FlowDownloadNotificationConfig(
            enabled = true,
            rendererClassName = HostDownloadNotificationRenderer::class.java.name,
        ),
    ),
)

client.download(url, file) {
    wifiOnly() // 或 unmeteredOnly() / 自定义 DownloadConstraints
    constraints = constraints.copy(
        requiresCharging = true,
        requiresBatteryNotLow = true,
        requiresStorageNotLow = true,
    )
}
```

> 支持网络类型 `CONNECTED` / `UNMETERED` / `WIFI`（API 28+ 系统 Wi-Fi 请求，API 26–27 联网约束 + 执行前校验）/ `NOT_ROAMING` / `METERED`，以及 `requiresCharging`、`requiresBatteryNotLow`、`requiresStorageNotLow`、`requiresDeviceIdle`。在 `IN_PROCESS` 模式下提交非默认约束会被主动拒绝，避免静默失效。

---

## 宿主扩展：网络栈、通知与动作

- **自定义网络组件**：实现 `FlowDownloadHttpComponentFactory` 并通过 `FlowDownload.installHttpComponentFactory(...)` 或 `httpComponentFactoryClassName` 注入自定义 `OkHttpClient` / `Retrofit`（统一鉴权、拦截器、Cookie、埋点）。`WORK_MANAGER` 模式下推荐使用 Kotlin `object` 或公开无参构造以便进程重建反射恢复。
- **自定义通知渲染**：实现 `FlowDownloadNotificationRenderer`，分别接管 `createForegroundInfo`（WorkManager 前台通知）、`showActiveNotification`（进程内活动通知）、`showTerminalNotification`（终态通知）与 `cancelNotification`。
- **统一宿主动作（打开 / 安装 / 分享 / 通知按钮）**：`FlowDownloadActions` 提供 `availableActionTypes`、`resolveActionSupport`、`executeAction`、`canRequestPackageInstalls`、`createManageUnknownSourcesIntent` 等完整能力，详见 **[docs/HOST_ACTIONS.md](docs/HOST_ACTIONS.md)**。

### 批量控制与运维清理速查

```kotlin
client.pauseAll(); client.pauseByTag("batch"); client.pauseByGroup("pack")
client.resumeAll(); client.resumeByTag("batch"); client.resumeByGroup("pack")
client.cancelAll(deletePartialFiles = true); client.cancelByTag("batch"); client.cancelByGroup("pack")
client.retryAllFailed(); client.retryByTag("batch"); client.retryByGroup("pack")

client.remove(id); client.remove(ids); client.removeByTag("batch"); client.removeByGroup("pack")
client.clearTerminalRecords(); client.clearTerminalRecordsByTag("batch"); client.clearTerminalRecordsByGroup("pack")
client.clearAllRecords(); client.clearExpired(beforeEpochMs); client.clearOrphanedParts(beforeEpochMs)
```

---

## Sample 全功能示例应用

`sample` 模块是一个**内置本地回环演示服务（`127.0.0.1`，完全离线可用）**的 Jetpack Compose 全功能演示应用，覆盖库内所有核心与高级特性，并配有流畅的 Material 3 动效体验：

| 标签页 | 包含功能与交互亮点 | 源码入口 |
| --- | --- | --- |
| **队列（Queue）** | 环形仪表盘动画、实时吞吐波形图（Canvas Sparkline）、流光扫过进度条、`task.collectSnapshotAsState()` 焦点卡片、`groupProgress` 分组进度卡片、优先级 `P+20` 动态调整、`FlowDownloadActions` 一键打开/分享、任务详情平滑展开与列表项重排动画 | [QueueScreen.kt](sample/src/main/java/com/kairowan/flowdownload/sample/ui/QueueScreen.kt) |
| **场景（Scenarios）** | 6 大交互实验室：① 标准 Range 206 续传 / 4 路分片 + SHA-256 / 错误摘要拦截；② 限速滑块 / 503 + `Retry-After` 倒计时自动恢复 / 定时预约；③ 批量 4 优先级队列（P10–P100）& `downloadAndAwait`；④ `enqueueDetailed` 冲突策略对比（REJECT / REUSE / REPLACE）；⑤ Cache / MediaStore / SAF `content://` 写入；⑥ 自定义 URL / Header / Mirror / WorkManager 约束构建器 | [ScenariosScreen.kt](sample/src/main/java/com/kairowan/flowdownload/sample/ui/ScenariosScreen.kt) |
| **引擎与日志（Lab）** | 运行时热切换 `IN_PROCESS` / `WORK_MANAGER` 与 `OKHTTP` / `RETROFIT`、并发滑块实时调用 `setMaxConcurrentDownloads`、通知开关与 Android 13+ 权限申请、APK 未知来源权限检测、`getPage` 分页探针、`clearExpired` / `clearOrphanedParts` 维护，以及 `observeEvents()` + `FlowDownload.logger` + HTTP 拦截器实时日志台 | [LabScreen.kt](sample/src/main/java/com/kairowan/flowdownload/sample/ui/LabScreen.kt) |

运行示例应用：

```sh
./gradlew :sample:assembleDebug
```

---

## 安全设计、数据库迁移与权限

- **Room v1 → v8 渐进升级**：v6 增加临时文件/队列索引并加密迁移旧请求头与含查询参数的 URL；v7 增加传输选项与文件提交摘要；v8 增加保留分片登记表。导出 Schema 位于 `flowdownload/schemas`。
- **Android Keystore + AES-GCM 加密**：请求头、镜像地址及含查询参数/片段/用户信息的完整 URL 均加密落盘，快照对外自动脱敏展示；按 URL 查询请传入原始完整链接。路径、标签、文件名、分组和 `extras` 为明文存储，请勿存放凭证。跨设备恢复无法读取密钥时受影响任务会安全失败并保留记录。
- **Android 13+ 通知权限**：库已声明 `POST_NOTIFICATIONS`，宿主在合适交互时机申请即可。未授权时默认渲染器跳过普通通知，WorkManager 前台服务通知不受影响。

---

## 模块结构

```text
FlowDownload/
├── flowdownload/           # 核心库（API、Room v8、调度器、OkHttp/Retrofit 引擎、Storage、Worker）
├── flowdownload-compose/   # 可选 Jetpack Compose 状态扩展（collectSnapshotAsState）
├── sample/                 # 离线可体验的全功能 Compose 演示应用 + LocalDemoServer
└── docs/                   # 宿主动作指南（HOST_ACTIONS.md）与动态 SVG 图示（assets/）
```

---

## 本地验证与发布

使用 JDK 17、Android SDK 36 及仓库自带的 Gradle Wrapper（SDK 路径通过 `local.properties` 或 `ANDROID_HOME` 指定）：

```sh
# 完整单元测试、公开 API ABI 校验、Lint 与 Sample Release（含 R8）验证
./gradlew check checkKotlinAbi :flowdownload:lintRelease :sample:assembleRelease

# 已连接 Android 设备时，验证真实 Android Keystore 与端到端下载
./gradlew :flowdownload:connectedDebugAndroidTest

# 发布到本地 Maven 仓库（输出至 build/repository，含 AAR / POM / Sources / Dokka）
./gradlew publishReleasePublicationToStagingRepository
```

- 本地制品坐标：`com.kairowan.flowdownload:flowdownload:1.0.0` 与 `com.kairowan.flowdownload:flowdownload-compose:1.0.0`（版本号在 `gradle.properties` 的 `VERSION_NAME` 中维护，支持 `-PVERSION_NAME=...` 覆盖）。
- 环境变量 `SIGNING_KEY`（ASCII 装甲 PGP 私钥）与 `SIGNING_PASSWORD` 配置后自动签名；未配置时生成未签名本地制品。
- 变更公开接口后请先审查差异，再用 `./gradlew updateKotlinAbi` 更新基线。
