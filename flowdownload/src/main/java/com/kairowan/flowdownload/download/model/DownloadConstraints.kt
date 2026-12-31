package com.kairowan.flowdownload.download.model

/**
 * @author 浩楠
 * @date 2026/6/9
 *  描述: 下载约束模型，定义网络、电量、充电和存储等任务调度前提条件。
 */
data class DownloadConstraints(
    val networkType: DownloadNetworkType = DownloadNetworkType.CONNECTED,
    val requiresCharging: Boolean = false,
    val requiresBatteryNotLow: Boolean = false,
    val requiresStorageNotLow: Boolean = false,
    val requiresDeviceIdle: Boolean = false,
) {
    val requiresSystemScheduler: Boolean
        get() = this != DownloadConstraints()
}

/**
 * @author 浩楠
 * @date 2026/6/9
 *  描述: 下载任务网络约束枚举，用于表达联网即可、仅 Wi-Fi、仅漫游外网络等策略。
 */
enum class DownloadNetworkType {
    CONNECTED,
    UNMETERED,
    WIFI,
    NOT_ROAMING,
    METERED,
}
