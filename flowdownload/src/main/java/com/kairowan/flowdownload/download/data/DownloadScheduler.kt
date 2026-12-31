package com.kairowan.flowdownload.download.data

import com.kairowan.flowdownload.download.model.Clock
import com.kairowan.flowdownload.download.model.DownloadId
import com.kairowan.flowdownload.download.model.DownloadStatus
import com.kairowan.flowdownload.download.network.DownloadStopController
import com.kairowan.flowdownload.download.network.DownloadStopReason
import com.kairowan.flowdownload.download.network.HttpDownloadEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * @author 浩楠
 * @date 2026/6/9
 *  描述: 进程内下载调度器，实现基于优先级的并发分发、自动重试等待与暂停取消协作。
 */
class DownloadScheduler(
    private val store: DownloadStore,
    private val appScope: CoroutineScope,
    engine: HttpDownloadEngine,
    private val clock: Clock,
    private var maxConcurrentDownloads: Int = 2,
    private val retryBackoffMillis: Long = 30_000L,
) : DownloadTaskScheduler {
    private val schedulingMutex = Mutex()
    private val activeTasks = mutableMapOf<String, ActiveTask>()
    private val retryWaitTasks = mutableMapOf<String, Job>()
    private val runner = DownloadTaskRunner(
        store = store,
        engine = engine,
        clock = clock,
    )

    internal suspend fun setConcurrency(limit: Int) {
        require(limit > 0)
        schedulingMutex.withLock {
            maxConcurrentDownloads = limit
            dispatchEligibleTasksLocked()
        }
    }

    override suspend fun resumePending() {
        store.getQueued().forEach { schedule(it.id) }
    }

    override suspend fun schedule(id: DownloadId) {
        schedulingMutex.withLock {
            val record = store.get(id) ?: return
            when (val status = record.status) {
                is DownloadStatus.Queued -> {
                    if (activeTasks.containsKey(id.value)) return
                    if (record.startAtEpochMs > clock.now()) {
                        ensureRetryWaitTaskLocked(id, record.startAtEpochMs)
                        return
                    }
                    dispatchEligibleTasksLocked()
                }

                is DownloadStatus.RetryWaiting -> {
                    ensureRetryWaitTaskLocked(
                        id = id,
                        nextAttemptAtEpochMs = status.nextAttemptAtEpochMs,
                    )
                }

                else -> return
            }
        }
    }

    override suspend fun pause(id: DownloadId) {
        stop(id, DownloadStopReason.Pause)
    }

    override suspend fun cancel(id: DownloadId, deletePartialFile: Boolean) {
        stop(
            id = id,
            reason = DownloadStopReason.Cancel(deletePartialFile = deletePartialFile),
        )
    }

    private suspend fun stop(id: DownloadId, reason: DownloadStopReason) {
        val job = schedulingMutex.withLock {
            retryWaitTasks.remove(id.value)?.cancel()
            val activeTask = activeTasks[id.value] ?: return
            activeTask.controller.reason = reason
            activeTask.job.apply { cancel() }
        }
        job.join()
    }

    private suspend fun dispatchEligibleTasksLocked() {
        val remaining = maxConcurrentDownloads - activeTasks.size
        if (remaining > 0) {
            store.nextQueued(remaining, activeTasks.keys.toList(), clock.now()).forEach(::startActiveTaskLocked)
        }
    }

    private fun startActiveTaskLocked(id: DownloadId) {
        val controller = MutableStopController()
        val job = appScope.launch(start = CoroutineStart.LAZY) {
            executeActiveTask(id = id, stopController = controller)
        }
        activeTasks[id.value] = ActiveTask(
            job = job,
            controller = controller,
        )
        // 即使协程体尚未启动就被取消，也必须释放并发名额。
        job.invokeOnCompletion {
            appScope.launch { onActiveTaskFinished(id, job) }
        }
        job.start()
    }

    private suspend fun executeActiveTask(
        id: DownloadId,
        stopController: DownloadStopController,
    ) {
        val result = try {
            runner.run(id, stopController) { record, now ->
                DownloadRetryBackoffCalculator.nextAttemptAtEpochMs(now, record.retryCount, retryBackoffMillis)
            }
        } catch (_: CancellationException) {
            return
        }

        if (result is DownloadTaskRunResult.Failed) {
            schedulingMutex.withLock {
                val waiting = store.get(id)?.status as? DownloadStatus.RetryWaiting ?: return
                ensureRetryWaitTaskLocked(id, waiting.nextAttemptAtEpochMs)
            }
        }
    }

    private suspend fun onActiveTaskFinished(id: DownloadId, job: Job) {
        schedulingMutex.withLock {
            if (activeTasks[id.value]?.job !== job) return
            activeTasks.remove(id.value)
            dispatchEligibleTasksLocked()
        }
    }

    private fun ensureRetryWaitTaskLocked(
        id: DownloadId,
        nextAttemptAtEpochMs: Long,
    ) {
        if (retryWaitTasks.containsKey(id.value)) {
            return
        }

        val job = appScope.launch {
            try {
                val delayMillis = DownloadRetryBackoffCalculator.remainingDelayMillis(
                    now = clock.now(),
                    nextAttemptAtEpochMs = nextAttemptAtEpochMs,
                )
                if (delayMillis > 0L) {
                    delay(delayMillis)
                }
                onRetryWindowReached(
                    id = id,
                    expectedNextAttemptAtEpochMs = nextAttemptAtEpochMs,
                )
            } finally {
                schedulingMutex.withLock {
                    if (retryWaitTasks[id.value] === coroutineContext[Job]) retryWaitTasks.remove(id.value)
                }
            }
        }
        retryWaitTasks[id.value] = job
    }

    private suspend fun onRetryWindowReached(
        id: DownloadId,
        expectedNextAttemptAtEpochMs: Long,
    ) {
        schedulingMutex.withLock {
            retryWaitTasks.remove(id.value)
            val latest = store.get(id)
            val status = latest?.status as? DownloadStatus.RetryWaiting
            if (status != null && status.nextAttemptAtEpochMs == expectedNextAttemptAtEpochMs) {
                store.markQueued(
                    id = id,
                    now = clock.now(),
                    resetFailure = false,
                )
            }
            dispatchEligibleTasksLocked()
        }
    }

    private data class ActiveTask(
        val job: Job,
        val controller: MutableStopController,
    )
}

/**
 * 可变停止控制器，用于调度层向下载引擎传递暂停和取消信号。
 */
class MutableStopController : DownloadStopController {
    @Volatile
    override var reason: DownloadStopReason? = null
}
