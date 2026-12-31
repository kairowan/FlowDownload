package com.kairowan.flowdownload.download.data

import com.kairowan.flowdownload.DownloadRuntimeMode
import com.kairowan.flowdownload.FlowDownloadClient
import com.kairowan.flowdownload.FlowDownloadConfig
import com.kairowan.flowdownload.download.model.Clock
import com.kairowan.flowdownload.download.model.DownloadEnqueueResult
import com.kairowan.flowdownload.download.model.DownloadEvent
import com.kairowan.flowdownload.download.model.DownloadId
import com.kairowan.flowdownload.download.model.DownloadRequest
import com.kairowan.flowdownload.download.model.DownloadSnapshot
import com.kairowan.flowdownload.download.model.DownloadStatus
import com.kairowan.flowdownload.download.model.DownloadSummary
import com.kairowan.flowdownload.download.model.isTerminal
import com.kairowan.flowdownload.download.storage.AndroidDownloadDestinationAccess
import com.kairowan.flowdownload.download.storage.DownloadDestinationAccess
import com.kairowan.flowdownload.download.storage.LocalFileDownloadDestinationAccess
import com.kairowan.flowdownload.download.storage.matchesCommit
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow

/**
 * @author 浩楠
 * @date 2026/6/9
 *  描述: 下载库主仓库实现，对外暴露命令 API，并协调恢复、清理和调度行为。
 */
class DefaultDownloadRepository(
    private val store: DownloadStore,
    private val scheduler: DownloadTaskScheduler,
    private val appScope: CoroutineScope,
    private val clock: Clock,
    override val config: FlowDownloadConfig,
    private val destinationAccess: DownloadDestinationAccess = LocalFileDownloadDestinationAccess,
    private val onStart: () -> Unit = {},
    private val onRestored: () -> Unit = {},
    private val onShutdown: () -> Unit = {},
) : FlowDownloadClient {
    internal val androidAccess get() = destinationAccess as? AndroidDownloadDestinationAccess

    override suspend fun getPage(limit: Int, offset: Int): List<DownloadSnapshot> {
        require(limit in 1..1000 && offset >= 0)
        return store.page(limit, offset)
    }

    override suspend fun setMaxConcurrentDownloads(limit: Int) {
        check(scheduler is DownloadScheduler) { "Concurrency is managed by WorkManager" }
        scheduler.setConcurrency(limit)
    }

    override suspend fun clearOrphanedParts(beforeEpochMs: Long) = store.clearOrphanedParts(beforeEpochMs)

    override suspend fun clearExpired(beforeEpochMs: Long): Int {
        var count = 0
        for (id in store.expired(beforeEpochMs)) {
            store.transaction {
                val row = store.get(id) ?: return@transaction
                if (row.status.isTerminal && row.updatedAtEpochMs < beforeEpochMs) {
                    remove(id)
                    count++
                }
            }
        }
        return count
    }

    private val enqueuer = DownloadEnqueuer(store, scheduler, clock, config, destinationAccess, ::pause)

    // 先恢复上一次进程留下的任务，避免把刚提交的新任务误判为中断。
    private val startup = appScope.async {
        onStart()
        restore()
        onRestored()
    }

    override fun observeEvents(): Flow<DownloadEvent> = flow {
        var previousSnapshotsById: Map<String, DownloadSnapshot>? = null
        store.observeAll().collect { snapshots ->
            val currentSnapshotsById = snapshots.associateBy { it.id.value }
            previousSnapshotsById?.let { previous ->
                buildRepositoryEvents(
                    previousSnapshotsById = previous,
                    currentSnapshots = snapshots,
                    currentSnapshotsById = currentSnapshotsById,
                ).forEach { event ->
                    emit(event)
                }
            }
            previousSnapshotsById = currentSnapshotsById
        }
    }

    override fun observeEvents(id: DownloadId): Flow<DownloadEvent> =
        flow {
            var initialized = false
            var previous: DownloadSnapshot? = null
            store.observe(id).collect { current ->
                if (initialized) {
                    if (current == null) {
                        previous?.let { emit(DownloadEvent.Removed(it)) }
                    } else {
                        val events = mutableListOf<DownloadEvent>()
                        appendPriorityChangedEventIfNeeded(events, previous, current)
                        appendStatusEventIfNeeded(events, previous, current)
                        appendProgressEventIfNeeded(events, previous, current)
                        events.forEach { emit(it) }
                    }
                }
                previous = current
                initialized = true
            }
        }

    override fun observe(id: DownloadId): Flow<DownloadSnapshot?> = store.observe(id)

    override fun observeAll(): Flow<List<DownloadSnapshot>> = store.observeAll()

    override fun observeByUrl(url: String): Flow<List<DownloadSnapshot>> {
        val normalizedUrl = requireSelectorValue(name = "url", value = url)
        return store.observeByUrl(normalizedUrl)
    }

    override fun observeByDestination(destination: String): Flow<List<DownloadSnapshot>> {
        val normalizedDestination = canonicalizeSelectorDestination(destination)
        return store.observeByDestination(normalizedDestination)
    }

    override fun observeByTag(tag: String): Flow<List<DownloadSnapshot>> {
        val normalizedTag = requireSelectorValue(name = "tag", value = tag)
        return store.observeByTag(normalizedTag)
    }

    override fun observeByGroup(group: String): Flow<List<DownloadSnapshot>> {
        val normalizedGroup = requireSelectorValue(name = "group", value = group)
        return store.observeByGroup(normalizedGroup)
    }

    override fun observeActive(): Flow<List<DownloadSnapshot>> =
        store.observeActive()

    override fun observeTerminal(): Flow<List<DownloadSnapshot>> =
        store.observeTerminal()

    override fun observeSummary(): Flow<DownloadSummary> =
        store.observeSummary()

    override fun observeSummaryByTag(tag: String): Flow<DownloadSummary> =
        store.observeSummary(tag = requireSelectorValue("tag", tag))

    override fun observeSummaryByGroup(group: String): Flow<DownloadSummary> =
        store.observeSummary(group = requireSelectorValue("group", group))

    override suspend fun get(id: DownloadId): DownloadSnapshot? =
        store.get(id)?.let(DownloadMapper::persistedToSnapshot)

    override suspend fun getAll(): List<DownloadSnapshot> =
        store.getAll().map(DownloadMapper::persistedToSnapshot)

    override suspend fun getByUrl(url: String): List<DownloadSnapshot> {
        val normalizedUrl = requireSelectorValue(name = "url", value = url)
        return store.getByUrl(normalizedUrl).map(DownloadMapper::persistedToSnapshot)
    }

    override suspend fun getByDestination(destination: String): List<DownloadSnapshot> {
        val normalizedDestination = canonicalizeSelectorDestination(destination)
        return store.getByDestination(normalizedDestination).map(DownloadMapper::persistedToSnapshot)
    }

    override suspend fun getByTag(tag: String): List<DownloadSnapshot> {
        val normalizedTag = requireSelectorValue(name = "tag", value = tag)
        return store.getByTag(normalizedTag).map(DownloadMapper::persistedToSnapshot)
    }

    override suspend fun getByGroup(group: String): List<DownloadSnapshot> {
        val normalizedGroup = requireSelectorValue(name = "group", value = group)
        return store.getByGroup(normalizedGroup).map(DownloadMapper::persistedToSnapshot)
    }

    override suspend fun findByUrl(url: String): DownloadSnapshot? =
        getByUrl(url).maxByOrNull(DownloadSnapshot::updatedAtEpochMs)

    override suspend fun findByDestination(destination: String): DownloadSnapshot? =
        getByDestination(destination).maxByOrNull(DownloadSnapshot::updatedAtEpochMs)

    override suspend fun getActive(): List<DownloadSnapshot> =
        store.getActive().map(DownloadMapper::persistedToSnapshot)

    override suspend fun getTerminal(): List<DownloadSnapshot> =
        store.getTerminal().map(DownloadMapper::persistedToSnapshot)

    override suspend fun getSummary(): DownloadSummary =
        store.summary()

    override suspend fun getSummaryByTag(tag: String): DownloadSummary =
        store.summary(tag = requireSelectorValue("tag", tag))

    override suspend fun getSummaryByGroup(group: String): DownloadSummary =
        store.summary(group = requireSelectorValue("group", group))

    override suspend fun enqueueDetailed(request: DownloadRequest): DownloadEnqueueResult {
        return enqueueDetailed(listOf(request)).single()
    }

    override suspend fun enqueueDetailed(requests: Collection<DownloadRequest>): List<DownloadEnqueueResult> {
        if (config.autoPauseInterruptedDownloads || config.autoRecoverQueuedDownloads) startup.await()
        return enqueuer.enqueueDetailed(requests)
    }

    override suspend fun enqueue(request: DownloadRequest): DownloadId {
        return enqueueDetailed(request).downloadId
    }

    override suspend fun enqueue(requests: Collection<DownloadRequest>): List<DownloadId> {
        return enqueueDetailed(requests).map(DownloadEnqueueResult::downloadId)
    }

    override suspend fun pause(id: DownloadId) {
        val requested = store.transaction {
            when (store.get(id)?.status) {
                DownloadStatus.Queued, is DownloadStatus.RetryWaiting -> store.markPaused(id, clock.now())
                DownloadStatus.Starting, is DownloadStatus.Running -> store.markPauseRequested(id, clock.now())
                else -> return@transaction false
            }
            true
        }
        if (!requested) return
        scheduler.pause(id)
        // Worker 可能在进入执行器之前就被系统取消。
        store.transaction {
            if (store.getStopRequest(id)?.reason == PendingStopReason.PAUSE) {
                store.markPaused(id, clock.now())
            }
        }
    }

    override suspend fun pauseAll() {
        store.getActive().forEach { record ->
            pause(record.id)
        }
    }

    override suspend fun pauseByTag(tag: String) {
        performOnSnapshots(
            snapshots = getByTag(tag),
            predicate = { it.canPause },
        ) { snapshot ->
            pause(snapshot.id)
        }
    }

    override suspend fun pauseByGroup(group: String) {
        performOnSnapshots(
            snapshots = getByGroup(group),
            predicate = { it.canPause },
        ) { snapshot ->
            pause(snapshot.id)
        }
    }

    override suspend fun resume(id: DownloadId) {
        val record = store.get(id) ?: return
        if (record.status !is DownloadStatus.Paused) return
        store.markQueued(id = id, now = clock.now(), resetFailure = true)
        scheduler.schedule(id)
    }

    override suspend fun resumeAll() {
        store.getActive()
            .filter { it.status is DownloadStatus.Paused }
            .forEach { record ->
                resume(record.id)
            }
    }

    override suspend fun resumeByTag(tag: String) {
        performOnSnapshots(
            snapshots = getByTag(tag),
            predicate = { it.canResume },
        ) { snapshot ->
            resume(snapshot.id)
        }
    }

    override suspend fun resumeByGroup(group: String) {
        performOnSnapshots(
            snapshots = getByGroup(group),
            predicate = { it.canResume },
        ) { snapshot ->
            resume(snapshot.id)
        }
    }

    override suspend fun cancel(id: DownloadId, deletePartialFile: Boolean) {
        val record = store.transaction {
            val task = store.get(id)?.takeUnless { it.status.isTerminal } ?: return@transaction null
            when (task.status) {
                DownloadStatus.Starting, is DownloadStatus.Running ->
                    store.markCancelRequested(id, deletePartialFile, clock.now())
                else -> store.markCancelled(id, clock.now())
            }
            task
        } ?: return
        scheduler.cancel(id, deletePartialFile)
        store.transaction {
            if (store.getStopRequest(id)?.reason == PendingStopReason.CANCEL) {
                store.markCancelled(id, clock.now())
            }
            if (store.get(id)?.status == DownloadStatus.Cancelled) {
                if (deletePartialFile && store.findPathOwner(record.tempDestination) == null) {
                    File(record.tempDestination).delete()
                }
                if (record.createdMediaUri == record.destination && store.findPathOwner(record.destination) == null) {
                    androidAccess?.discardPlaceholder(record.destination)
                }
            }
        }
    }

    override suspend fun cancelAll(deletePartialFiles: Boolean) {
        store.getActive().forEach { record ->
            cancel(
                id = record.id,
                deletePartialFile = deletePartialFiles,
            )
        }
    }

    override suspend fun cancelByTag(tag: String, deletePartialFiles: Boolean) {
        performOnSnapshots(
            snapshots = getByTag(tag),
            predicate = { it.canCancel },
        ) { snapshot ->
            cancel(
                id = snapshot.id,
                deletePartialFile = deletePartialFiles,
            )
        }
    }

    override suspend fun cancelByGroup(group: String, deletePartialFiles: Boolean) {
        performOnSnapshots(
            snapshots = getByGroup(group),
            predicate = { it.canCancel },
        ) { snapshot ->
            cancel(
                id = snapshot.id,
                deletePartialFile = deletePartialFiles,
            )
        }
    }

    override suspend fun retry(id: DownloadId) {
        val record = store.get(id) ?: return
        val failed = record.status as? DownloadStatus.Failed
            ?: throw IllegalStateException("Only failed downloads can be retried")
        if (!failed.failure.retryable) {
            throw IllegalStateException("Failure is not retryable: ${failed.failure.category}")
        }

        store.transaction {
            check(store.get(id)?.status is DownloadStatus.Failed) { "Download is no longer failed" }
            check(store.findPathOwner(record.destination) == null &&
                store.findPathOwner(record.tempDestination) == null) { "Download path is in use" }
            store.markQueued(id = id, now = clock.now(), resetFailure = true)
        }
        scheduler.schedule(id)
    }

    override suspend fun retryAllFailed() {
        store.getTerminal()
            .filter { snapshot ->
                val failed = snapshot.status as? DownloadStatus.Failed
                failed != null && failed.failure.retryable
            }
            .forEach { record ->
                retry(record.id)
            }
    }

    override suspend fun retryByTag(tag: String) {
        performOnSnapshots(
            snapshots = getByTag(tag),
            predicate = { it.canRetry },
        ) { snapshot ->
            retry(snapshot.id)
        }
    }

    override suspend fun retryByGroup(group: String) {
        performOnSnapshots(
            snapshots = getByGroup(group),
            predicate = { it.canRetry },
        ) { snapshot ->
            retry(snapshot.id)
        }
    }

    override suspend fun updatePriority(id: DownloadId, priority: Int): DownloadSnapshot? {
        store.updatePriority(
            id = id,
            priority = priority,
            now = clock.now(),
        )
        val updated = get(id)
        val status = updated?.status
        if (status is DownloadStatus.Queued || status is DownloadStatus.RetryWaiting) {
            scheduler.schedule(id)
        }
        return updated
    }

    override suspend fun restore() {
        if (config.autoPauseInterruptedDownloads && config.runtimeMode != DownloadRuntimeMode.WORK_MANAGER) {
            store.recoverInterrupted(clock.now())
        }
        if (config.autoRecoverQueuedDownloads) {
            scheduler.resumePending()
        }
    }

    override suspend fun remove(
        id: DownloadId,
        deleteFinalFile: Boolean,
        deletePartialFile: Boolean,
    ) {
        val record = store.get(id) ?: return
        if (!record.status.isTerminal) {
            cancel(id = id, deletePartialFile = deletePartialFile)
        }

        val verified = deleteFinalFile && record.status == DownloadStatus.Success &&
            destinationAccess.matchesCommit(record)
        store.transaction {
            val latest = store.get(id) ?: return@transaction
            check(latest.status.isTerminal && latest.createdAtEpochMs == record.createdAtEpochMs)
            if (store.findPathOwner(record.destination) == null) {
                if (verified && latest.commitSha256 == record.commitSha256) {
                    check(destinationAccess.delete(record.destination)) { "Unable to delete downloaded file" }
                } else if (latest.createdMediaUri == latest.destination && latest.status != DownloadStatus.Success) {
                    (destinationAccess as? AndroidDownloadDestinationAccess)?.discardPlaceholder(latest.destination)
                }
            }
            if (deletePartialFile && latest.status != DownloadStatus.Success &&
                store.findPathOwner(record.tempDestination) == null) {
                File(record.tempDestination).delete()
            }
            store.delete(id)
        }
    }

    override suspend fun remove(
        ids: Collection<DownloadId>,
        deleteFinalFile: Boolean,
        deletePartialFile: Boolean,
    ) {
        ids.forEach { id ->
            remove(
                id = id,
                deleteFinalFile = deleteFinalFile,
                deletePartialFile = deletePartialFile,
            )
        }
    }

    override suspend fun removeByTag(
        tag: String,
        deleteFinalFiles: Boolean,
        deletePartialFiles: Boolean,
    ) {
        performOnSnapshots(getByTag(tag)) { snapshot ->
            remove(
                id = snapshot.id,
                deleteFinalFile = deleteFinalFiles,
                deletePartialFile = deletePartialFiles,
            )
        }
    }

    override suspend fun removeByGroup(
        group: String,
        deleteFinalFiles: Boolean,
        deletePartialFiles: Boolean,
    ) {
        performOnSnapshots(getByGroup(group)) { snapshot ->
            remove(
                id = snapshot.id,
                deleteFinalFile = deleteFinalFiles,
                deletePartialFile = deletePartialFiles,
            )
        }
    }

    override suspend fun clearTerminalRecords(
        deleteFinalFiles: Boolean,
        deletePartialFiles: Boolean,
    ) {
        store.getTerminal().forEach { record ->
            remove(
                id = record.id,
                deleteFinalFile = deleteFinalFiles,
                deletePartialFile = deletePartialFiles,
            )
        }
    }

    override suspend fun clearTerminalRecordsByTag(
        tag: String,
        deleteFinalFiles: Boolean,
        deletePartialFiles: Boolean,
    ) {
        performOnSnapshots(
            snapshots = getByTag(tag),
            predicate = { it.isTerminal },
        ) { snapshot ->
            remove(
                id = snapshot.id,
                deleteFinalFile = deleteFinalFiles,
                deletePartialFile = deletePartialFiles,
            )
        }
    }

    override suspend fun clearTerminalRecordsByGroup(
        group: String,
        deleteFinalFiles: Boolean,
        deletePartialFiles: Boolean,
    ) {
        performOnSnapshots(
            snapshots = getByGroup(group),
            predicate = { it.isTerminal },
        ) { snapshot ->
            remove(
                id = snapshot.id,
                deleteFinalFile = deleteFinalFiles,
                deletePartialFile = deletePartialFiles,
            )
        }
    }

    override suspend fun clearAllRecords(
        deleteFinalFiles: Boolean,
        deletePartialFiles: Boolean,
    ) {
        store.getAll().forEach { record ->
            remove(
                id = record.id,
                deleteFinalFile = deleteFinalFiles,
                deletePartialFile = deletePartialFiles,
            )
        }
    }

    override suspend fun clearAllRecordsByTag(
        tag: String,
        deleteFinalFiles: Boolean,
        deletePartialFiles: Boolean,
    ) {
        performOnSnapshots(getByTag(tag)) { snapshot ->
            remove(
                id = snapshot.id,
                deleteFinalFile = deleteFinalFiles,
                deletePartialFile = deletePartialFiles,
            )
        }
    }

    override suspend fun clearAllRecordsByGroup(
        group: String,
        deleteFinalFiles: Boolean,
        deletePartialFiles: Boolean,
    ) {
        performOnSnapshots(getByGroup(group)) { snapshot ->
            remove(
                id = snapshot.id,
                deleteFinalFile = deleteFinalFiles,
                deletePartialFile = deletePartialFiles,
            )
        }
    }

    override fun shutdown() {
        onShutdown()
    }

    private fun requireSelectorValue(name: String, value: String): String {
        return value.trim().takeIf(String::isNotBlank)
            ?: throw IllegalArgumentException("Download $name must not be blank")
    }

    private suspend fun performOnSnapshots(
        snapshots: List<DownloadSnapshot>,
        predicate: (DownloadSnapshot) -> Boolean = { true },
        action: suspend (DownloadSnapshot) -> Unit,
    ) {
        snapshots
            .filter(predicate)
            .forEach { snapshot ->
                action(snapshot)
            }
    }

    private fun buildRepositoryEvents(
        previousSnapshotsById: Map<String, DownloadSnapshot>,
        currentSnapshots: List<DownloadSnapshot>,
        currentSnapshotsById: Map<String, DownloadSnapshot>,
    ): List<DownloadEvent> {
        val events = mutableListOf<DownloadEvent>()
        currentSnapshots.forEach { currentSnapshot ->
            val previousSnapshot = previousSnapshotsById[currentSnapshot.id.value]
            appendPriorityChangedEventIfNeeded(events, previousSnapshot, currentSnapshot)
            appendStatusEventIfNeeded(events, previousSnapshot, currentSnapshot)
            appendProgressEventIfNeeded(events, previousSnapshot, currentSnapshot)
        }

        previousSnapshotsById.values
            .filterNot { snapshot -> currentSnapshotsById.containsKey(snapshot.id.value) }
            .forEach { removedSnapshot ->
                events += DownloadEvent.Removed(snapshot = removedSnapshot)
            }
        return events
    }

    private fun appendPriorityChangedEventIfNeeded(
        events: MutableList<DownloadEvent>,
        previousSnapshot: DownloadSnapshot?,
        currentSnapshot: DownloadSnapshot,
    ) {
        if (previousSnapshot == null || previousSnapshot.priority == currentSnapshot.priority) {
            return
        }
        events +=
            DownloadEvent.PriorityChanged(
                snapshot = currentSnapshot,
                previousPriority = previousSnapshot.priority,
                currentPriority = currentSnapshot.priority,
            )
    }

    private fun appendStatusEventIfNeeded(
        events: MutableList<DownloadEvent>,
        previousSnapshot: DownloadSnapshot?,
        currentSnapshot: DownloadSnapshot,
    ) {
        val previousStatusKey = previousSnapshot?.status?.eventKey()
        val currentStatusKey = currentSnapshot.status.eventKey()
        if (previousStatusKey == currentStatusKey) {
            return
        }

        when (val status = currentSnapshot.status) {
            DownloadStatus.Queued -> {
                events += DownloadEvent.Enqueued(snapshot = currentSnapshot)
            }

            is DownloadStatus.RetryWaiting -> {
                events +=
                    DownloadEvent.RetryWaiting(
                        snapshot = currentSnapshot,
                        failure = status.failure,
                        nextAttemptAtEpochMs = status.nextAttemptAtEpochMs,
                    )
            }

            DownloadStatus.Starting -> {
                events += DownloadEvent.Started(snapshot = currentSnapshot)
            }

            is DownloadStatus.Running -> {
                if (previousSnapshot?.status !is DownloadStatus.Starting) {
                    events += DownloadEvent.Started(snapshot = currentSnapshot)
                }
            }

            DownloadStatus.Paused -> {
                events += DownloadEvent.Paused(snapshot = currentSnapshot)
            }

            DownloadStatus.Cancelled -> {
                events += DownloadEvent.Cancelled(snapshot = currentSnapshot)
            }

            DownloadStatus.Success -> {
                events += DownloadEvent.Success(snapshot = currentSnapshot)
            }

            is DownloadStatus.Failed -> {
                events +=
                    DownloadEvent.Failed(
                        snapshot = currentSnapshot,
                        failure = status.failure,
                    )
            }
        }
    }

    private fun appendProgressEventIfNeeded(
        events: MutableList<DownloadEvent>,
        previousSnapshot: DownloadSnapshot?,
        currentSnapshot: DownloadSnapshot,
    ) {
        if (currentSnapshot.status !is DownloadStatus.Running || previousSnapshot == null) {
            return
        }
        if (currentSnapshot.bytesDownloaded <= previousSnapshot.bytesDownloaded) {
            return
        }
        events +=
            DownloadEvent.Progress(
                snapshot = currentSnapshot,
                previousBytesDownloaded = previousSnapshot.bytesDownloaded,
                deltaBytes = currentSnapshot.bytesDownloaded - previousSnapshot.bytesDownloaded,
            )
    }

    private fun canonicalizeSelectorDestination(destination: String): String {
        val normalizedDestination = requireSelectorValue(name = "destination", value = destination)
        return destinationAccess.canonicalize(normalizedDestination)
    }

    private fun DownloadStatus.eventKey(): String {
        return when (this) {
            DownloadStatus.Queued -> "queued"
            is DownloadStatus.RetryWaiting -> "retry_waiting"
            DownloadStatus.Starting -> "starting"
            is DownloadStatus.Running -> "running"
            DownloadStatus.Paused -> "paused"
            DownloadStatus.Cancelled -> "cancelled"
            DownloadStatus.Success -> "success"
            is DownloadStatus.Failed -> "failed"
        }
    }
}
