package com.kairowan.flowdownload.download.network

import com.kairowan.flowdownload.download.model.Clock
import com.kairowan.flowdownload.download.model.DownloadFailureCategory
import com.kairowan.flowdownload.download.model.PersistedDownload
import com.kairowan.flowdownload.download.storage.DownloadDestinationAccess
import java.io.File
import java.io.IOException
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Headers
import okhttp3.ResponseBody

internal class DownloadResponse(val code: Int, val headers: Headers, val body: ResponseBody?)

internal class DownloadCall(val cancel: () -> Unit, val execute: () -> DownloadResponse)

/** 取消时打断阻塞中的连接和读取，直到响应体消费完毕都保留取消监听。 */
internal suspend fun <T> DownloadCall.consume(
    block: suspend (DownloadResponse) -> T,
): T = coroutineScope {
    val listener = launch(start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            this@consume.cancel()
        }
    }
    try {
        val response = execute()
        response.body.use { block(response) }
    } finally {
        listener.cancel()
    }
}

private val rangePattern = Regex("""bytes (\d+)-(\d+)/(\d+)""", RegexOption.IGNORE_CASE)

private fun completeRange(
    headers: Headers,
    offset: Long,
    length: Long?,
    record: PersistedDownload,
): Long? {
    val parts = rangePattern.matchEntire(headers["Content-Range"] ?: return null)?.groupValues ?: return null
    val start = parts[1].toLongOrNull() ?: return null
    val end = parts[2].toLongOrNull() ?: return null
    val total = parts[3].toLongOrNull() ?: return null
    if (start != offset || end < start || end != total - 1) return null
    if (length != null && length != total - start) return null
    if (record.totalBytes != null && record.totalBytes != total) return null
    if (record.expectedSha256 == null) {
        if (record.eTag?.startsWith('"') == true) {
            if (headers["ETag"] != record.eTag) return null
        } else if (headers["Last-Modified"] != record.lastModified) return null
    }
    return total
}

internal suspend fun exchange(
    record: PersistedDownload,
    clock: Clock,
    throttle: Long,
    access: DownloadDestinationAccess,
    stop: DownloadStopController,
    progress: suspend (DownloadProgressSample) -> Unit,
    newCall: (Map<String, String>) -> DownloadCall,
): DownloadTerminalResult = withContext(Dispatchers.IO) {
    val file = File(record.tempDestination)
    val support = DownloadTransferSupport
    fun fail(category: DownloadFailureCategory, message: String, retryable: Boolean = false) =
        support.failedResult(
            category, message, retryable, record.bytesDownloaded, record.totalBytes, record.eTag, record.lastModified,
        )

    try {
        if (java.nio.file.Files.isSymbolicLink(file.toPath())) {
            return@withContext fail(DownloadFailureCategory.FILE_CONFLICT, "Invalid temporary file")
        }
        access.prepareDestination(record.destination, file)
        if (!record.overwriteExisting && access.exists(record.destination)) {
            return@withContext fail(DownloadFailureCategory.FILE_CONFLICT, "Destination already exists")
        }
    } catch (error: IOException) {
        return@withContext support.failedStorageResult(
            error, "Cannot prepare download", record.bytesDownloaded, record.totalBytes, record.eTag, record.lastModified,
        )
    }

    // 新任务不能继承同路径上其他任务遗留的分片。仅对已有断点的任务发送 Range。
    val validated = record.expectedSha256 != null ||
        record.eTag?.let { it.length >= 2 && it.first() == '"' && it.last() == '"' } == true ||
        !record.lastModified.isNullOrBlank()
    var offset = if (validated && record.bytesDownloaded > 0) file.length() else 0L
    try {
        if (record.parallelism > 1) {
            requireNotNull(record.expectedSha256)
            coroutineContext.ensureActive()
            support.throwIfStopped(stop)
            parallelTransfer(record, clock, throttle, access, stop, progress, newCall)?.let { return@withContext it }
            offset = 0L
        }
        repeat(2) {
            coroutineContext.ensureActive()
            support.throwIfStopped(stop)
            val result = newCall(support.buildRequestHeaders(record, offset)).consume { response ->
                val code = response.code
                val headers = response.headers
                val length = response.body?.contentLength()?.takeIf { it >= 0L }
                // 416 不能证明临时文件内容正确。重新获取完整响应，统一走长度和摘要校验。
                val total = when {
                    code == 416 && offset > 0 -> return@consume null
                    code == 206 && offset > 0 -> completeRange(headers, offset, length, record)
                        ?: return@consume null
                    code == 206 -> return@consume fail(DownloadFailureCategory.RANGE_NOT_SATISFIABLE, "Invalid range")
                    code !in 200..299 -> {
                        val failed = fail(support.classifyHttpFailure(code), "HTTP $code", code >= 500 || code == 408 || code == 429)
                        return@consume failed.copy(failure = failed.failure.copy(
                            retryAfterEpochMs = retryAfter(headers["Retry-After"], clock.now()),
                        ))
                    }
                    else -> length
                }
                val append = code == 206
                support.downloadBody(
                    clock = clock,
                    progressThrottleMs = throttle,
                    body = response.body,
                    tempFile = file,
                    initialBytes = if (append) offset else 0,
                    totalBytes = total,
                    eTag = headers["ETag"] ?: record.eTag.takeIf { append },
                    lastModified = headers["Last-Modified"] ?: record.lastModified.takeIf { append },
                    mimeType = response.body?.contentType()?.toString() ?: record.mimeType,
                    stopController = stop,
                    append = append,
                    destination = record.destination,
                    displayName = record.displayName,
                    overwriteExisting = record.overwriteExisting,
                    destinationAccess = access,
                    expectedSha256 = record.expectedSha256,
                    limitBytesPerSecond = record.limitBytesPerSecond,
                    onProgress = progress,
                )
            }
            if (result != null) return@withContext result
            offset = 0L
        }
        fail(DownloadFailureCategory.RANGE_NOT_SATISFIABLE, "Invalid range")
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        coroutineContext.ensureActive()
        support.throwIfStopped(stop)
        val category = support.classifyThrowable(error)
        fail(category, "Download failed: $category", support.isRetryable(error))
    }
}
