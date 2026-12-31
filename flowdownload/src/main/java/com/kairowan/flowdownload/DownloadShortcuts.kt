package com.kairowan.flowdownload

import android.net.Uri
import android.os.Build
import android.os.Environment
import com.kairowan.flowdownload.download.data.DefaultDownloadRepository
import com.kairowan.flowdownload.download.model.*
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** 仅用于单次构建，不在任务中保存回调。 */
class DownloadOptions internal constructor() {
    var priority = 0
    var maxRetries = 2
    var overwriteExisting = false
    var tag: String? = null
    var group: String? = null
    var expectedSha256: String? = null
    var conflictPolicy = DownloadConflictPolicy.REJECT
    var constraints = DownloadConstraints()
    var limitBytesPerSecond = 0L
    var startAtEpochMs = 0L
    var parallelism = 1
    var mirrorUrls: List<String> = emptyList()
    private val headers = mutableMapOf<String, String>()

    fun header(name: String, value: String) {
        headers[name] = value
    }

    /** 沿用 WorkManager 的非计费网络约束，包括非计费的有线网络。 */
    fun unmeteredOnly() {
        constraints = constraints.copy(networkType = DownloadNetworkType.UNMETERED)
    }

    fun wifiOnly() {
        constraints = constraints.copy(networkType = DownloadNetworkType.WIFI)
    }

    internal fun build(url: String, target: String) = DownloadRequest(
        url = url, destination = target, priority = priority, maxRetries = maxRetries,
        overwriteExisting = overwriteExisting, tag = tag, group = group, headers = headers.toMap(),
        expectedSha256 = expectedSha256, conflictPolicy = conflictPolicy, constraints = constraints,
        limitBytesPerSecond = limitBytesPerSecond, startAtEpochMs = startAtEpochMs,
        parallelism = parallelism, mirrorUrls = mirrorUrls.toList(),
    )
}

suspend fun FlowDownloadClient.download(url: String, destination: File, configure: DownloadOptions.() -> Unit) =
    download(DownloadOptions().apply(configure).build(url, destination.absolutePath))

suspend fun FlowDownloadClient.download(url: String, destination: String, configure: DownloadOptions.() -> Unit) =
    download(DownloadOptions().apply(configure).build(url, destination))

suspend fun FlowDownloadClient.download(url: String, destination: Uri, configure: DownloadOptions.() -> Unit): DownloadTask {
    require(destination.scheme.equals("content", true) && !destination.authority.isNullOrBlank())
    return download(url, destination.toString(), configure)
}

sealed interface DownloadResult {
    data class Success(val snapshot: DownloadSnapshot) : DownloadResult
    data class Failure(val failure: DownloadFailure, val snapshot: DownloadSnapshot) : DownloadResult
    data object Cancelled : DownloadResult
    data object Removed : DownloadResult
}

suspend fun DownloadTask.awaitResult(): DownloadResult {
    val snapshot = await() ?: return DownloadResult.Removed
    return when (val status = snapshot.status) {
        DownloadStatus.Success -> DownloadResult.Success(snapshot)
        DownloadStatus.Cancelled -> DownloadResult.Cancelled
        is DownloadStatus.Failed -> DownloadResult.Failure(status.failure, snapshot)
        else -> error("Expected terminal snapshot")
    }
}

suspend fun FlowDownloadClient.downloadAndAwait(
    url: String, destination: File, configure: DownloadOptions.() -> Unit = {},
): DownloadResult = download(url, destination, configure).awaitResult()

suspend fun FlowDownloadClient.downloadAndAwait(
    url: String, destination: String, configure: DownloadOptions.() -> Unit = {},
): DownloadResult = download(url, destination, configure).awaitResult()

suspend fun FlowDownloadClient.downloadAndAwait(
    url: String, destination: Uri, configure: DownloadOptions.() -> Unit = {},
): DownloadResult = download(url, destination, configure).awaitResult()

suspend fun FlowDownloadClient.downloadAndAwait(request: DownloadRequest) = download(request).awaitResult()

/** 已知全部任务长度时按字节加权，包含已完成任务。 */
fun FlowDownloadClient.groupProgress(group: String): Flow<Int?> = observeByGroup(group).map { rows ->
    if (rows.isEmpty() || rows.any { it.totalBytes == null }) return@map null
    val total = rows.sumOf { it.totalBytes!!.toDouble() }
    if (rows.all { it.status == DownloadStatus.Success }) 100
    else if (total <= 0) null
    else (rows.sumOf { it.bytesDownloaded.toDouble() } * 100 / total).toInt().coerceIn(0, 100)
}.distinctUntilChanged()

suspend fun FlowDownloadClient.downloadToCache(url: String, fileName: String) =
    downloadToDirectory(url, fileName, null)

suspend fun FlowDownloadClient.downloadToDownloads(url: String, fileName: String) =
    downloadToDirectory(url, fileName, FlowDownloadMediaStore.Collection.DOWNLOADS)

suspend fun FlowDownloadClient.downloadToPictures(url: String, fileName: String) =
    downloadToDirectory(url, fileName, FlowDownloadMediaStore.Collection.IMAGES)

suspend fun FlowDownloadClient.downloadToMovies(url: String, fileName: String) =
    downloadToDirectory(url, fileName, FlowDownloadMediaStore.Collection.VIDEOS)

private suspend fun FlowDownloadClient.downloadToDirectory(
    url: String,
    fileName: String,
    collection: FlowDownloadMediaStore.Collection?,
): DownloadTask = withContext(Dispatchers.IO) {
    require(fileName.isNotBlank() && fileName == fileName.trim() && fileName !in setOf(".", "..") &&
        fileName.none { it == '/' || it == '\\' || it.isISOControl() }) { "Expected a single file name" }
    val access = checkNotNull((this@downloadToDirectory as? DefaultDownloadRepository)?.androidAccess)
    val context = access.context
    if (collection == null || Build.VERSION.SDK_INT < 29) {
        val root = if (collection == null) context.cacheDir
            else Environment.getExternalStoragePublicDirectory(collection.defaultRelativeDirectory)
        val file = File(root, fileName)
        require(file.canonicalFile.parentFile == root.canonicalFile)
        return@withContext download(url, file)
    }
    val request = FlowDownloadMediaStore.createRequest(context, url, fileName, collection, overwriteExisting = false)
    try {
        download(request)
    } catch (error: Exception) {
        withContext(NonCancellable) {
            if (get(request.id) == null) request.createdMediaUri?.let(access::discardPlaceholder)
        }
        throw error
    }
}
