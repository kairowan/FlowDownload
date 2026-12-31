package com.kairowan.flowdownload.download.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkRequest
import androidx.work.WorkerParameters
import com.kairowan.flowdownload.FlowDownload
import com.kairowan.flowdownload.FlowDownloadComponents
import com.kairowan.flowdownload.download.data.DownloadMapper
import com.kairowan.flowdownload.download.data.DownloadRetryBackoffCalculator
import com.kairowan.flowdownload.download.data.DownloadTaskRunResult
import com.kairowan.flowdownload.download.data.DownloadTaskRunner
import com.kairowan.flowdownload.download.model.DownloadSnapshot
import com.kairowan.flowdownload.download.model.DownloadStatus
import com.kairowan.flowdownload.download.network.DownloadStopController
import com.kairowan.flowdownload.download.network.DownloadStopReason
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * @author 浩楠
 * @date 2026/6/9
 *  描述: 下载后台 Worker，负责在进程回收或界面退出后继续执行持久化下载任务。
 */
class DownloadWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {
    override suspend fun doWork(): Result = coroutineScope {
        val downloadId = DownloadWorkDataCodec.decodeDownloadId(inputData)
        val config = DownloadWorkDataCodec.decodeConfig(inputData)
        FlowDownload.rememberConfig(config)
        val components = FlowDownloadComponents.create(applicationContext, config)
        val notifier = DownloadWorkerNotifier(applicationContext, config.notification)
        val runner = DownloadTaskRunner(
            store = components.store,
            engine = components.engine,
            clock = components.clock,
            requeueOnInterruption = true,
        )

        var observeJob: Job? = null
        try {
            // 唯一 Worker 在进程被回收后重新取得旧断点，显式暂停和取消优先。
            components.store.requeueInterrupted(downloadId, components.clock.now())
            val latest = components.store.get(downloadId) ?: return@coroutineScope Result.success()
            if (latest.status != DownloadStatus.Queued && latest.status !is DownloadStatus.RetryWaiting) {
                return@coroutineScope Result.success()
            }
            if (latest.constraints.networkType == com.kairowan.flowdownload.download.model.DownloadNetworkType.WIFI) {
                val manager = applicationContext.getSystemService(android.net.ConnectivityManager::class.java)
                val network = manager?.getNetworkCapabilities(manager.activeNetwork)
                if (network?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) != true) {
                    return@coroutineScope Result.retry()
                }
            }
            // WorkManager 可能比 Retry-After 指定的时间更早唤醒。
            if (maxOf(latest.startAtEpochMs, latest.nextAttemptAtEpochMs ?: 0L) > components.clock.now()) {
                return@coroutineScope Result.retry()
            }
            if (config.notification.enabled) {
                notifier.ensureChannel()
                components.store.get(downloadId)?.let { record ->
                    setForeground(
                        notifier.createForegroundInfo(DownloadMapper.persistedToSnapshot(record)),
                    )
                }
                observeJob = launch {
                    components.store.observe(downloadId)
                        .filterNotNull()
                        .collect { snapshot ->
                            setForeground(notifier.createForegroundInfo(snapshot))
                        }
                }
            }

            val outcome = runner.run(downloadId, WorkerStopController) { record, now ->
                DownloadRetryBackoffCalculator.nextAttemptAtEpochMs(now, record.retryCount, record.backoff(config))
                    .coerceAtMost(now + WorkRequest.MAX_BACKOFF_MILLIS)
            }
            when (outcome) {
                DownloadTaskRunResult.Success -> {
                    emitTerminalNotification(components.store.observe(downloadId).firstOrNull(), notifier)
                    Result.success()
                }

                DownloadTaskRunResult.Paused -> {
                    notifier.cancel(downloadId)
                    Result.success()
                }

                DownloadTaskRunResult.Cancelled -> {
                    notifier.cancel(downloadId)
                    Result.success()
                }

                is DownloadTaskRunResult.Failed -> {
                    val snapshot = components.store.observe(downloadId).firstOrNull()
                    if (snapshot?.status is DownloadStatus.RetryWaiting) {
                        notifier.cancel(downloadId)
                        Result.retry()
                    } else {
                        emitTerminalNotification(snapshot, notifier)
                        Result.failure()
                    }
                }
            }
        } finally {
            withContext(NonCancellable) {
                observeJob?.cancel()
                observeJob?.join()
                components.database.close()
            }
        }
    }

    private fun emitTerminalNotification(
        snapshot: DownloadSnapshot?,
        notifier: DownloadWorkerNotifier,
    ) {
        if (snapshot != null) {
            notifier.showTerminal(snapshot)
        }
    }

    private object WorkerStopController : DownloadStopController {
        override val reason: DownloadStopReason? = null
    }
}
