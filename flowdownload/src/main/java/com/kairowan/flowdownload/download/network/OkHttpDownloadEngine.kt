package com.kairowan.flowdownload.download.network

import com.kairowan.flowdownload.download.model.Clock
import com.kairowan.flowdownload.download.model.PersistedDownload
import com.kairowan.flowdownload.download.storage.DownloadDestinationAccess
import com.kairowan.flowdownload.download.storage.LocalFileDownloadDestinationAccess
import okhttp3.Request

/**
 * @author 浩楠
 * @date 2026/6/9
 *  描述: 基于 OkHttp 的下载引擎，负责 Range 续传、重定向处理与流式落盘。
 */
class OkHttpDownloadEngine(
    private val clock: Clock,
    private val client: okhttp3.OkHttpClient,
    private val progressThrottleMs: Long = 200L,
    private val destinationAccess: DownloadDestinationAccess = LocalFileDownloadDestinationAccess,
) : HttpDownloadEngine {
    override suspend fun run(
        record: PersistedDownload,
        stopController: DownloadStopController,
        onProgress: suspend (DownloadProgressSample) -> Unit,
    ): DownloadTerminalResult = exchange(
        record, clock, progressThrottleMs, destinationAccess, stopController, onProgress,
    ) { headers ->
        val request = Request.Builder().url(record.url).apply {
            headers.forEach { (name, value) -> header(name, value) }
        }.build()
        val call = client.newCall(request)
        DownloadCall(call::cancel) {
            val response = call.execute()
            DownloadResponse(response.code, response.headers, response.body)
        }
    }
}
