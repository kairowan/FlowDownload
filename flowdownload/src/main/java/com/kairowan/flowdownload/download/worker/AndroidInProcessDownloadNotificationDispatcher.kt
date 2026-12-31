package com.kairowan.flowdownload.download.worker

import android.content.Context
import com.kairowan.flowdownload.FlowDownloadNotificationConfig
import com.kairowan.flowdownload.FlowDownloadNotificationRenderers
import com.kairowan.flowdownload.download.model.DownloadId
import com.kairowan.flowdownload.download.model.DownloadSnapshot

/**
 * @author 浩楠
 * @date 2026/6/9
 *  描述: 进程内通知分发器，负责把下载快照转换为普通系统通知并复用宿主安装的通知渲染器。
 */
internal class AndroidInProcessDownloadNotificationDispatcher(
    context: Context,
    private val config: FlowDownloadNotificationConfig,
) : InProcessDownloadNotifier.Dispatcher {
    private val appContext = context.applicationContext
    private val renderer = FlowDownloadNotificationRenderers.resolve(config)

    override fun ensureChannel() {
        if (!config.enabled) {
            return
        }
        renderer.ensureChannel(appContext, config)
    }

    override fun showActive(snapshot: DownloadSnapshot) {
        if (!config.enabled) {
            return
        }
        renderer.showActiveNotification(appContext, config, snapshot)
    }

    override fun showTerminal(snapshot: DownloadSnapshot) {
        if (!config.enabled || !config.showTerminalNotifications) {
            return
        }
        renderer.showTerminalNotification(appContext, config, snapshot)
    }

    override fun cancel(downloadId: DownloadId) {
        renderer.cancelNotification(appContext, config, downloadId)
    }
}
