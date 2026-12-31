package com.kairowan.flowdownload.download.data

import androidx.core.net.toUri
import com.kairowan.flowdownload.DownloadRuntimeMode
import com.kairowan.flowdownload.FlowDownloadConfig
import com.kairowan.flowdownload.download.model.*
import com.kairowan.flowdownload.download.storage.DownloadDestinationAccess
import java.io.File
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal class DownloadEnqueuer(
    private val store: DownloadStore,
    private val scheduler: DownloadTaskScheduler,
    private val clock: Clock,
    private val config: FlowDownloadConfig,
    private val destinationAccess: DownloadDestinationAccess,
    private val pause: suspend (DownloadId) -> Unit,
) {
    private val enqueueMutex = Mutex()

    suspend fun enqueueDetailed(
        requests: Collection<DownloadRequest>,
    ): List<DownloadEnqueueResult> {
        if (requests.isEmpty()) {
            return emptyList()
        }

        val preparedRequests = enqueueMutex.withLock {
            // 停止旧任务需要等待执行器释放资源，不能在 Room 事务中等待它写回。
            val replacements = if (requests.any { it.conflictPolicy == DownloadConflictPolicy.REPLACE_EXISTING }) {
                prepareRequests(requests).filterIsInstance<PreparedEnqueue.Replace>()
            } else emptyList()
            replacements.forEach { pause(it.existingSnapshot.id) }
            val stopped = replacements.map { it.existingSnapshot.id }.toSet()

            store.transaction {
                val batch = prepareRequests(requests)
                for (entry in batch) {
                    when (entry) {
                        is PreparedEnqueue.Reuse -> continue
                        is PreparedEnqueue.Replace -> {
                            val oldId = entry.existingSnapshot.id
                            check(oldId in stopped && entry.existingSnapshot.status is DownloadStatus.Paused) {
                                "Destination owner changed during replacement"
                            }
                            store.delete(oldId)
                        }
                        is PreparedEnqueue.Create -> Unit
                    }
                    store.insertQueued(entry.normalizedRequest, clock.now())
                }
                batch
            }
        }
        preparedRequests.forEach { prepared ->
            when (prepared) {
                is PreparedEnqueue.Create -> scheduler.schedule(prepared.normalizedRequest.id)
                is PreparedEnqueue.Replace -> scheduler.schedule(prepared.normalizedRequest.id)
                is PreparedEnqueue.Reuse -> Unit
            }
        }
        return preparedRequests.map { prepared ->
            when (prepared) {
                is PreparedEnqueue.Create -> DownloadEnqueueResult.Created(
                    request = prepared.normalizedRequest,
                    downloadId = prepared.normalizedRequest.id,
                )

                is PreparedEnqueue.Reuse -> DownloadEnqueueResult.ReusedExisting(
                    request = prepared.normalizedRequest,
                    existingSnapshot = prepared.existingSnapshot,
                )

                is PreparedEnqueue.Replace -> DownloadEnqueueResult.ReplacedExisting(
                    request = prepared.normalizedRequest,
                    replacedSnapshot = prepared.existingSnapshot,
                    downloadId = prepared.normalizedRequest.id,
                )
            }
        }
    }

    private suspend fun prepareRequests(
        requests: Collection<DownloadRequest>,
    ): List<PreparedEnqueue> {
        val preparedRequests = mutableListOf<PreparedEnqueue>()
        val seenPaths = mutableSetOf<String>()
        val seenIds = mutableSetOf<DownloadId>()

        requests.forEach { request ->
            require(request.id.value.isNotBlank() && seenIds.add(request.id)) { "Blank or duplicate download id" }
            require(request.url.toHttpUrlOrNull() != null) {
                "Download requires an HTTP or HTTPS URL"
            }
            val target = request.destination.trim()
            if ("://" in target || target.startsWith("content:", true)) {
                require(DownloadPathResolver.isContentUri(target) && !target.toUri().authority.isNullOrBlank())
            }
            require(request.destination.isNotBlank()) {
                "Download destination must not be blank"
            }
            require(request.maxRetries >= 0) {
                "maxRetries must be greater than or equal to 0"
            }
            require(request.extras.keys.none(String::isBlank)) {
                "Download extras keys must not be blank"
            }

            require(request.limitBytesPerSecond >= 0 && request.parallelism in 1..8 && request.startAtEpochMs >= 0)
            require(request.parallelism == 1 || request.expectedSha256 != null) { "Parallel downloads require SHA-256" }
            require(request.parallelism == 1 || request.limitBytesPerSecond == 0L) {
                "Rate limiting requires single-stream downloads"
            }
            require(request.mirrorUrls.size <= 8 && request.mirrorUrls.all { it.toHttpUrlOrNull()?.isHttps == true })
            require(request.mirrorUrls.isEmpty() || request.expectedSha256 != null) { "Mirrors require SHA-256" }
            require(request.expectedSha256 == null || request.expectedSha256.matches(Regex("[0-9a-fA-F]{64}")))
            require(request.createdMediaUri == null || request.createdMediaUri == request.destination)
            validateConstraints(request.constraints)

            val destination = destinationAccess.canonicalize(request.destination)
            require(seenPaths.add(destination)) {
                "Duplicate destination in batch enqueue: $destination"
            }

            val normalizedRequest = request.copy(
                destination = destination,
                displayName = destinationAccess.resolveDisplayName(destination, request.displayName),
                tag = request.tag?.trim()?.takeIf(String::isNotBlank),
                group = request.group?.trim()?.takeIf(String::isNotBlank),
                tempFilePath = request.tempFilePath?.let {
                    require(it.isNotBlank() && !java.nio.file.Files.isSymbolicLink(File(it).toPath()))
                    destinationAccess.resolveTempFilePath(destination, it)
                } ?: DownloadPathResolver.isolatedTemp(
                    destinationAccess.resolveTempFilePath(destination, null), request.id.value,
                ),
            )
            val temp = checkNotNull(normalizedRequest.tempFilePath)
            require(seenPaths.add(temp)) { "Temporary file overlaps another download path" }
            val existing = store.findActiveByDestination(destination)
            val owner = existing?.id
            check(store.findPathOwner(destination) == owner) { "Destination is an active temporary file" }
            val tempOwner = store.findPathOwner(temp)
            check(tempOwner == null || tempOwner == owner) { "Temporary file is in use" }
            if (existing == null || normalizedRequest.conflictPolicy != DownloadConflictPolicy.REUSE_EXISTING) {
                check(!java.nio.file.Files.exists(File(temp).toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                    "Temporary path already exists"
                }
                check(store.get(request.id) == null) { "Download id already exists" }
                check(normalizedRequest.overwriteExisting || !destinationAccess.exists(destination)) {
                    "Destination already exists"
                }
            }
            when {
                existing != null && normalizedRequest.conflictPolicy == DownloadConflictPolicy.REJECT -> {
                    throw IllegalStateException("A download already owns destination $destination")
                }

                existing != null && normalizedRequest.conflictPolicy == DownloadConflictPolicy.REUSE_EXISTING -> {
                    preparedRequests += PreparedEnqueue.Reuse(
                        normalizedRequest = normalizedRequest,
                        existingSnapshot = DownloadMapper.persistedToSnapshot(existing),
                    )
                    return@forEach
                }

                existing != null && normalizedRequest.conflictPolicy == DownloadConflictPolicy.REPLACE_EXISTING -> {
                    preparedRequests += PreparedEnqueue.Replace(
                        normalizedRequest = normalizedRequest,
                        existingSnapshot = DownloadMapper.persistedToSnapshot(existing),
                    )
                    return@forEach
                }
            }

            preparedRequests += PreparedEnqueue.Create(
                normalizedRequest = normalizedRequest,
            )
        }

        return preparedRequests
    }

    private fun validateConstraints(constraints: DownloadConstraints) {
        if (config.runtimeMode == DownloadRuntimeMode.IN_PROCESS &&
            constraints.requiresSystemScheduler
        ) {
            throw IllegalStateException(
                "Download constraints require WORK_MANAGER runtime mode: $constraints",
            )
        }
    }

    private sealed interface PreparedEnqueue {
        val normalizedRequest: DownloadRequest

        data class Create(
            override val normalizedRequest: DownloadRequest,
        ) : PreparedEnqueue

        data class Reuse(
            override val normalizedRequest: DownloadRequest,
            val existingSnapshot: DownloadSnapshot,
        ) : PreparedEnqueue

        data class Replace(
            override val normalizedRequest: DownloadRequest,
            val existingSnapshot: DownloadSnapshot,
        ) : PreparedEnqueue
    }
}
