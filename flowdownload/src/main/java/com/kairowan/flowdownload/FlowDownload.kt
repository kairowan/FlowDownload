package com.kairowan.flowdownload

import android.content.Context
import com.kairowan.flowdownload.download.data.DefaultDownloadRepository
import com.kairowan.flowdownload.download.data.DownloadScheduler
import com.kairowan.flowdownload.download.data.DownloadStore
import com.kairowan.flowdownload.download.model.SystemClock
import com.kairowan.flowdownload.download.worker.AndroidInProcessDownloadNotificationDispatcher
import com.kairowan.flowdownload.download.worker.InProcessDownloadNotifier
import com.kairowan.flowdownload.download.worker.WorkManagerDownloadScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job

/**
 * @author 浩楠
 * @date 2026/6/9
 *  描述: 下载库统一入口，负责初始化单例客户端并向宿主暴露可复用的下载能力。
 */
object FlowDownload {
    @Volatile
    private var instance: FlowDownloadClient? = null

    @Volatile
    private var rememberedConfig: FlowDownloadConfig? = null

    private val lock = Any()

    /** 仅记录固定事件名和错误类别，不包含 URL、ID、请求头或文件名。 */
    @Volatile var logger: ((String) -> Unit)? = null

    /** 401/403 时按任务 ID 刷新一次同源 HTTPS 链接。在 Application 中注册。 */
    @Volatile var refreshUrl: (suspend (com.kairowan.flowdownload.download.model.DownloadId) -> String?)? = null

    internal fun log(event: String) {
        try {
            logger?.invoke(event)
        } catch (_: Exception) {
            // 调试回调不能改变任务结果。
        }
    }

    /**
     * 使用给定配置初始化或替换当前下载客户端。
     *
     * 同时支持注入自定义 HTTP 组件工厂和通知渲染器。
     */
    fun initialize(
        context: Context,
        config: FlowDownloadConfig = FlowDownloadConfig(),
        httpComponentFactory: FlowDownloadHttpComponentFactory? = null,
        notificationRenderer: FlowDownloadNotificationRenderer? = null,
    ): FlowDownloadClient = synchronized(lock) {
        httpComponentFactory?.let(FlowDownloadHttpComponentFactories::install)
        notificationRenderer?.let(FlowDownloadNotificationRenderers::install)
        replaceClientLocked(context.applicationContext, config)
    }

    /**
     * 获取当前下载客户端；如果尚未初始化，会使用默认配置惰性创建。
     */
    fun get(context: Context): FlowDownloadClient {
        instance?.let { return it }
        return synchronized(lock) {
            instance ?: createClient(
                context = context.applicationContext,
                config = FlowDownloadConfig(),
            ).also { client ->
                instance = client
            }
        }
    }

    /**
     * 在通知动作或后台恢复场景下按指定配置确保客户端可用。
     */
    internal fun ensureClient(
        context: Context,
        config: FlowDownloadConfig,
    ): FlowDownloadClient = synchronized(lock) {
        rememberedConfig = config
        val current = instance
        if (current != null && current.config == config) {
            return current
        }
        replaceClientLocked(context.applicationContext, config)
    }

    /**
     * 记录最近一次有效配置，供动作桥接和后台恢复场景读取。
     */
    internal fun rememberConfig(config: FlowDownloadConfig) {
        rememberedConfig = config
    }

    /**
     * 获取当前或最近一次记录的配置。
     */
    internal fun peekConfig(): FlowDownloadConfig? = instance?.config ?: rememberedConfig

    /**
     * 关闭并清空当前客户端单例。
     */
    fun reset() {
        synchronized(lock) {
            instance?.shutdown()
            instance = null
            rememberedConfig = null
        }
    }

    /**
     * 安装一个运行时 HTTP 组件工厂。
     */
    fun installHttpComponentFactory(factory: FlowDownloadHttpComponentFactory) {
        FlowDownloadHttpComponentFactories.install(factory)
    }

    /**
     * 清除当前运行时 HTTP 组件工厂。
     */
    fun clearHttpComponentFactory() {
        FlowDownloadHttpComponentFactories.clear()
    }

    /**
     * 安装一个运行时通知渲染器。
     */
    fun installNotificationRenderer(renderer: FlowDownloadNotificationRenderer) {
        FlowDownloadNotificationRenderers.install(renderer)
    }

    /**
     * 清除当前运行时通知渲染器。
     */
    fun clearNotificationRenderer() {
        FlowDownloadNotificationRenderers.clear()
    }

    private fun replaceClientLocked(
        context: Context,
        config: FlowDownloadConfig,
    ): FlowDownloadClient {
        rememberedConfig = config
        instance?.shutdown()
        return createClient(context, config).also { client ->
            instance = client
        }
    }

    private fun createClient(
        context: Context,
        config: FlowDownloadConfig,
    ): FlowDownloadClient {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val components = FlowDownloadComponents.create(
            context = context,
            config = config,
            clock = SystemClock,
        )
        val store: DownloadStore = components.store
        val scheduler = when (config.runtimeMode) {
            DownloadRuntimeMode.WORK_MANAGER -> WorkManagerDownloadScheduler(
                context = context,
                store = store,
                config = config,
            )

            DownloadRuntimeMode.IN_PROCESS -> DownloadScheduler(
                store = store,
                appScope = scope,
                engine = components.engine,
                clock = SystemClock,
                maxConcurrentDownloads = config.maxConcurrentDownloads,
                retryBackoffMillis = config.retryBackoffMillis,
            )
        }
        val inProcessNotifier = if (config.runtimeMode == DownloadRuntimeMode.IN_PROCESS && config.notification.enabled) {
            InProcessDownloadNotifier(
                snapshots = store.observeNotifications(SystemClock.now()),
                dispatcher = AndroidInProcessDownloadNotificationDispatcher(
                    context = context,
                    config = config.notification,
                ),
                showTerminalNotifications = config.notification.showTerminalNotifications,
            )
        } else {
            null
        }

        return DefaultDownloadRepository(
            store = store,
            scheduler = scheduler,
            appScope = scope,
            clock = SystemClock,
            config = config,
            destinationAccess = components.destinationAccess,
            onStart = {
                inProcessNotifier?.start(scope)
            },
            onShutdown = {
                inProcessNotifier?.stop()
                scope.coroutineContext.job.invokeOnCompletion { components.database.close() }
                scope.cancel()
            },
        )
    }
}
