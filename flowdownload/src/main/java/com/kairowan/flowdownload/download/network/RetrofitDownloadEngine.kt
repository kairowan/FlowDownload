package com.kairowan.flowdownload.download.network

import com.kairowan.flowdownload.download.model.Clock
import com.kairowan.flowdownload.download.model.PersistedDownload
import com.kairowan.flowdownload.download.storage.DownloadDestinationAccess
import com.kairowan.flowdownload.download.storage.LocalFileDownloadDestinationAccess
import okhttp3.ResponseBody
import retrofit2.Retrofit
import retrofit2.http.GET
import retrofit2.http.HeaderMap
import retrofit2.http.Streaming
import retrofit2.http.Url

/**
 * @author 浩楠
 * @date 2026/6/9
 *  描述: 基于 Retrofit 的下载引擎，负责在声明式接口层之上复用流式下载、断点续传和文件校验能力。
 */
class RetrofitDownloadEngine(
    private val clock: Clock,
    retrofit: Retrofit,
    private val progressThrottleMs: Long = 200L,
    private val destinationAccess: DownloadDestinationAccess = LocalFileDownloadDestinationAccess,
) : HttpDownloadEngine {
    private val service = retrofit.create(RetrofitDownloadApi::class.java)

    override suspend fun run(
        record: PersistedDownload,
        stopController: DownloadStopController,
        onProgress: suspend (DownloadProgressSample) -> Unit,
    ): DownloadTerminalResult = exchange(
        record, clock, progressThrottleMs, destinationAccess, stopController, onProgress,
    ) { headers ->
        val call = service.download(record.url, headers)
        DownloadCall(call::cancel) {
            val response = call.execute()
            DownloadResponse(response.code(), response.headers(), response.body() ?: response.errorBody())
        }
    }

    private interface RetrofitDownloadApi {
        @Streaming
        @GET
        fun download(@Url url: String, @HeaderMap headers: Map<String, String>): retrofit2.Call<ResponseBody>
    }
}
