package com.kairowan.flowdownload.download.worker

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkRequest
import androidx.work.await
import com.kairowan.flowdownload.FlowDownloadConfig
import com.kairowan.flowdownload.download.data.DownloadRetryBackoffCalculator
import com.kairowan.flowdownload.download.data.DownloadStore
import com.kairowan.flowdownload.download.data.DownloadTaskScheduler
import com.kairowan.flowdownload.download.model.DownloadId
import com.kairowan.flowdownload.download.model.DownloadNetworkType
import com.kairowan.flowdownload.download.model.DownloadStatus
import com.kairowan.flowdownload.download.model.PersistedDownload
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

/**
 * @author 浩楠
 * @date 2026/6/9
 *  描述: 基于 WorkManager 的下载调度实现，负责把持久化任务投递到系统后台执行队列。
 */
class WorkManagerDownloadScheduler(
    context: Context,
    private val store: DownloadStore,
    private val config: FlowDownloadConfig,
) : DownloadTaskScheduler {
    private val appContext = context.applicationContext
    private val workManager = WorkManager.getInstance(appContext)

    override suspend fun resumePending() {
        store.getActive().forEach { task ->
            if (task.status is DownloadStatus.Starting || task.status is DownloadStatus.Running) {
                val work = workManager.getWorkInfosForUniqueWorkFlow(DownloadWorkDataCodec.uniqueWorkName(task.id)).first()
                if (work.any { !it.state.isFinished && DownloadWorker::class.java.name in it.tags }) return@forEach
                store.requeueInterrupted(task.id, System.currentTimeMillis())
            }
            if (task.status !is DownloadStatus.Paused) schedule(task.id)
        }
    }

    override suspend fun schedule(id: DownloadId) {
        val record = store.get(id) ?: return
        if (record.status !is DownloadStatus.Queued &&
            record.status !is DownloadStatus.RetryWaiting
        ) {
            return
        }

        try {
            val name = DownloadWorkDataCodec.uniqueWorkName(id)
            // 升级后旧任务仍持有旧 Worker 类名。只替换同一唯一工作下已失效的旧实现。
            val needsUpgrade = workManager.getWorkInfosForUniqueWorkFlow(name).first().any {
                !it.state.isFinished && DownloadWorker::class.java.name !in it.tags
            }
            workManager.enqueueUniqueWork(
                name,
                if (needsUpgrade) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                buildDownloadWork(record, config),
            ).await()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            store.markSchedulingFailed(id, System.currentTimeMillis())
        }
    }

    override suspend fun pause(id: DownloadId) {
        workManager.cancelUniqueWork(DownloadWorkDataCodec.uniqueWorkName(id)).await()
    }

    override suspend fun cancel(id: DownloadId, deletePartialFile: Boolean) {
        workManager.cancelUniqueWork(DownloadWorkDataCodec.uniqueWorkName(id)).await()
    }
}

internal fun PersistedDownload.backoff(config: FlowDownloadConfig): Long =
    if (constraints.requiresDeviceIdle) WorkRequest.DEFAULT_BACKOFF_DELAY_MILLIS
    else config.retryBackoffMillis.coerceIn(WorkRequest.MIN_BACKOFF_MILLIS, WorkRequest.MAX_BACKOFF_MILLIS)

internal fun buildDownloadWork(record: PersistedDownload, config: FlowDownloadConfig): OneTimeWorkRequest {
    val constraints = Constraints.Builder()
        .apply {
            val network = record.constraints.networkType
            if (network == DownloadNetworkType.WIFI) {
                val request = android.net.NetworkRequest.Builder()
                    .addTransportType(android.net.NetworkCapabilities.TRANSPORT_WIFI)
                    .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build()
                setRequiredNetworkRequest(request, NetworkType.CONNECTED)
            } else {
                setRequiredNetworkType(network.toWorkManagerNetworkType())
            }
        }
        .setRequiresCharging(record.constraints.requiresCharging)
        .setRequiresBatteryNotLow(record.constraints.requiresBatteryNotLow)
        .setRequiresStorageNotLow(record.constraints.requiresStorageNotLow)
        .setRequiresDeviceIdle(record.constraints.requiresDeviceIdle)
        .build()
    val initialDelayMillis = DownloadRetryBackoffCalculator.remainingDelayMillis(
        now = System.currentTimeMillis(),
        nextAttemptAtEpochMs = maxOf(record.startAtEpochMs, record.nextAttemptAtEpochMs ?: 0L),
    )
    return OneTimeWorkRequestBuilder<DownloadWorker>()
        .setInputData(DownloadWorkDataCodec.encode(record.id, config))
        .setConstraints(constraints)
        .setInitialDelay(initialDelayMillis, TimeUnit.MILLISECONDS)
        .apply {
            if (!record.constraints.requiresDeviceIdle) {
                setBackoffCriteria(BackoffPolicy.EXPONENTIAL, record.backoff(config), TimeUnit.MILLISECONDS)
            }
        }
        .addTag(record.id.value)
        .build()
}

private fun DownloadNetworkType.toWorkManagerNetworkType(): NetworkType {
    return when (this) {
        DownloadNetworkType.WIFI, DownloadNetworkType.CONNECTED -> NetworkType.CONNECTED
        DownloadNetworkType.UNMETERED -> NetworkType.UNMETERED
        DownloadNetworkType.NOT_ROAMING -> NetworkType.NOT_ROAMING
        DownloadNetworkType.METERED -> NetworkType.METERED
    }
}
