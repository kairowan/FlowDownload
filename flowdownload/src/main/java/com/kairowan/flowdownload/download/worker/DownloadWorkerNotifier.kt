package com.kairowan.flowdownload.download.worker

import android.content.Context
import androidx.work.ForegroundInfo
import com.kairowan.flowdownload.FlowDownloadNotificationConfig
import com.kairowan.flowdownload.FlowDownloadNotificationRenderers
import com.kairowan.flowdownload.download.model.DownloadId
import com.kairowan.flowdownload.download.model.DownloadSnapshot

/**
 * @author 浩楠
 * @date 2026/6/9
 *  描述: 下载 Worker 通知门面，负责将宿主可替换的通知渲染器接入后台下载生命周期。
 */
class DownloadWorkerNotifier(
    private val context: Context,
    private val config: FlowDownloadNotificationConfig,
) {
    private val renderer = FlowDownloadNotificationRenderers.resolve(config)

    fun ensureChannel() {
        renderer.ensureChannel(context, config)
    }

    fun createForegroundInfo(snapshot: DownloadSnapshot): ForegroundInfo {
        return renderer.createForegroundInfo(context, config, snapshot)
    }

    fun showTerminal(snapshot: DownloadSnapshot) {
        if (!config.enabled || !config.showTerminalNotifications) return
        renderer.showTerminalNotification(context, config, snapshot)
    }

    fun cancel(downloadId: DownloadId) {
        renderer.cancelNotification(context, config, downloadId)
    }
}
