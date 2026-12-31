package com.kairowan.flowdownload.download.data

import androidx.room.withTransaction
import com.kairowan.flowdownload.download.data.local.DownloadDatabase
import com.kairowan.flowdownload.download.data.local.DownloadEntity
import com.kairowan.flowdownload.download.data.local.RetainedPart
import com.kairowan.flowdownload.download.model.DownloadFailure
import com.kairowan.flowdownload.download.model.DownloadId
import com.kairowan.flowdownload.download.model.DownloadRequest
import com.kairowan.flowdownload.download.model.DownloadSnapshot
import com.kairowan.flowdownload.download.model.DownloadSummary
import com.kairowan.flowdownload.download.model.PersistedDownload
import com.kairowan.flowdownload.download.storage.reconcileCommit
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * @author 浩楠
 * @date 2026/6/9
 *  描述: 基于 Room 的下载存储实现，负责序列化状态迁移并做启动期恢复修正。
 */
class RoomDownloadStore(
    private val database: DownloadDatabase,
    private val access: com.kairowan.flowdownload.download.storage.DownloadDestinationAccess =
        com.kairowan.flowdownload.download.storage.LocalFileDownloadDestinationAccess,
) : DownloadStore {
    private val dao = database.downloadDao()

    override suspend fun <T> transaction(block: suspend () -> T): T = database.withTransaction(block)

    override suspend fun findPathOwner(path: String): DownloadId? =
        dao.findPathOwner(path, DownloadStatuses.activeStatuses)?.let(::DownloadId)

    override suspend fun nextQueued(limit: Int, excluded: List<String>, now: Long): List<DownloadId> =
        dao.nextQueued(limit, excluded, now).map(::DownloadId)

    override suspend fun markSchedulingFailed(id: DownloadId, now: Long) {
        update(id, DownloadStatuses.queuedStatuses) {
            it.copy(
                status = DownloadStatuses.FAILED,
                errorCategory = "UNKNOWN",
                errorMessage = "Unable to schedule background download",
                retryable = true,
                nextAttemptAtEpochMs = null,
                updatedAtEpochMs = now,
            )
        }
    }

    override fun observeSummary(tag: String?, group: String?): Flow<DownloadSummary> =
        dao.observeSummary(tag, group)

    override suspend fun summary(tag: String?, group: String?): DownloadSummary =
        dao.summary(tag, group)

    override fun observe(id: DownloadId): Flow<DownloadSnapshot?> =
        dao.observe(id.value).map { entity ->
            entity?.let(DownloadMapper::entityToSnapshot)
        }

    override fun observeActive() = dao.observeStatuses(DownloadStatuses.activeStatuses)
        .map { it.map(DownloadMapper::entityToSnapshot) }

    override fun observeTerminal() = dao.observeStatuses(DownloadStatuses.terminalStatuses)
        .map { it.map(DownloadMapper::entityToSnapshot) }

    override fun observeNotifications(since: Long) = dao.observeNotifications(DownloadStatuses.activeStatuses, since)
        .map { it.map(DownloadMapper::entityToSnapshot) }

    override suspend fun page(limit: Int, offset: Int) =
        dao.page(limit, offset).map(DownloadMapper::entityToSnapshot)

    override suspend fun expired(before: Long) =
        dao.expired(DownloadStatuses.terminalStatuses, before).map { DownloadId(it.id) }

    override suspend fun prepareCommit(id: DownloadId, digest: String) =
        dao.prepareCommit(id.value, digest) == 1

    override fun observeAll(): Flow<List<DownloadSnapshot>> =
        dao.observeAll().map { entities ->
            entities.map(DownloadMapper::entityToSnapshot)
        }

    override fun observeByUrl(url: String): Flow<List<DownloadSnapshot>> =
        dao.observeByUrl(urlIndex(url)).map { entities ->
            entities.map(DownloadMapper::entityToSnapshot)
        }

    override fun observeByDestination(destination: String): Flow<List<DownloadSnapshot>> =
        dao.observeByDestination(destination).map { entities ->
            entities.map(DownloadMapper::entityToSnapshot)
        }

    override fun observeByTag(tag: String): Flow<List<DownloadSnapshot>> =
        dao.observeByTag(tag).map { entities ->
            entities.map(DownloadMapper::entityToSnapshot)
        }

    override fun observeByGroup(group: String): Flow<List<DownloadSnapshot>> =
        dao.observeByGroup(group).map { entities ->
            entities.map(DownloadMapper::entityToSnapshot)
        }

    override suspend fun insertQueued(request: DownloadRequest, now: Long) {
        dao.insert(DownloadMapper.requestToEntity(request, now))
    }

    override suspend fun get(id: DownloadId): PersistedDownload? =
        dao.get(id.value)?.let(DownloadMapper::entityToPersisted)

    override suspend fun getAll(): List<PersistedDownload> =
        dao.getAll().map(DownloadMapper::entityToPersisted)

    override suspend fun getByUrl(url: String): List<PersistedDownload> =
        dao.getByUrl(urlIndex(url)).map(DownloadMapper::entityToPersisted)

    override suspend fun getByDestination(destination: String): List<PersistedDownload> =
        dao.getByDestination(destination).map(DownloadMapper::entityToPersisted)

    override suspend fun getByTag(tag: String): List<PersistedDownload> =
        dao.getByTag(tag).map(DownloadMapper::entityToPersisted)

    override suspend fun getByGroup(group: String): List<PersistedDownload> =
        dao.getByGroup(group).map(DownloadMapper::entityToPersisted)

    override suspend fun getActive(): List<PersistedDownload> =
        dao.getByStatuses(DownloadStatuses.activeStatuses).map(DownloadMapper::entityToPersisted)

    override suspend fun getQueued(): List<PersistedDownload> =
        dao.getByStatuses(DownloadStatuses.queuedStatuses).map(DownloadMapper::entityToPersisted)

    override suspend fun getTerminal(): List<PersistedDownload> =
        dao.getByStatuses(DownloadStatuses.terminalStatuses).map(DownloadMapper::entityToPersisted)

    override suspend fun findActiveByDestination(destination: String): PersistedDownload? =
        dao.findByDestination(
            destination = destination,
            statuses = DownloadStatuses.activeStatuses,
        )?.let(DownloadMapper::entityToPersisted)

    override suspend fun updatePriority(id: DownloadId, priority: Int, now: Long) {
        transaction {
            dao.updatePriority(
                id = id.value,
                priority = priority,
                now = now,
            )
        }
    }

    override suspend fun getStopRequest(id: DownloadId): PendingStopRequest? =
        dao.get(id.value)?.let { entity ->
            val reason = entity.pendingStopReason?.let(PendingStopReason::valueOf) ?: return null
            PendingStopRequest(
                reason = reason,
                deletePartialFile = entity.deletePartialOnCancel,
            )
        }

    override suspend fun markPauseRequested(id: DownloadId, now: Long) {
        update(id, DownloadStatuses.interruptedStatuses) { current ->
            current.copy(
                pendingStopReason = PendingStopReason.PAUSE.name,
                deletePartialOnCancel = false,
                updatedAtEpochMs = now,
            )
        }
    }

    override suspend fun markCancelRequested(id: DownloadId, deletePartialFile: Boolean, now: Long) {
        update(id, DownloadStatuses.interruptedStatuses) { current ->
            current.copy(
                pendingStopReason = PendingStopReason.CANCEL.name,
                deletePartialOnCancel = deletePartialFile,
                updatedAtEpochMs = now,
            )
        }
    }

    override suspend fun markQueued(id: DownloadId, now: Long, resetFailure: Boolean) {
        update(id, listOf(DownloadStatuses.PAUSED, DownloadStatuses.FAILED, DownloadStatuses.RETRY_WAITING)) { current ->
            current.copy(
                status = DownloadStatuses.QUEUED,
                retryCount = if (current.status == DownloadStatuses.FAILED) 0 else current.retryCount,
                errorCategory = if (resetFailure) null else current.errorCategory,
                errorMessage = if (resetFailure) null else current.errorMessage,
                retryable = if (resetFailure) false else current.retryable,
                nextAttemptAtEpochMs = null,
                pendingStopReason = null,
                deletePartialOnCancel = false,
                updatedAtEpochMs = now,
            )
        }
    }

    override suspend fun markRetryWaiting(
        id: DownloadId,
        failure: DownloadFailure,
        nextAttemptAtEpochMs: Long,
        now: Long,
    ): Boolean = transaction {
        val current = dao.get(id.value) ?: return@transaction false
        if (current.status != DownloadStatuses.FAILED || current.retryCount >= current.maxRetries ||
            findPathOwner(current.destination) != null || findPathOwner(current.tempDestination) != null
        ) return@transaction false
        dao.update(
            current.copy(
                status = DownloadStatuses.RETRY_WAITING,
                retryCount = current.retryCount + 1,
                errorCategory = failure.category.name,
                errorMessage = failure.message,
                retryable = failure.retryable,
                nextAttemptAtEpochMs = nextAttemptAtEpochMs,
                bytesPerSecond = null,
                updatedAtEpochMs = now,
            ),
        )
        true
    }

    override suspend fun markStarting(id: DownloadId, now: Long): Boolean =
        dao.claim(id.value, now) == 1

    override suspend fun markRunning(
        id: DownloadId,
        bytesDownloaded: Long,
        totalBytes: Long?,
        bytesPerSecond: Long?,
        eTag: String?,
        lastModified: String?,
        mimeType: String?,
        now: Long,
    ) {
        dao.progress(id.value, bytesDownloaded, totalBytes, bytesPerSecond, eTag, lastModified, mimeType, now)
    }

    override suspend fun markPaused(
        id: DownloadId,
        now: Long,
        bytesDownloaded: Long?,
        totalBytes: Long?,
        eTag: String?,
        lastModified: String?,
    ) {
        update(id, DownloadStatuses.activeStatuses) { current ->
            current.copy(
                status = DownloadStatuses.PAUSED,
                bytesDownloaded = bytesDownloaded ?: current.bytesDownloaded,
                totalBytes = totalBytes ?: current.totalBytes,
                eTag = eTag ?: current.eTag,
                lastModified = lastModified ?: current.lastModified,
                bytesPerSecond = null,
                nextAttemptAtEpochMs = null,
                pendingStopReason = null,
                deletePartialOnCancel = false,
                updatedAtEpochMs = now,
            )
        }
    }

    override suspend fun markCancelled(id: DownloadId, now: Long) {
        update(id, DownloadStatuses.activeStatuses) { current ->
            current.copy(
                status = DownloadStatuses.CANCELLED,
                bytesPerSecond = null,
                nextAttemptAtEpochMs = null,
                pendingStopReason = null,
                deletePartialOnCancel = false,
                updatedAtEpochMs = now,
            )
        }
    }

    override suspend fun markSuccess(
        id: DownloadId,
        bytesDownloaded: Long,
        totalBytes: Long?,
        eTag: String?,
        lastModified: String?,
        mimeType: String?,
        now: Long,
    ) {
        transaction {
            val current = dao.get(id.value) ?: return@transaction
            if (current.status !in DownloadStatuses.interruptedStatuses) return@transaction
            dao.relinquish(current.destination, id.value)
            dao.update(current.copy(
                status = DownloadStatuses.SUCCESS,
                bytesDownloaded = bytesDownloaded,
                totalBytes = totalBytes ?: current.totalBytes,
                eTag = eTag ?: current.eTag,
                lastModified = lastModified ?: current.lastModified,
                mimeType = mimeType ?: current.mimeType,
                errorCategory = null,
                errorMessage = null,
                retryable = false,
                bytesPerSecond = null,
                nextAttemptAtEpochMs = null,
                pendingStopReason = null,
                deletePartialOnCancel = false,
                updatedAtEpochMs = now,
            ))
        }
    }

    override suspend fun markFailed(
        id: DownloadId,
        failure: DownloadFailure,
        bytesDownloaded: Long,
        totalBytes: Long?,
        eTag: String?,
        lastModified: String?,
        now: Long,
    ) {
        update(id, DownloadStatuses.interruptedStatuses) { current ->
            current.copy(
                status = DownloadStatuses.FAILED,
                bytesDownloaded = bytesDownloaded,
                totalBytes = totalBytes ?: current.totalBytes,
                eTag = eTag ?: current.eTag,
                lastModified = lastModified ?: current.lastModified,
                errorCategory = failure.category.name,
                errorMessage = failure.message,
                retryable = failure.retryable,
                bytesPerSecond = null,
                nextAttemptAtEpochMs = null,
                pendingStopReason = null,
                deletePartialOnCancel = false,
                updatedAtEpochMs = now,
            )
        }
    }

    override suspend fun incrementRetryCount(id: DownloadId, now: Long) {
        update(id, listOf(DownloadStatuses.FAILED)) { current ->
            current.copy(
                retryCount = current.retryCount + 1,
                updatedAtEpochMs = now,
            )
        }
    }

    override suspend fun recoverCommit(id: DownloadId, now: Long): Boolean {
        val row = dao.get(id.value) ?: return false
        if (row.status !in DownloadStatuses.interruptedStatuses || row.commitSha256 == null) return false
        return reconcileCommit(DownloadMapper.entityToPersisted(row), access, now)
    }

    override suspend fun requeueInterrupted(id: DownloadId, now: Long) {
        if (recoverCommit(id, now)) return
        update(id, DownloadStatuses.interruptedStatuses) { current ->
            if (current.pendingStopReason == PendingStopReason.CANCEL.name && current.deletePartialOnCancel) {
                File(current.tempDestination).delete()
            }
            val status = when (current.pendingStopReason) {
                PendingStopReason.PAUSE.name -> DownloadStatuses.PAUSED
                PendingStopReason.CANCEL.name -> DownloadStatuses.CANCELLED
                else -> DownloadStatuses.QUEUED
            }
            current.copy(
                status = status, bytesPerSecond = null, updatedAtEpochMs = now,
                pendingStopReason = null, deletePartialOnCancel = false,
            )
        }
    }

    override suspend fun recoverInterrupted(now: Long) {
        dao.getByStatuses(DownloadStatuses.interruptedStatuses).filter { it.commitSha256 != null }.forEach {
            reconcileCommit(DownloadMapper.entityToPersisted(it), access, now)
        }
        transaction {
            dao.getByStatuses(DownloadStatuses.interruptedStatuses)
                .forEach { entity ->
                    val tempFile = File(entity.tempDestination)
                    if (entity.pendingStopReason == PendingStopReason.CANCEL.name && entity.deletePartialOnCancel) {
                        tempFile.delete()
                    }
                    val reconciledBytes = tempFile.takeIf(File::exists)?.length() ?: 0L
                    dao.update(
                        entity.copy(
                            status = if (entity.pendingStopReason == PendingStopReason.CANCEL.name) {
                                DownloadStatuses.CANCELLED
                            } else DownloadStatuses.PAUSED,
                            bytesDownloaded = reconciledBytes,
                            bytesPerSecond = null,
                            nextAttemptAtEpochMs = null,
                            pendingStopReason = null,
                            deletePartialOnCancel = false,
                            updatedAtEpochMs = now,
                        ),
                    )
                }
        }
    }

    override suspend fun delete(id: DownloadId) = transaction {
        val row = dao.get(id.value) ?: return@transaction
        val file = File(row.tempDestination)
        if (row.status != DownloadStatuses.SUCCESS && file.isFile && !Files.isSymbolicLink(file.toPath()) &&
            row.tempDestination == DownloadPathResolver.isolatedTemp(row.tempDestination, id.value)) {
            dao.retain(RetainedPart(file.absolutePath, file.length(), file.lastModified()))
        }
        dao.deleteById(id.value)
    }

    override suspend fun clearOrphanedParts(before: Long): Int = transaction {
        var removed = 0
        for (part in dao.retained(before)) {
            if (dao.references(part.path)) continue
            val file = File(part.path)
            if (file.isFile && !Files.isSymbolicLink(file.toPath()) && file.canonicalPath == part.path &&
                file.length() == part.size && file.lastModified() == part.modified) {
                if (!file.delete()) continue
                removed++
            }
            dao.forget(part.path)
        }
        removed
    }

    private suspend fun update(
        id: DownloadId,
        allowed: List<String>,
        transform: (DownloadEntity) -> DownloadEntity,
    ) {
        transaction {
            val current = dao.get(id.value) ?: return@transaction
            if (current.status in allowed) dao.update(transform(current))
        }
    }
}
