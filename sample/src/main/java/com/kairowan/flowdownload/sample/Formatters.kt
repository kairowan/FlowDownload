package com.kairowan.flowdownload.sample

import com.kairowan.flowdownload.FlowDownloadActionType
import com.kairowan.flowdownload.download.model.DownloadStatus
import java.util.Locale

internal fun formatBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kib = bytes / 1024.0
    if (kib < 1024.0) return String.format(Locale.US, "%.1f KiB", kib)
    val mib = kib / 1024.0
    if (mib < 1024.0) return String.format(Locale.US, "%.2f MiB", mib)
    return String.format(Locale.US, "%.2f GiB", mib / 1024.0)
}

internal fun formatSpeed(bytesPerSecond: Long?): String {
    val speed = bytesPerSecond ?: return "--"
    if (speed <= 0L) return "0 B/s"
    return "${formatBytes(speed)}/s"
}

internal fun formatEta(remainingMillis: Long?): String {
    val ms = remainingMillis ?: return "--"
    if (ms <= 0L) return "0s"
    val totalSeconds = ((ms + 999L) / 1000L).coerceAtLeast(1L)
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return when {
        hours > 0L -> String.format(Locale.US, "%dh %02dm", hours, minutes)
        minutes > 0L -> String.format(Locale.US, "%dm %02ds", minutes, seconds)
        else -> "${seconds}s"
    }
}

internal fun statusLabel(status: DownloadStatus): String = when (status) {
    DownloadStatus.Queued -> "排队中"
    DownloadStatus.Starting -> "连接中"
    is DownloadStatus.Running -> "下载中"
    is DownloadStatus.RetryWaiting -> "退避重试"
    DownloadStatus.Paused -> "已暂停"
    DownloadStatus.Success -> "已完成"
    DownloadStatus.Cancelled -> "已取消"
    is DownloadStatus.Failed -> "失败"
}

internal fun actionLabel(type: FlowDownloadActionType): String = when (type) {
    FlowDownloadActionType.PAUSE -> "暂停"
    FlowDownloadActionType.RESUME -> "继续"
    FlowDownloadActionType.CANCEL -> "取消"
    FlowDownloadActionType.RETRY -> "重试"
    FlowDownloadActionType.OPEN -> "打开"
    FlowDownloadActionType.INSTALL -> "安装"
    FlowDownloadActionType.SHARE -> "分享"
}
