package com.kairowan.flowdownload

import com.kairowan.flowdownload.download.data.DownloadMapper
import com.kairowan.flowdownload.download.data.MutableStopController
import com.kairowan.flowdownload.download.model.*
import com.kairowan.flowdownload.download.network.*
import com.kairowan.flowdownload.download.storage.LocalFileDownloadDestinationAccess
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import retrofit2.Retrofit
import java.io.File
import java.io.IOException

class DownloadIntegrityTest {
    @get:Rule val folder = TemporaryFolder()

    private fun transfer(retrofit: Boolean, code: Int, range: String, body: String, sha: String? = null) {
        val target = File(folder.root, "file")
        val request = DownloadRequest(
            url = "https://example.invalid/file",
            destination = target.path,
            expectedSha256 = sha,
        )
        val record = DownloadMapper.entityToPersisted(DownloadMapper.requestToEntity(request, 1))
            .copy(bytesDownloaded = 3L, totalBytes = 6L, eTag = "\"v1\"")
        File(record.tempDestination).writeText("abc")
        val ranges = mutableListOf<String?>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            ranges.add(chain.request().header("Range"))
            val resumed = chain.request().header("Range") != null
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if (resumed) code else 200).message("fixture")
                .apply { if (resumed) header("Content-Range", range) }
                .header("ETag", "\"v1\"")
                .body((if (resumed) body else "abcdef").toResponseBody()).build()
        }.build()
        val engine: HttpDownloadEngine = if (retrofit) {
            RetrofitDownloadEngine(SystemClock, Retrofit.Builder().baseUrl("https://example.invalid/")
                .client(client).build())
        } else OkHttpDownloadEngine(SystemClock, client)
        val result = runBlocking { engine.run(record, MutableStopController()) {} }
        val actual = target.takeIf { it.isFile }?.readText()
        assertEquals("bytes=3-", ranges.first())
        if (code == 416 || code == 206 && range != "bytes 3-5/6") {
            assertEquals(listOf("bytes=3-", null), ranges)
        } else {
            assertEquals(1, ranges.size)
        }
        if (sha != null) {
            assertEquals(DownloadFailureCategory.CHECKSUM_MISMATCH, (result as DownloadTerminalResult.Failed).failure.category)
            assertFalse(target.exists())
        } else {
            assertTrue(result is DownloadTerminalResult.Success)
            assertEquals("abcdef", actual)
        }
    }

    @Test fun okHttpValid() = transfer(false, 206, "bytes 3-5/6", "def")
    @Test fun retrofitValid() = transfer(true, 206, "bytes 3-5/6", "def")
    @Test fun okHttpChecksumControl() = transfer(false, 206, "bytes 3-5/6", "def", "0".repeat(64))
    @Test fun retrofitChecksumControl() = transfer(true, 206, "bytes 3-5/6", "def", "0".repeat(64))
    @Test fun okHttpOverlap() = transfer(false, 206, "bytes 0-2/6", "abc")
    @Test fun retrofitOverlap() = transfer(true, 206, "bytes 0-2/6", "abc")
    @Test fun okHttpShortRange() = transfer(false, 206, "bytes 3-4/6", "de")
    @Test fun retrofitShortRange() = transfer(true, 206, "bytes 3-4/6", "de")
    @Test fun okHttp416() = transfer(false, 416, "bytes */3", "", "0".repeat(64))
    @Test fun retrofit416() = transfer(true, 416, "bytes */3", "", "0".repeat(64))

    @Test fun ignoredRangeUsesFullResponseOnce() = transfer(true, 200, "", "abcdef")

    @Test fun networkErrorsNeverExposeCredentials() = runBlocking {
        val request = DownloadRequest(url = "https://example.invalid/file", destination = folder.newFolder().path + "/file")
        val task = DownloadMapper.entityToPersisted(DownloadMapper.requestToEntity(request, 1))
            .copy(url = request.url + "?signature=private", headers = mapOf("Authorization" to "Bearer secret"))
        for (code in listOf(401, 500, null)) {
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                if (code == null) throw IOException("error ${task.url} ${task.headers}")
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(code).message("private").body("secret".toResponseBody()).build()
            }.build()
            val engine = OkHttpDownloadEngine(SystemClock, client)
            val result = engine.run(task, MutableStopController()) {} as DownloadTerminalResult.Failed
            assertFalse(result.failure.message.contains("private"))
            assertFalse(result.failure.message.contains("secret"))
            assertFalse(DownloadMapper.persistedToSnapshot(task).url.contains("signature"))
        }
    }

    @Test fun failedReplacePreservesOriginal() {
        val old = folder.newFile("original").apply { writeText("old") }
        val missing = File(folder.root, "missing.part")
        assertThrows(IOException::class.java) {
            LocalFileDownloadDestinationAccess.finalizeDownload(missing, old.path, true)
        }
        assertTrue("old file missing", old.exists())
        assertEquals("old", old.readText())
    }

    @Test fun parallelRangesAreVerifiedBeforePublication() = runBlocking {
        val text = "abcdefghijkl"
        val target = File(folder.root, "parallel")
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
            .joinToString("") { "%02x".format(it) }
        val req = DownloadRequest(url = "https://example.invalid/data", destination = target.path,
            expectedSha256 = sha, parallelism = 3)
        val record = DownloadMapper.entityToPersisted(DownloadMapper.requestToEntity(req, 1))
        val ranges = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val range = chain.request().header("Range")!!.removePrefix("bytes=")
            ranges.add(range)
            val (start, end) = range.split('-').map(String::toInt)
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(206).message("partial").header("ETag", "\"v1\"")
                .header("Content-Range", "bytes $range/12")
                .body(text.substring(start, end + 1).toResponseBody()).build()
        }.build()
        val result = OkHttpDownloadEngine(SystemClock, http).run(record, MutableStopController()) {}
        assertTrue(result is DownloadTerminalResult.Success)
        assertEquals(text, target.readText())
        assertEquals(setOf("0-0", "0-3", "4-7", "8-11"), ranges.toSet())
    }

    @Test fun retryAfterAndSlidingSpeed() {
        assertEquals(3100L, retryAfter("3", 100L))
        assertEquals(1000L, retryAfter("Thu, 1 Jan 1970 00:00:01 GMT", 100L))
        assertNull(retryAfter("-1", 100L))
        val window = SpeedWindow(0, 0)
        assertEquals(1000L, window.speed(1000, 1000))
        assertEquals(100L, window.speed(4000, 1300))
    }

    @Test fun lowSpaceIsRejectedBeforeTransfer() = runBlocking {
        val target = File(folder.root, "large")
        val request = DownloadRequest(url = "https://example.invalid/large", destination = target.path)
        val record = DownloadMapper.entityToPersisted(DownloadMapper.requestToEntity(request, 1))
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val huge = object : okhttp3.ResponseBody() {
                override fun contentType() = null
                override fun contentLength() = Long.MAX_VALUE
                override fun source() = okio.Buffer()
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("fixture").body(huge).build()
        }.build()
        val result = OkHttpDownloadEngine(SystemClock, http).run(record, MutableStopController()) {}
        assertEquals(DownloadFailureCategory.DISK_FULL, (result as DownloadTerminalResult.Failed).failure.category)
        assertFalse(File(record.tempDestination).exists())
    }
}
