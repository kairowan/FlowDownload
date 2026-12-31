package com.kairowan.flowdownload

import android.net.Uri
import androidx.work.testing.TestListenableWorkerBuilder
import com.kairowan.flowdownload.download.worker.DownloadWorker
import com.kairowan.flowdownload.download.worker.DownloadWorkDataCodec
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.kairowan.flowdownload.download.model.DownloadRequest
import com.kairowan.flowdownload.download.model.DownloadStatus
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class DeviceDownloadTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "flow-test-${UUID.randomUUID()}"
    private val url = "https://origin.invalid/file"

    private fun client(mode: DownloadRuntimeMode) = FlowDownload.initialize(
        context,
        FlowDownloadConfig(
            databaseName = "$name.db", runtimeMode = mode, autoRecoverQueuedDownloads = false,
            notification = FlowDownloadNotificationConfig(enabled = false),
        ),
        object : FlowDownloadHttpComponentFactory {
            override fun createOkHttpClient(config: FlowDownloadConfig, builder: OkHttpClient.Builder) =
                builder.addInterceptor { chain ->
                    val request = chain.request()
                    val code = when {
                        request.url.host == "mirror.invalid" && request.header("Authorization") != null -> 403
                        request.url.host == "origin.invalid" && request.header("Authorization") != null -> 503
                        else -> 200
                    }
                    Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code)
                        .message("fixture").body("abc".toResponseBody()).build()
                }.build()
        },
    )

    @After fun reset() {
        FlowDownload.reset()
        FlowDownload.clearHttpComponentFactory()
    }

    @Test fun workerUsesEncryptedMirrorWithoutForwardingCredentials() = runBlocking {
        val client = client(DownloadRuntimeMode.WORK_MANAGER)
        val target = File(context.cacheDir, name)
        val request = DownloadRequest(
            url = url, destination = target.path, maxRetries = 0,
            headers = mapOf("Authorization" to "test-only"),
            mirrorUrls = listOf("https://mirror.invalid/file?token=test-only"),
            expectedSha256 = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
        )
        // 在离线设备上直接执行真实 Worker，不依赖模拟器网络通过系统验证。
        val components = FlowDownloadComponents.create(context, client.config)
        try {
            components.store.insertQueued(request, System.currentTimeMillis())
            val worker = TestListenableWorkerBuilder<DownloadWorker>(
                context, inputData = DownloadWorkDataCodec.encode(request.id, client.config),
            ).build()
            assertEquals(androidx.work.ListenableWorker.Result.success(), withTimeout(15000) { worker.doWork() })
        } finally {
            components.database.close()
        }
        val task = client.task(request.id)
        val result = withTimeout(15000) { task.await() }
        assertEquals(DownloadStatus.Success, result?.status)
        assertEquals("abc", target.readText())
        task.remove(deleteFinalFile = true)
        assertFalse(target.exists())
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    fun mediaStorePublishesAndRemovesOnlyTestItem() = runBlocking {
        val client = client(DownloadRuntimeMode.IN_PROCESS)
        val task = client.downloadToDownloads(url, "$name.txt")
        val result = withTimeout(15000) { task.await() }!!
        assertEquals(DownloadStatus.Success, result.status)
        val uri = Uri.parse(result.destination)
        assertEquals("abc", context.contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() })
        task.remove(deleteFinalFile = true)
        assertTrue(context.contentResolver.query(uri, arrayOf("_id"), null, null, null)?.use { it.count == 0 } != false)
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    fun cancellingScheduledMediaDownloadCleansEmptyPlaceholder() = runBlocking {
        val client = client(DownloadRuntimeMode.IN_PROCESS)
        val request = FlowDownloadMediaStore.downloads(context, url, "$name.txt", overwriteExisting = false)
            .copy(startAtEpochMs = System.currentTimeMillis() + 86400000)
        val uri = Uri.parse(request.destination)
        val task = client.download(request)
        task.cancel()
        assertEquals(DownloadStatus.Cancelled, task.snapshot()?.status)
        assertTrue(context.contentResolver.query(uri, arrayOf("_id"), null, null, null)?.use { it.count == 0 } != false)
    }
}
