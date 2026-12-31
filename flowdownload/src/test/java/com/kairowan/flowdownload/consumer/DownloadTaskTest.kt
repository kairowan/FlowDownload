package com.kairowan.flowdownload.consumer

import com.kairowan.flowdownload.*
import android.net.Uri
import androidx.room.Room
import com.kairowan.flowdownload.FlowDownloadClient
import com.kairowan.flowdownload.FlowDownloadConfig
import com.kairowan.flowdownload.download
import com.kairowan.flowdownload.download.data.DefaultDownloadRepository
import com.kairowan.flowdownload.download.data.DownloadScheduler
import com.kairowan.flowdownload.download.data.RoomDownloadStore
import com.kairowan.flowdownload.download.data.local.DownloadDatabase
import com.kairowan.flowdownload.download.model.*
import com.kairowan.flowdownload.download.network.*
import com.kairowan.flowdownload.download.storage.AndroidDownloadDestinationAccess
import com.kairowan.flowdownload.task
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DownloadTaskTest {
    @get:Rule val folder = TemporaryFolder()
    private val url = "https://example.invalid/file"
    private val context = RuntimeEnvironment.getApplication()
    private val db = Room.inMemoryDatabaseBuilder(context, DownloadDatabase::class.java).build()
    private val store = RoomDownloadStore(db)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val idleEngine = object : HttpDownloadEngine {
        override suspend fun run(
            record: PersistedDownload,
            stopController: DownloadStopController,
            onProgress: suspend (DownloadProgressSample) -> Unit,
        ): DownloadTerminalResult = awaitCancellation()
    }

    private fun client(engine: HttpDownloadEngine = idleEngine): FlowDownloadClient {
        val scheduler = DownloadScheduler(store, scope, engine, SystemClock, retryBackoffMillis = 50)
        return DefaultDownloadRepository(
            store, scheduler, scope, SystemClock,
            FlowDownloadConfig(autoPauseInterruptedDownloads = false, autoRecoverQueuedDownloads = false),
            destinationAccess = AndroidDownloadDestinationAccess(context),
        )
    }

    @After fun close() {
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        db.close()
    }

    private fun httpClient(statusCode: () -> Int): FlowDownloadClient {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(statusCode()).message("fixture").body("ok".toResponseBody()).build()
        }.build()
        return client(OkHttpDownloadEngine(SystemClock, http))
    }

    @Test fun awaitReturnsFinalFailureAfterLastAttempt() = runBlocking {
        val attempts = AtomicInteger()
        val client = httpClient {
            attempts.incrementAndGet()
            503
        }
        val task = client.download(DownloadRequest(url = url, destination = File(folder.root, "file").path, maxRetries = 1))
        val result = withTimeout(5000) { task.await() }
        assertTrue(result?.status is DownloadStatus.Failed)
        assertEquals(1, result?.retryCount)
        assertEquals(2, attempts.get())
    }

    @Test fun awaitSurvivesRetryAndRemovalKeepsFile() = runBlocking {
        val attempts = AtomicInteger()
        val client = httpClient { if (attempts.incrementAndGet() == 1) 503 else 200 }
        val file = File(folder.root, "sub/file")
        val task = client.download(url, file)
        val result = withTimeout(5000) { task.await() }
        assertEquals(DownloadStatus.Success, result?.status)
        assertEquals(1, result?.retryCount)
        assertEquals(2, attempts.get())
        assertEquals("ok", file.readText())
        assertEquals(100, task.progress.first())
        assertEquals(result, client.task(task.id).await())
        task.remove()
        assertNull(task.await())
        assertTrue(runCatching { client.download(url, file.path) }.exceptionOrNull() is IllegalStateException)
        assertEquals("ok", file.readText())
    }

    @Test fun reusedTaskControlsOriginalAndWaitingIsIndependent() = runBlocking {
        withTimeout(5000) {
            val client = client()
            val path = File(folder.root, "file").path
            val original = client.download(url, path)
            val task = client.download(
                DownloadRequest(url = url, destination = path, conflictPolicy = DownloadConflictPolicy.REUSE_EXISTING),
            )
            assertEquals(original.id, task.id)
            task.snapshots.first { it?.status == DownloadStatus.Starting }
            assertNull(task.progress.first())
            val waiter = async(start = CoroutineStart.UNDISPATCHED) { task.await() }
            waiter.cancelAndJoin()
            task.pause()
            assertEquals(DownloadStatus.Paused, original.snapshot()?.status)
            val result = async(start = CoroutineStart.UNDISPATCHED) { task.await() }
            task.resume()
            task.snapshots.first { it?.status == DownloadStatus.Starting }
            task.cancel()
            assertEquals(DownloadStatus.Cancelled, result.await()?.status)
        }
    }

    @Test fun contentUriIsPreservedAndFileUriIsRejected() = runBlocking {
        val client = client()
        val uri = Uri.parse("content://downloads/document/7")
        val task = client.download(url, uri, overwriteExisting = true)
        assertEquals(uri.toString(), task.snapshot()?.destination)
        val invalid = Uri.fromFile(File(folder.root, "file"))
        assertTrue(runCatching { client.download(url, invalid) }.exceptionOrNull() is IllegalArgumentException)
        for (target in listOf(invalid.toString(), "content:///missing-authority")) {
            assertTrue(runCatching { client.download(url, target) }.exceptionOrNull() is IllegalArgumentException)
        }
    }

    @Test fun oldRecordMustNotDeleteNewDownload() = runBlocking {
        val client = httpClient { 200 }
        val file = File(folder.root, "file")
        val old = client.download(url, file)
        assertEquals(DownloadStatus.Success, withTimeout(5000) { old.await() }?.status)
        val newer = client.download(url+"2", file, overwriteExisting = true)
        assertEquals(DownloadStatus.Success, withTimeout(5000) { newer.await() }?.status)
        old.remove(deleteFinalFile = true)
        assertTrue("new task file should survive", file.exists())
    }

    @Test fun existingPartMustNotBeOverwritten() = runBlocking {
        val client = httpClient { 200 }
        val file = File(folder.root, "file")
        val existing = File(folder.root, "file.part")
        existing.writeText("unrelated")
        val task = runCatching { client.download(url, file) }.getOrNull()
        if (task != null) withTimeout(5000) { task.await() }
        assertEquals("unrelated", existing.takeIf { it.exists() }?.readText())
    }

    @Test fun unvalidatedResume() = runBlocking {
        val target = File(folder.root, "file")

        val req = DownloadRequest(url = url, destination = target.path)
        val record = com.kairowan.flowdownload.download.data.DownloadMapper.run {
            entityToPersisted(requestToEntity(req, 1)).copy(bytesDownloaded = 3L, totalBytes = 6L)
        }
        File(record.tempDestination).writeText("abc")
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val resume = chain.request().header("Range") != null
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if (resume) 206 else 200).message("fixture")
                .apply { if (resume) header("Content-Range", "bytes 3-5/6") }
                .body((if(resume) "XYZ" else "UVWXYZ").toResponseBody()).build()
        }.build()
        val engine = OkHttpDownloadEngine(SystemClock, http)
        val result = engine.run(record, com.kairowan.flowdownload.download.data.MutableStopController()) {}
        assertTrue(result is DownloadTerminalResult.Success)
        assertEquals("UVWXYZ", target.readText())
    }

    @Test fun retryAfterExhaustionResetsOnlyAutomaticBudget() = runBlocking {
        val attempts = AtomicInteger()
        val client = httpClient { if (attempts.incrementAndGet() <= 2) 503 else 200 }
        val file = File(folder.root, "retry")
        val task = client.download(url, file) {
            maxRetries = 1
            group = "batch"
        }
        val first = withTimeout(5000) { task.awaitResult() } as DownloadResult.Failure
        assertTrue(first.snapshot.canRetry)
        task.retry()
        val second = withTimeout(5000) { task.awaitResult() } as DownloadResult.Success
        assertEquals(0, second.snapshot.retryCount)
        assertEquals(100, client.groupProgress("batch").first())
        assertEquals(3, attempts.get())
        task.remove(deleteFinalFile = true)
        assertFalse(file.exists())
        assertEquals(DownloadResult.Removed, task.awaitResult())
    }

    @Test fun refreshedUrlStaysOnOriginAndLogsHaveNoCredentials() = runBlocking {
        val logs = mutableListOf<String>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if (chain.request().url.query == "signed=secret") 200 else 403)
                .message("fixture").body("ok".toResponseBody()).build()
        }.build()
        FlowDownload.logger = { logs.add(it) }
        FlowDownload.refreshUrl = { "$url?signed=secret" }
        try {
            val client = client(OkHttpDownloadEngine(SystemClock, http))
            val result = withTimeout(5000) { client.downloadAndAwait(url, File(folder.root, "refresh")) }
            assertTrue(result is DownloadResult.Success)
            assertTrue(logs.isNotEmpty() && logs.none { "secret" in it || url in it })
        } finally {
            FlowDownload.refreshUrl = null
            FlowDownload.logger = null
        }
    }

    @Test fun cacheShortcutRejectsTraversalAndExpiredRecordsKeepFiles() = runBlocking {
        val client = httpClient { 200 }
        assertTrue(runCatching { client.downloadToCache(url, "../unsafe") }.exceptionOrNull() is IllegalArgumentException)
        val task = client.downloadToCache(url, "test-${DownloadId.newId().value}")
        val file = File(withTimeout(5000) { task.await() }!!.destination)
        assertTrue(file.exists())
        assertEquals(1, client.clearExpired(Long.MAX_VALUE))
        assertTrue(file.exists())
        assertNull(task.snapshot())
    }

    @Test fun increasedConcurrencyDispatchesWaitingTaskWithoutInterruptingOthers() = runBlocking {
        val client = client()
        client.setMaxConcurrentDownloads(1)
        val first = client.download(url, File(folder.root, "one"))
        val next = client.download(url, File(folder.root, "two"))
        withTimeout(5000) {
            first.snapshots.first { it?.status == DownloadStatus.Starting }
            assertEquals(DownloadStatus.Queued, next.snapshot()?.status)
            client.setMaxConcurrentDownloads(2)
            next.snapshots.first { it?.status == DownloadStatus.Starting }
            client.setMaxConcurrentDownloads(1)
            assertEquals(DownloadStatus.Starting, first.snapshot()?.status)
            assertEquals(DownloadStatus.Starting, next.snapshot()?.status)
            client.cancelAll()
        }
    }

    @Test fun throttlingResponseWaitsUntilServerDeadline() = runBlocking {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(429).header("Retry-After", "60").message("busy").body("".toResponseBody()).build()
        }.build()
        val client = client(OkHttpDownloadEngine(SystemClock, http))
        val before = System.currentTimeMillis()
        val task = client.download(url, File(folder.root, "rate"))
        val waiting = withTimeout(5000) { task.snapshots.first { it?.status is DownloadStatus.RetryWaiting } }
        assertTrue(waiting!!.nextAttemptAtEpochMs!! >= before + 60_000)
        task.cancel()
        assertEquals(DownloadResult.Cancelled, task.awaitResult())
    }

    @Test fun externallyChangedFileSurvivesExplicitRemoval() = runBlocking {
        val target = File(folder.root, "changed")
        val task = httpClient { 200 }.download(url, target)
        assertEquals(DownloadStatus.Success, withTimeout(5000) { task.await() }?.status)
        target.writeText("xx")
        task.remove(deleteFinalFile = true)
        assertEquals("xx", target.readText())
    }
}
