package com.kairowan.flowdownload

/**
 * @author 浩楠
 * @date 2026/6/9
 *  描述: 下载库运行模式枚举，用于切换仅进程内调度与 WorkManager 持久后台调度。
 */
enum class DownloadRuntimeMode {
    IN_PROCESS,
    WORK_MANAGER,
}
