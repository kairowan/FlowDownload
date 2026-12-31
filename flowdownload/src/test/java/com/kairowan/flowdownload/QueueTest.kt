package com.kairowan.flowdownload

import androidx.room.Room
import com.kairowan.flowdownload.download.data.*
import com.kairowan.flowdownload.download.data.local.DownloadDatabase
import com.kairowan.flowdownload.download.model.*
import com.kairowan.flowdownload.download.network.*
import com.kairowan.flowdownload.download.worker.buildDownloadWork
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.*
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class QueueTest {
    @get:Rule val folder = TemporaryFolder()
    private val db = Room.inMemoryDatabaseBuilder(
        RuntimeEnvironment.getApplication(), DownloadDatabase::class.java,
    ).build()
    private val store = RoomDownloadStore(db)
    private val dispatcher = StandardTestDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val engine = object : HttpDownloadEngine {
        override suspend fun run(
            record: PersistedDownload,
            stopController: DownloadStopController,
            onProgress: suspend (DownloadProgressSample) -> Unit,
        ): DownloadTerminalResult = awaitCancellation()
    }

    private fun repository(): DefaultDownloadRepository {
        val scheduler = DownloadScheduler(store, scope, engine, SystemClock, maxConcurrentDownloads = 1)
        return DefaultDownloadRepository(
            store, scheduler, scope, SystemClock,
            FlowDownloadConfig(autoPauseInterruptedDownloads = false, autoRecoverQueuedDownloads = false),
        )
    }

    private fun request(name: String) = DownloadRequest(
        url = "https://example.invalid/$name",
        destination = File(folder.root, name).path,
    )

    @After fun close() {
        scope.cancel()
        dispatcher.scheduler.runCurrent()
        db.close()
    }

    @Test fun pauseBeforeStartReleasesSlot() = runBlocking {
        val repo = repository()
        val first = repo.enqueue(request("one"))
        val second = repo.enqueue(request("two"))
        val pause = async(Dispatchers.IO) { repo.pause(first) }
        withTimeout(5000) {
            store.observe(first).first { it?.status == DownloadStatus.Paused }
            while (!pause.isCompleted) {
                dispatcher.scheduler.runCurrent()
                delay(5)
            }
            pause.await()
            while (repo.get(second)?.status == DownloadStatus.Queued) {
                dispatcher.scheduler.runCurrent()
                delay(5)
            }
        }
        Assert.assertEquals(DownloadStatus.Paused, repo.get(first)?.status)
        Assert.assertEquals(DownloadStatus.Starting, repo.get(second)?.status)
    }

    @Test fun duplicateIdAndAliasedPathsRejectEntireBatch() = runBlocking {
        val repo = repository()
        val first = request("one")
        repo.enqueue(first)
        for (invalid in listOf(
            request("two").copy(id = first.id), request("two").copy(destination = store.get(first.id)!!.tempDestination),
            request("two").copy(tempFilePath = first.destination),
            request("two").copy(tempFilePath = request("two").destination),
        )) {
            Assert.assertTrue(runCatching { repo.enqueue(listOf(request("three"), invalid)) }.isFailure)
        }
        Assert.assertEquals(File(first.destination).canonicalPath, repo.getAll().single().destination)
    }

    @Test fun concurrentRepositoriesCannotClaimSamePath() = runBlocking {
        val attempts = List(8) {
            async(Dispatchers.IO) { runCatching { repository().enqueue(request("file")) } }
        }.awaitAll()
        Assert.assertEquals(1, attempts.count { it.isSuccess })
        Assert.assertEquals(1, store.getActive().size)
    }

    @Test fun progressCannotClearStopRequestOrReviveTerminalTask() = runBlocking {
        val id = repository().enqueue(request("file"))
        Assert.assertTrue(store.markStarting(id, 1))
        Assert.assertFalse(store.markStarting(id, 2))
        store.markRunning(id, 12, 100, 10, null, null, null, 3)
        store.markCancelRequested(id, true, 4)
        store.markRunning(id, 30, 100, 10, null, null, null, 5)
        Assert.assertEquals(PendingStopReason.CANCEL, store.getStopRequest(id)?.reason)
        Assert.assertEquals(12L, store.get(id)?.bytesDownloaded)
        store.markCancelled(id, 6)
        store.markRunning(id, 45, 100, 10, null, null, null, 7)
        Assert.assertEquals(DownloadStatus.Cancelled, store.get(id)?.status)
    }

    @Test fun runningPauseResumeAndCancelPersistState() = runBlocking {
        val live = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val scheduler = DownloadScheduler(store, live, engine, SystemClock, maxConcurrentDownloads = 1)
        val repo = DefaultDownloadRepository(
            store, scheduler, live, SystemClock,
            FlowDownloadConfig(autoPauseInterruptedDownloads = false, autoRecoverQueuedDownloads = false),
        )
        try {
            withTimeout(5000) {
                val id = repo.enqueue(request("running"))
                store.observe(id).first { it?.status == DownloadStatus.Starting }
                repo.pause(id)
                Assert.assertEquals(DownloadStatus.Paused, repo.get(id)?.status)
                repo.resume(id)
                store.observe(id).first { it?.status == DownloadStatus.Starting }
                repo.cancel(id)
                Assert.assertEquals(DownloadStatus.Cancelled, repo.get(id)?.status)
                Assert.assertNull(store.getStopRequest(id))
            }
        } finally {
            live.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test fun oldRetryCannotTakePathBackFromNewTask() = runBlocking {
        val old = request("file")
        store.insertQueued(old, 1)
        store.markStarting(old.id, 2)
        val failure = DownloadFailure(DownloadFailureCategory.TIMEOUT, "timeout", true)
        store.markFailed(old.id, failure, 0, null, null, null, 3)
        val next = repository().enqueue(request("file"))
        Assert.assertFalse(store.markRetryWaiting(old.id, failure, 5, 4))
        Assert.assertEquals(next, store.getActive().single().id)
    }

    @Test fun idleAndRegularWorkCanBothBeBuilt() {
        for (idle in listOf(true, false)) {
            val task = request("file").copy(constraints = DownloadConstraints(requiresDeviceIdle = idle))
            val record = DownloadMapper.entityToPersisted(DownloadMapper.requestToEntity(task, 1))
            val work = buildDownloadWork(record, FlowDownloadConfig(runtimeMode = DownloadRuntimeMode.WORK_MANAGER))
            Assert.assertTrue(record.id.value in work.tags)
        }
    }

    @Test fun summaryMatchesSnapshotsAndSelectors() = runBlocking {
        val repo = repository()
        Assert.assertEquals(DownloadSummary.fromSnapshots(emptyList()), repo.getSummary())
        val one = request("one").copy(tag = "apk", group = "beta")
        val two = request("two").copy(group = "beta")
        val three = request("three")
        repo.enqueue(listOf(one, two, three))
        store.markStarting(one.id, 1)
        store.markRunning(one.id, 20, 100, 10, null, null, null, 2)
        store.markPaused(two.id, 3)
        store.markCancelled(three.id, 4)
        Assert.assertEquals(DownloadSummary.fromSnapshots(repo.getAll()), repo.getSummary())
        Assert.assertEquals(DownloadSummary.fromSnapshots(repo.getByTag("apk")), repo.observeSummaryByTag("apk").first())
        Assert.assertEquals(DownloadSummary.fromSnapshots(repo.getByGroup("beta")), repo.getSummaryByGroup("beta"))
    }

    @Test fun pausedReplacementReusesPathButNotOldTaskId() = runBlocking {
        val repo = repository()
        val original = request("one")
        store.insertQueued(original, 0)
        store.markPaused(original.id, 1)
        val reuse = request("one").copy(conflictPolicy = DownloadConflictPolicy.REUSE_EXISTING)
        Assert.assertEquals(original.id, repo.enqueue(reuse))
        val replacement = request("one").copy(conflictPolicy = DownloadConflictPolicy.REPLACE_EXISTING)
        repo.enqueue(replacement)
        Assert.assertEquals(replacement.id, repo.getAll().single().id)
    }

    @Test fun interruptedWorkerPreservesExplicitStops() = runBlocking {
        val id = repository().enqueue(request("one"))
        store.markStarting(id, 1)
        store.requeueInterrupted(id, 2)
        Assert.assertEquals(DownloadStatus.Queued, store.get(id)?.status)
        store.markStarting(id, 3)
        store.markPauseRequested(id, 4)
        store.requeueInterrupted(id, 5)
        Assert.assertEquals(DownloadStatus.Paused, store.get(id)?.status)
    }

    @Test fun migrationReplacesOnlyObsoleteWorker() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(app)
        val manager = androidx.work.WorkManager.getInstance(app)
        val record = request("one")
        store.insertQueued(record, 1)
        val name = com.kairowan.flowdownload.download.worker.DownloadWorkDataCodec.uniqueWorkName(record.id)
        val old = androidx.work.OneTimeWorkRequestBuilder<LegacyWorker>()
            .setInitialDelay(1, java.util.concurrent.TimeUnit.DAYS).build()
        manager.enqueueUniqueWork(name, androidx.work.ExistingWorkPolicy.KEEP, old).result.get()
        val scheduler = com.kairowan.flowdownload.download.worker.WorkManagerDownloadScheduler(
            app, store, FlowDownloadConfig(runtimeMode = DownloadRuntimeMode.WORK_MANAGER),
        )
        val current = withTimeout(5000) {
            scheduler.resumePending()
            val work = manager.getWorkInfosForUniqueWork(name).get().single { !it.state.isFinished }
            scheduler.resumePending()
            Assert.assertEquals(work.id, manager.getWorkInfosForUniqueWork(name).get().single { !it.state.isFinished }.id)
            work
        }
        Assert.assertNotEquals(old.id, current.id)
        Assert.assertTrue(com.kairowan.flowdownload.download.worker.DownloadWorker::class.java.name in current.tags)
    }

    class LegacyWorker(context: android.content.Context, parameters: androidx.work.WorkerParameters) :
        androidx.work.Worker(context, parameters) {
        override fun doWork() = Result.success()
    }

    @Test fun committedFileIsRecoveredOnlyWhenDigestMatches() = runBlocking {
        for (mode in listOf("foreground", "worker", "changed")) {
            val req = request(mode)
            store.insertQueued(req, 1)
            store.markStarting(req.id, 2)
            store.markRunning(req.id, 3, 3, 0, null, null, null, 3)
            Assert.assertTrue(store.prepareCommit(req.id, "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"))
            File(req.destination).writeText(if (mode == "changed") "xyz" else "abc")
            if (mode == "worker") store.requeueInterrupted(req.id, 4) else store.recoverInterrupted(4)
            val expected = if (mode == "changed") DownloadStatus.Paused else DownloadStatus.Success
            Assert.assertEquals(expected, store.get(req.id)?.status)
        }
    }

    @Test fun delayedAndPrioritizedTasksDoNotBlockEachOther() = runBlocking {
        val repo = repository()
        val delayed = request("later").copy(priority = 99, startAtEpochMs = 500)
        val ready = request("now")
        store.insertQueued(delayed, 1)
        store.insertQueued(ready, 2)
        Assert.assertEquals(listOf(ready.id), store.nextQueued(1, emptyList(), 499))
        Assert.assertEquals(listOf(delayed.id), store.nextQueued(1, emptyList(), 500))
        Assert.assertEquals(ready.id, repo.getPage(1).single().id)
        Assert.assertEquals(delayed.id, repo.getPage(1, 1).single().id)
        store.markStarting(ready.id, 1)
        store.markRunning(ready.id, 20, 100, 10, null, null, null, 2)
        Assert.assertEquals(8000L, repo.get(ready.id)?.remainingTimeMillis)
        Assert.assertEquals(0, repo.clearExpired(100))
    }

    @Test fun orphanCleanupOnlyRemovesRetainedFiles() = runBlocking {
        val repo = repository()
        val req = request("file")
        store.insertQueued(req, 1)
        val retained = File(store.get(req.id)!!.tempDestination)
        val unrelated = File(folder.root, ".flowdownload-unrelated.part")
        listOf(retained, unrelated).forEach { it.writeText("data") }
        store.markCancelled(req.id, 2)
        repo.remove(req.id, deletePartialFile = false)
        Assert.assertTrue(retained.exists())
        Assert.assertEquals(1, repo.clearOrphanedParts(Long.MAX_VALUE))
        Assert.assertFalse(retained.exists())
        Assert.assertEquals("data", unrelated.readText())
    }
}
