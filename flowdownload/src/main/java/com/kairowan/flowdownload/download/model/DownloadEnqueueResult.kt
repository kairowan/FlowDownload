package com.kairowan.flowdownload.download.model

/**
 * @author 浩楠
 * @date 2026/6/9
 *  描述: 详细入队结果模型，帮助宿主区分本次是创建了新任务、复用了已有任务还是替换了旧任务。
 */
sealed interface DownloadEnqueueResult {
    val request: DownloadRequest
    val downloadId: DownloadId

    data class Created(
        override val request: DownloadRequest,
        override val downloadId: DownloadId,
    ) : DownloadEnqueueResult

    data class ReusedExisting(
        override val request: DownloadRequest,
        val existingSnapshot: DownloadSnapshot,
    ) : DownloadEnqueueResult {
        override val downloadId: DownloadId
            get() = existingSnapshot.id
    }

    data class ReplacedExisting(
        override val request: DownloadRequest,
        val replacedSnapshot: DownloadSnapshot,
        override val downloadId: DownloadId,
    ) : DownloadEnqueueResult {
        val replacedDownloadId: DownloadId
            get() = replacedSnapshot.id
    }
}
