package com.kairowan.flowdownload.download.network

import com.kairowan.flowdownload.download.model.Clock
import com.kairowan.flowdownload.download.model.DownloadFailure
import com.kairowan.flowdownload.download.model.DownloadFailureCategory
import com.kairowan.flowdownload.download.model.PersistedDownload
import com.kairowan.flowdownload.download.storage.DownloadDestinationAccess
import com.kairowan.flowdownload.download.storage.availableBytes
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.ResponseBody.Companion.toResponseBody

private class InvalidSegment : IOException()
private class RequestRejected(val failure: DownloadFailure) : IOException()

/** 并发写非重叠区间，全部完成后从头核验摘要。未完成的稀疏文件不能作为连续断点。 */
internal suspend fun parallelTransfer(
    record: PersistedDownload,
    clock: Clock,
    throttle: Long,
    access: DownloadDestinationAccess,
    stop: DownloadStopController,
    progress: suspend (DownloadProgressSample) -> Unit,
    newCall: (Map<String, String>) -> DownloadCall,
): DownloadTerminalResult? {
    val base = DownloadTransferSupport.buildRequestHeaders(record, 0)
    val file = File(record.tempDestination)
    fun checkHttp(response: DownloadResponse) {
        if (response.code !in 200..299 && response.code != 416) {
            val code = response.code
            throw RequestRejected(DownloadFailure(
                DownloadTransferSupport.classifyHttpFailure(code), "HTTP $code",
                code >= 500 || code == 429 || code == 408, retryAfter(response.headers["Retry-After"], clock.now()),
            ))
        }
    }
    try {
        val probe = newCall(base + ("Range" to "bytes=0-0")).consume { response ->
            checkHttp(response)
            if (response.code != 206) return@consume null
            val total = response.headers["Content-Range"]?.takeIf { it.startsWith("bytes 0-0/") }
                ?.substringAfter('/')?.toLongOrNull() ?: return@consume null
            val tag = response.headers["ETag"]?.takeIf { it.startsWith('"') && it.endsWith('"') }
                ?: return@consume null
            Triple(total, tag, response.headers["Content-Type"])
        } ?: return null
        val (total, tag, mime) = probe
        if (total < record.parallelism) return null
        val available = access.availableBytes(file)
        if (available != null && total - file.length() > available) {
            throw RequestRejected(DownloadFailure(DownloadFailureCategory.DISK_FULL, "Not enough space", false))
        }
        DownloadTransferSupport.resetTempFile(file)
        val mutex = Mutex()
        var completed = 0L
        var last = clock.now()
        val window = SpeedWindow(last, 0)
        progress(DownloadProgressSample(0L, total, null, last, tag, null, mime))
        val width = total / record.parallelism
        coroutineScope {
            List(record.parallelism) { index ->
                async {
                    val first = width * index
                    val end = if (index == record.parallelism - 1) total - 1 else first + width - 1
                    val headers = base + mapOf("Range" to "bytes=$first-$end", "If-Range" to tag)
                    newCall(headers).consume { response ->
                        checkHttp(response)
                        if (response.code != 206 || response.headers["ETag"] != tag ||
                            response.headers["Content-Range"] != "bytes $first-$end/$total") throw InvalidSegment()
                        val input = response.body?.byteStream() ?: throw InvalidSegment()
                        RandomAccessFile(file, "rw").use { out ->
                            out.seek(first)
                            var remaining = end - first + 1
                            val buffer = ByteArray(65536)
                            while (remaining > 0) {
                                coroutineContext.ensureActive()
                                DownloadTransferSupport.throwIfStopped(stop)
                                val size = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                                if (size <= 0) throw InvalidSegment()
                                out.write(buffer, 0, size)
                                remaining -= size
                                mutex.withLock {
                                    completed += size
                                    val now = clock.now()
                                    if (now - last >= throttle) {
                                        progress(DownloadProgressSample(completed, total, window.speed(now, completed),
                                            now, tag, null, mime))
                                        last = now
                                    }
                                }
                            }
                            if (input.read() != -1) throw InvalidSegment()
                        }
                    }
                }
            }.awaitAll()
        }
        return DownloadTransferSupport.downloadBody(
            clock, throttle, ByteArray(0).toResponseBody(), file, total, total, tag, null, mime, stop,
            true, record.destination, record.displayName, record.overwriteExisting, access,
            record.expectedSha256, 0L, progress,
        )
    } catch (_: InvalidSegment) {
        // 服务端忽略区间或资源发生变化时，退回完整请求。
        return null
    } catch (error: RequestRejected) {
        return DownloadTerminalResult.Failed(error.failure, 0, null, null, null)
    }
}
