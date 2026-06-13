# Host Actions

`FlowDownload` 现在补了一层宿主动作辅助 API，目标是让业务方在“自定义下载页面”和“自定义通知渲染”里复用同一套动作判断与 `Intent` 构建逻辑。

## 1. 获取当前该展示哪些动作

```kotlin
val actionTypes = FlowDownloadActions.availableActionTypes(snapshot)
```

常见返回结果：

- 运行中任务：`PAUSE`、`CANCEL`
- 已暂停任务：`RESUME`、`CANCEL`
- 可重试失败任务：`RETRY`
- 普通文件下载成功：`OPEN`、`SHARE`
- APK 下载成功：`INSTALL`、`SHARE`

如果宿主只想拿控制类动作，可以使用：

```kotlin
val controlActions = FlowDownloadActions.availableControlActions(snapshot)
```

如果宿主只想拿成功后的文件动作，可以使用：

```kotlin
val fileActions = FlowDownloadActions.availableFileActions(snapshot)
```

## 2. 页面点击时直接构建文件动作 Intent

```kotlin
when (actionType) {
    FlowDownloadActionType.PAUSE -> client.pause(snapshot.id)
    FlowDownloadActionType.RESUME -> client.resume(snapshot.id)
    FlowDownloadActionType.CANCEL -> client.cancel(snapshot.id, deletePartialFile = false)
    FlowDownloadActionType.RETRY -> client.retry(snapshot.id)
    FlowDownloadActionType.OPEN,
    FlowDownloadActionType.INSTALL,
    FlowDownloadActionType.SHARE -> {
        val intent = FlowDownloadActions.createFileActionIntent(
            context = applicationContext,
            snapshot = snapshot,
            actionType = actionType,
        ) ?: return
        startActivity(intent)
    }
}
```

## 3. 直接拿“已经解析好的终态动作”

如果宿主希望渲染底部操作区、成功卡片按钮、弹窗操作项，也可以直接拿完整动作对象：

```kotlin
val terminalActions = FlowDownloadActions.resolveTerminalActions(
    context = applicationContext,
    snapshot = snapshot,
)

terminalActions.forEach { action ->
    when (action.type) {
        FlowDownloadActionType.INSTALL -> renderInstall(action.intent)
        FlowDownloadActionType.OPEN -> renderOpen(action.intent)
        FlowDownloadActionType.SHARE -> renderShare(action.intent)
        else -> Unit
    }
}
```

`FlowDownloadResolvedAction` 会带上：

- `type`
- `uri`
- `mimeType`
- `intent`

## 4. 自定义通知里复用 PendingIntent

```kotlin
object HostDownloadNotificationRenderer : FlowDownloadNotificationRenderer {
    override fun createForegroundInfo(
        context: Context,
        config: FlowDownloadNotificationConfig,
        snapshot: DownloadSnapshot,
    ): ForegroundInfo {
        val contentIntent = FlowDownloadActions.createPrimaryFileActionPendingIntent(
            context = context,
            snapshot = snapshot,
        )

        val notification = NotificationCompat.Builder(context, config.channelId)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(snapshot.displayName ?: "download")
            .setContentText("${snapshot.progressPercent ?: 0}%")
            .setProgress(100, snapshot.progressPercent ?: 0, snapshot.totalBytes == null)
            .setContentIntent(contentIntent)
            .build()

        return ForegroundInfo(snapshot.id.value.hashCode(), notification)
    }

    override fun showTerminalNotification(
        context: Context,
        config: FlowDownloadNotificationConfig,
        snapshot: DownloadSnapshot,
    ) = Unit

    override fun cancelNotification(
        context: Context,
        config: FlowDownloadNotificationConfig,
        downloadId: DownloadId,
    ) = Unit
}
```

默认通知渲染器也已经接上了主动作：

- 普通文件成功后，点击默认通知会直接打开文件
- APK 成功后，点击默认通知会直接进入安装流程

## 5. Uri 解析策略

库新增了 `FlowDownloadUriResolver`：

```kotlin
fun interface FlowDownloadUriResolver {
    fun resolve(context: Context, snapshot: DownloadSnapshot): Uri
}
```

默认实现 `DefaultFlowDownloadUriResolver` 的策略是：

- 如果目标本身就是 `content://`，直接复用
- 如果目标是文件路径，走库内置 `FileProvider`

宿主如果有自己的 Provider 或者下载目录不在默认 `FileProvider` 范围内，可以自定义：

```kotlin
object HostDownloadUriResolver : FlowDownloadUriResolver {
    override fun resolve(
        context: Context,
        snapshot: DownloadSnapshot,
    ): Uri {
        return MyFileProvider.createUri(context, File(snapshot.destination))
    }
}
```

然后传给：

```kotlin
FlowDownloadActions.resolveTerminalActions(
    context = applicationContext,
    snapshot = snapshot,
    uriResolver = HostDownloadUriResolver,
)
```

## Notification Actions

FlowDownload now also supports notification action buttons. The default renderer will automatically choose actions by state:

- `Running` / `Queued` / `Starting` / `RetryWaiting`: `Pause`, `Cancel`
- `Paused`: `Resume`, `Cancel`
- `Success`: the primary file action, `Open` for regular files and `Install` for APKs

If you want to reuse the same action selection inside a custom notification renderer:

```kotlin
val notificationActions = FlowDownloadActions.resolveNotificationActions(
    context = context,
    snapshot = snapshot,
    notificationConfig = config,
)

notificationActions.forEach { action ->
    builder.addAction(action.iconResId, action.title, action.pendingIntent)
}
```

If you only need a single command action `PendingIntent`, you can build it directly:

```kotlin
val pauseIntent = FlowDownloadActions.createCommandActionPendingIntent(
    context = context,
    downloadId = snapshot.id,
    actionType = FlowDownloadActionType.PAUSE,
)
```

`FlowDownloadNotificationConfig` now adds these switches:

```kotlin
FlowDownloadNotificationConfig(
    showControlActions = true,
    showTerminalActions = true,
    includeShareActionInTerminalActions = false,
)
```

- `showControlActions`: whether command buttons like pause, resume, cancel, and retry are shown
- `showTerminalActions`: whether success-state file action buttons are shown
- `includeShareActionInTerminalActions`: whether success notifications also include a `Share` button

## Unified Action Execution

If the host does not want to manually branch `PAUSE / RESUME / CANCEL / RETRY / OPEN / INSTALL / SHARE`, you can now execute everything through one entry point:

```kotlin
val result = FlowDownloadActions.executeAction(
    context = applicationContext,
    client = client,
    snapshot = snapshot,
    actionType = actionType,
)
```

For file actions, the library will build the `Intent` and start the target page.
For command actions, the library will dispatch the repository command for you.

Return values are normalized as:

- `CommandDispatched`
- `ActivityStarted`
- `Unsupported`

If you need to customize cancel behavior:

```kotlin
FlowDownloadActions.executeAction(
    context = applicationContext,
    client = client,
    snapshot = snapshot,
    actionType = FlowDownloadActionType.CANCEL,
    deletePartialFileOnCancel = true,
)
```

If you want to inject your own command dispatcher instead of a `FlowDownloadClient`, you can also pass a `FlowDownloadCommandExecutor`.

## Resourceized Default Text

Default notification titles, messages, and action labels are now backed by library string resources in:

`flowdownload/src/main/res/values/strings.xml`

That means hosts can keep using the library defaults while still overriding text through normal Android resource merging if needed.

## Action Support

If the host wants to know not only which action should be shown, but also whether that action can actually be executed right now, you can query support info directly:

```kotlin
val support = FlowDownloadActions.resolveActionSupport(
    context = applicationContext,
    snapshot = snapshot,
    actionType = FlowDownloadActionType.INSTALL,
)
```

`FlowDownloadActionSupport` returns:

- `canExecute`
- `requiresUnknownSourcesPermission`
- `unsupportedReason`
- `intent`

You can also filter to only the actions that are executable in the current environment:

```kotlin
val executableActionTypes = FlowDownloadActions.resolveExecutableActionTypes(
    context = applicationContext,
    snapshot = snapshot,
)
```

## APK Install Helpers

For APK installs, the library now also exposes unknown-sources helpers:

```kotlin
val canInstallApk = FlowDownloadActions.canRequestPackageInstalls(applicationContext)

val settingsIntent = FlowDownloadActions.createManageUnknownSourcesIntent(
    applicationContext,
)
```

This is useful when your host page wants to show:

- an `Install` button when the action is directly executable
- an authorization hint when `requiresUnknownSourcesPermission == true`
- a jump-to-settings button that sends the user to unknown-app-sources settings before retrying install
