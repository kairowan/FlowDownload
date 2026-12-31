package com.kairowan.flowdownload

import com.kairowan.flowdownload.download.model.DownloadId
import com.kairowan.flowdownload.download.model.DownloadRepository

/**
 * @author 浩楠
 * @date 2026/6/9
 *  描述: 下载库对外主接口，在基础仓库能力上补充恢复、清理和资源释放等生命周期操作。
 */
interface FlowDownloadClient : DownloadRepository {
    /**
     * 当前客户端的运行配置。
     */
    val config: FlowDownloadConfig

    /** 按创建时间倒序分页。 */
    suspend fun getPage(limit: Int = 50, offset: Int = 0): List<com.kairowan.flowdownload.download.model.DownloadSnapshot>

    /** 仅调整进程内调度器。降低并发不会中止已开始的传输。 */
    suspend fun setMaxConcurrentDownloads(limit: Int)

    /** 只移除早于指定时间的终态记录和分片，保留最终文件。 */
    suspend fun clearExpired(beforeEpochMs: Long): Int

    /** 清理库登记且内容属性未改变的孤立临时文件。 */
    suspend fun clearOrphanedParts(beforeEpochMs: Long): Int

    /**
     * 按配置恢复中断任务与排队任务。
     *
     * 一般由库内部自动调用；宿主通常不需要手动触发。
     */
    suspend fun restore()

    /**
     * 删除指定任务记录，可选同时删除最终文件和分片文件。
     */
    suspend fun remove(
        id: DownloadId,
        deleteFinalFile: Boolean = false,
        deletePartialFile: Boolean = true,
    )

    /**
     * 批量删除任务记录，可选同时删除最终文件和分片文件。
     */
    suspend fun remove(
        ids: Collection<DownloadId>,
        deleteFinalFile: Boolean = false,
        deletePartialFile: Boolean = true,
    )

    /**
     * 按 `tag` 删除任务记录。
     */
    suspend fun removeByTag(
        tag: String,
        deleteFinalFiles: Boolean = false,
        deletePartialFiles: Boolean = true,
    )

    /**
     * 按 `group` 删除任务记录。
     */
    suspend fun removeByGroup(
        group: String,
        deleteFinalFiles: Boolean = false,
        deletePartialFiles: Boolean = true,
    )

    /**
     * 清理所有终态记录。
     */
    suspend fun clearTerminalRecords(
        deleteFinalFiles: Boolean = false,
        deletePartialFiles: Boolean = true,
    )

    /**
     * 按 `tag` 清理终态记录。
     */
    suspend fun clearTerminalRecordsByTag(
        tag: String,
        deleteFinalFiles: Boolean = false,
        deletePartialFiles: Boolean = true,
    )

    /**
     * 按 `group` 清理终态记录。
     */
    suspend fun clearTerminalRecordsByGroup(
        group: String,
        deleteFinalFiles: Boolean = false,
        deletePartialFiles: Boolean = true,
    )

    /**
     * 清理全部记录，包括活动态和终态。
     */
    suspend fun clearAllRecords(
        deleteFinalFiles: Boolean = false,
        deletePartialFiles: Boolean = true,
    )

    /**
     * 按 `tag` 清理全部记录。
     */
    suspend fun clearAllRecordsByTag(
        tag: String,
        deleteFinalFiles: Boolean = false,
        deletePartialFiles: Boolean = true,
    )

    /**
     * 按 `group` 清理全部记录。
     */
    suspend fun clearAllRecordsByGroup(
        group: String,
        deleteFinalFiles: Boolean = false,
        deletePartialFiles: Boolean = true,
    )

    /**
     * 关闭客户端并释放协程、数据库与通知观察等资源。
     */
    fun shutdown()
}
