package com.kairowan.flowdownload.download.data

import com.kairowan.flowdownload.download.model.DownloadFailure
import com.kairowan.flowdownload.download.model.DownloadId
import com.kairowan.flowdownload.download.model.DownloadRequest
import com.kairowan.flowdownload.download.model.DownloadSnapshot
import com.kairowan.flowdownload.download.model.DownloadSummary
import com.kairowan.flowdownload.download.model.PersistedDownload
import kotlinx.coroutines.flow.Flow

/**
 * @author 浩楠
 * @date 2026/6/9
 *  描述: 下载存储抽象，负责下载状态读写、恢复以及终态记录清理。
 */
interface DownloadStore {
    fun observeSummary(tag: String? = null, group: String? = null): Flow<DownloadSummary>

    suspend fun summary(tag: String? = null, group: String? = null): DownloadSummary

    fun observe(id: DownloadId): Flow<DownloadSnapshot?>

    fun observeActive(): Flow<List<DownloadSnapshot>>
    fun observeTerminal(): Flow<List<DownloadSnapshot>>
    fun observeNotifications(since: Long): Flow<List<DownloadSnapshot>>
    suspend fun page(limit: Int, offset: Int): List<DownloadSnapshot>
    suspend fun clearOrphanedParts(before: Long): Int
    suspend fun expired(before: Long): List<DownloadId>
    suspend fun prepareCommit(id: DownloadId, digest: String): Boolean

    fun observeAll(): Flow<List<DownloadSnapshot>>

    fun observeByUrl(url: String): Flow<List<DownloadSnapshot>>

    fun observeByDestination(destination: String): Flow<List<DownloadSnapshot>>

    fun observeByTag(tag: String): Flow<List<DownloadSnapshot>>

    fun observeByGroup(group: String): Flow<List<DownloadSnapshot>>

    suspend fun <T> transaction(block: suspend () -> T): T

    suspend fun findPathOwner(path: String): DownloadId?

    suspend fun nextQueued(limit: Int, excluded: List<String>, now: Long = System.currentTimeMillis()): List<DownloadId>

    suspend fun markSchedulingFailed(id: DownloadId, now: Long)

    suspend fun insertQueued(request: DownloadRequest, now: Long)

    suspend fun get(id: DownloadId): PersistedDownload?

    suspend fun getAll(): List<PersistedDownload>

    suspend fun getByUrl(url: String): List<PersistedDownload>

    suspend fun getByDestination(destination: String): List<PersistedDownload>

    suspend fun getByTag(tag: String): List<PersistedDownload>

    suspend fun getByGroup(group: String): List<PersistedDownload>

    suspend fun getActive(): List<PersistedDownload>

    suspend fun getQueued(): List<PersistedDownload>

    suspend fun getTerminal(): List<PersistedDownload>

    suspend fun findActiveByDestination(destination: String): PersistedDownload?

    suspend fun updatePriority(id: DownloadId, priority: Int, now: Long)

    suspend fun getStopRequest(id: DownloadId): PendingStopRequest?

    suspend fun markPauseRequested(id: DownloadId, now: Long)

    suspend fun markCancelRequested(id: DownloadId, deletePartialFile: Boolean, now: Long)

    suspend fun markQueued(id: DownloadId, now: Long, resetFailure: Boolean = false)

    suspend fun markRetryWaiting(
        id: DownloadId,
        failure: DownloadFailure,
        nextAttemptAtEpochMs: Long,
        now: Long,
    ): Boolean

    suspend fun markStarting(id: DownloadId, now: Long): Boolean

    suspend fun markRunning(
        id: DownloadId,
        bytesDownloaded: Long,
        totalBytes: Long?,
        bytesPerSecond: Long?,
        eTag: String?,
        lastModified: String?,
        mimeType: String?,
        now: Long,
    )

    suspend fun markPaused(
        id: DownloadId,
        now: Long,
        bytesDownloaded: Long? = null,
        totalBytes: Long? = null,
        eTag: String? = null,
        lastModified: String? = null,
    )

    suspend fun markCancelled(id: DownloadId, now: Long)

    suspend fun markSuccess(
        id: DownloadId,
        bytesDownloaded: Long,
        totalBytes: Long?,
        eTag: String?,
        lastModified: String?,
        mimeType: String?,
        now: Long,
    )

    suspend fun markFailed(
        id: DownloadId,
        failure: DownloadFailure,
        bytesDownloaded: Long,
        totalBytes: Long?,
        eTag: String?,
        lastModified: String?,
        now: Long,
    )

    suspend fun incrementRetryCount(id: DownloadId, now: Long)

    suspend fun recoverCommit(id: DownloadId, now: Long): Boolean

    suspend fun requeueInterrupted(id: DownloadId, now: Long)

    suspend fun recoverInterrupted(now: Long)

    suspend fun delete(id: DownloadId)
}
