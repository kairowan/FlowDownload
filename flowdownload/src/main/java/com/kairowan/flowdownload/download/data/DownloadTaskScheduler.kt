package com.kairowan.flowdownload.download.data

import com.kairowan.flowdownload.download.model.DownloadId

/**
 * @author 浩楠
 * @date 2026/6/9
 *  描述: 下载调度抽象，负责排队、恢复、暂停和取消下载任务的运行时承载。
 */
interface DownloadTaskScheduler {
    suspend fun resumePending()

    suspend fun schedule(id: DownloadId)

    suspend fun pause(id: DownloadId)

    suspend fun cancel(id: DownloadId, deletePartialFile: Boolean)
}
