package com.kairowan.flowdownload.download.data

import com.kairowan.flowdownload.FlowDownload
import com.kairowan.flowdownload.download.model.Clock
import com.kairowan.flowdownload.download.model.DownloadFailure
import com.kairowan.flowdownload.download.model.DownloadFailureCategory
import com.kairowan.flowdownload.download.model.DownloadId
import com.kairowan.flowdownload.download.model.PersistedDownload
import com.kairowan.flowdownload.download.network.DownloadProgressSample
import com.kairowan.flowdownload.download.network.DownloadStopController
import com.kairowan.flowdownload.download.network.DownloadStopReason
import com.kairowan.flowdownload.download.network.DownloadTerminalResult
import com.kairowan.flowdownload.download.network.HttpDownloadEngine
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * @author 浩楠
 * @date 2026/6/9
 *  描述: 下载任务执行器，负责统一承载单条任务的状态迁移、网络执行、进度落库和终态收口。
 */
class DownloadTaskRunner(
    private val store: DownloadStore,
    private val engine: HttpDownloadEngine,
    private val clock: Clock,
    private val requeueOnInterruption: Boolean = false,
) {
    suspend fun run(
        id: DownloadId,
        stopController: DownloadStopController,
    ): DownloadTaskRunResult = run(id, stopController, nextRetryAt = null)

    internal suspend fun run(
        id: DownloadId,
        stopController: DownloadStopController,
        nextRetryAt: ((PersistedDownload, Long) -> Long)?,
    ): DownloadTaskRunResult {
        val record = store.transaction {
            if (store.markStarting(id, clock.now())) store.get(id) else null
        } ?: return DownloadTaskRunResult.Cancelled

        if (record.credentialsUnavailable || record.retryCount > record.maxRetries) {
            val failure = DownloadFailure(
                category = DownloadFailureCategory.UNKNOWN,
                message = if (record.credentialsUnavailable) "Protected request unavailable" else "Retry limit exceeded",
                retryable = false,
            )
            store.markFailed(
                id = id,
                failure = failure,
                bytesDownloaded = record.bytesDownloaded,
                totalBytes = record.totalBytes,
                eTag = record.eTag,
                lastModified = record.lastModified,
                now = clock.now(),
            )
            return DownloadTaskRunResult.Failed(failure)
        }

        val tempFile = File(record.tempDestination)
        val result = try {
            FlowDownload.log("started")
            runWithFallback(record, stopController)
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                // 在文件移动成功后收到取消时，优先保留已核验的提交。
                if (store.recoverCommit(id, clock.now())) {
                    val completed = checkNotNull(store.get(id))
                    return@withContext DownloadTerminalResult.Success(completed.bytesDownloaded, completed.totalBytes,
                        completed.eTag, completed.lastModified, completed.mimeType)
                }
                if (requeueOnInterruption && stopController.reason == null && store.getStopRequest(id) == null) {
                    store.requeueInterrupted(id, clock.now())
                    throw cancelled
                }
                resolveStoppedResult(id, record, stopController, tempFile)
            }
        }

        return withContext(NonCancellable) { finish(record, result, nextRetryAt) }
    }

    private suspend fun runWithFallback(
        record: PersistedDownload,
        controller: DownloadStopController,
    ): DownloadTerminalResult {
        suspend fun transfer(source: PersistedDownload) = engine.run(source, controller) {
            persistProgress(record.id, it)
        }
        var result = transfer(record)
        val failure = (result as? DownloadTerminalResult.Failed)?.failure ?: return result
        if (failure.category == DownloadFailureCategory.UNAUTHORIZED ||
            failure.category == DownloadFailureCategory.FORBIDDEN) {
            val refreshed = try {
                FlowDownload.refreshUrl?.invoke(record.id)?.toHttpUrlOrNull()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            val original = record.url.toHttpUrlOrNull()
            if (refreshed != null && refreshed.isHttps && original?.host == refreshed.host &&
                original.port == refreshed.port && original.isHttps &&
                refreshed.username.isEmpty() && refreshed.password.isEmpty()) {
                result = transfer(record.copy(url = refreshed.toString()))
            }
        }
        for (mirror in record.mirrorUrls) {
            val reason = (result as? DownloadTerminalResult.Failed)?.failure ?: break
            if (reason.retryAfterEpochMs != null || reason.category !in setOf(
                DownloadFailureCategory.TIMEOUT, DownloadFailureCategory.NETWORK_UNAVAILABLE,
                DownloadFailureCategory.NOT_FOUND, DownloadFailureCategory.HTTP_5XX,
            )) break
            // 镜像不继承主站凭证或校验器，最终摘要是强制条件。
            if (record.expectedSha256 == null) break
            result = transfer(record.copy(url = mirror, headers = emptyMap(), bytesDownloaded = 0L,
                totalBytes = null, eTag = null, lastModified = null))
        }
        return result
    }

    private suspend fun finish(
        record: PersistedDownload,
        result: DownloadTerminalResult,
        nextRetryAt: ((PersistedDownload, Long) -> Long)?,
    ): DownloadTaskRunResult {
        val id = record.id
        FlowDownload.log(when (result) {
            is DownloadTerminalResult.Success -> "success"
            is DownloadTerminalResult.Failed -> "attempt failed: ${result.failure.category}"
            is DownloadTerminalResult.Cancelled -> "cancelled"
            is DownloadTerminalResult.Paused -> "paused"
        })
        return when (result) {
            is DownloadTerminalResult.Success -> {
                store.markSuccess(
                    id = id,
                    bytesDownloaded = result.bytesDownloaded,
                    totalBytes = result.totalBytes,
                    eTag = result.eTag,
                    lastModified = result.lastModified,
                    mimeType = result.mimeType,
                    now = clock.now(),
                )
                DownloadTaskRunResult.Success
            }

            is DownloadTerminalResult.Paused -> {
                store.markPaused(
                    id = id,
                    now = clock.now(),
                    bytesDownloaded = result.bytesDownloaded,
                    totalBytes = result.totalBytes,
                    eTag = result.eTag,
                    lastModified = result.lastModified,
                )
                DownloadTaskRunResult.Paused
            }

            is DownloadTerminalResult.Cancelled -> {
                store.transaction {
                    if (result.deletePartialFile && store.findPathOwner(record.tempDestination) == id) {
                        File(record.tempDestination).delete()
                    }
                    store.markCancelled(id, clock.now())
                }
                DownloadTaskRunResult.Cancelled
            }

            is DownloadTerminalResult.Failed -> {
                val now = clock.now()
                // 失败和自动退避在同一事务提交，避免观察者把可自动重试的失败当作终态。
                store.transaction {
                    store.markFailed(
                        id = id,
                        failure = result.failure,
                        bytesDownloaded = result.bytesDownloaded,
                        totalBytes = result.totalBytes,
                        eTag = result.eTag,
                        lastModified = result.lastModified,
                        now = now,
                    )
                    if (nextRetryAt != null && result.failure.retryable && record.retryCount < record.maxRetries) {
                        store.markRetryWaiting(id, result.failure, maxOf(nextRetryAt(record, now), result.failure.retryAfterEpochMs ?: now), now)
                    }
                }
                DownloadTaskRunResult.Failed(result.failure)
            }
        }
    }

    private suspend fun resolveStoppedResult(
        id: DownloadId,
        initialRecord: PersistedDownload,
        stopController: DownloadStopController,
        tempFile: File,
    ): DownloadTerminalResult {
        val latestRecord = store.get(id) ?: initialRecord
        val pendingStopRequest = store.getStopRequest(id)
        val requestedStopReason = when {
            stopController.reason is DownloadStopReason.Pause -> PendingStopReason.PAUSE
            stopController.reason is DownloadStopReason.Cancel -> PendingStopReason.CANCEL
            else -> pendingStopRequest?.reason
        }
        val deletePartialFile = when (val reason = stopController.reason) {
            is DownloadStopReason.Cancel -> reason.deletePartialFile
            else -> pendingStopRequest?.deletePartialFile ?: false
        }

        return when (requestedStopReason) {
            PendingStopReason.CANCEL -> DownloadTerminalResult.Cancelled(
                bytesDownloaded = tempFile.length(),
                totalBytes = latestRecord.totalBytes,
                eTag = latestRecord.eTag,
                lastModified = latestRecord.lastModified,
                deletePartialFile = deletePartialFile,
            )

            PendingStopReason.PAUSE,
            null,
            -> DownloadTerminalResult.Paused(
                bytesDownloaded = tempFile.length(),
                totalBytes = latestRecord.totalBytes,
                eTag = latestRecord.eTag,
                lastModified = latestRecord.lastModified,
            )
        }
    }

    private suspend fun persistProgress(
        id: DownloadId,
        sample: DownloadProgressSample,
    ) {
        store.markRunning(
            id = id,
            bytesDownloaded = sample.bytesDownloaded,
            totalBytes = sample.totalBytes,
            bytesPerSecond = sample.bytesPerSecond,
            eTag = sample.eTag,
            lastModified = sample.lastModified,
            mimeType = sample.mimeType,
            now = sample.updatedAtEpochMs,
        )
        sample.commitSha256?.let {
            if (!store.prepareCommit(id, it)) throw CancellationException("Download stopped before commit")
        }
    }
}

/**
 * 下载执行结果模型，供不同运行时承载层区分成功、暂停、取消和失败后的调度策略。
 */
sealed interface DownloadTaskRunResult {
    data object Success : DownloadTaskRunResult

    data object Paused : DownloadTaskRunResult

    data object Cancelled : DownloadTaskRunResult

    data class Failed(val failure: DownloadFailure) : DownloadTaskRunResult
}
