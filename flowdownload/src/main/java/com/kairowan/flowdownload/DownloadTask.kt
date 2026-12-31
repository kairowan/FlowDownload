package com.kairowan.flowdownload

import android.net.Uri
import androidx.core.net.toUri
import com.kairowan.flowdownload.download.model.DownloadEvent
import com.kairowan.flowdownload.download.model.DownloadId
import com.kairowan.flowdownload.download.model.DownloadRequest
import com.kairowan.flowdownload.download.model.DownloadSnapshot
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** 入队并绑定实际生效的任务。REUSE_EXISTING 时使用已有任务的 ID。 */
suspend fun FlowDownloadClient.download(request: DownloadRequest): DownloadTask =
    task(enqueue(request))

/** 下载到文件。已有文件默认保留，父目录由下载器创建。 */
suspend fun FlowDownloadClient.download(
    url: String,
    destination: File,
    overwriteExisting: Boolean = false,
): DownloadTask = download(url, destination.absolutePath, overwriteExisting)

/** 下载到文件路径或 content:// 地址。 */
suspend fun FlowDownloadClient.download(
    url: String,
    destination: String,
    overwriteExisting: Boolean = false,
): DownloadTask {
    val target = destination.trim()
    if ("://" in target || target.startsWith("content:", ignoreCase = true)) {
        return download(url, target.toUri(), overwriteExisting)
    }
    return download(DownloadRequest(url = url, destination = target, overwriteExisting = overwriteExisting))
}

/** 下载到宿主持有写入权限的 content URI。快捷入口默认禁止覆盖。 */
suspend fun FlowDownloadClient.download(
    url: String,
    destination: Uri,
    overwriteExisting: Boolean = false,
): DownloadTask {
    require(destination.scheme.equals("content", ignoreCase = true) && !destination.authority.isNullOrBlank()) {
        "Expected a content URI"
    }
    return download(DownloadRequest.contentUri(url, destination, overwriteExisting = overwriteExisting))
}

/** 重新绑定任务，不会入队、启动或恢复下载。 */
fun FlowDownloadClient.task(id: DownloadId): DownloadTask = DownloadTask(this, id)

/** 只保存客户端与任务 ID。观察和等待均使用调用方的协程生命周期。 */
class DownloadTask internal constructor(
    private val client: FlowDownloadClient,
    val id: DownloadId,
) {
    /** 持续观察当前状态。记录不存在或被移除时发出 null。 */
    val snapshots: Flow<DownloadSnapshot?> get() = client.observe(id)

    /** 去重后的百分比（0 到 100）。文件总长度未知或记录不存在时为 null。 */
    val progress: Flow<Int?> get() = snapshots.map { it?.progressPercent }.distinctUntilChanged()

    /** 只发出订阅后的变化，不重放当前状态。 */
    val events: Flow<DownloadEvent> get() = client.observeEvents(id)

    suspend fun snapshot(): DownloadSnapshot? = client.get(id)

    /**
     * 等到成功、最终失败或取消，返回对应快照。记录已删除时返回 null。
     * 暂停和自动退避期间继续等待。取消等待协程不会取消下载。
     */
    suspend fun await(): DownloadSnapshot? = snapshots.first { it == null || it.isTerminal }

    suspend fun pause() = client.pause(id)

    suspend fun resume() = client.resume(id)

    suspend fun cancel(deletePartialFile: Boolean = false) = client.cancel(id, deletePartialFile)

    suspend fun retry() = client.retry(id)

    suspend fun updatePriority(priority: Int): DownloadSnapshot? = client.updatePriority(id, priority)

    suspend fun remove(deleteFinalFile: Boolean = false, deletePartialFile: Boolean = true) =
        client.remove(id, deleteFinalFile, deletePartialFile)
}
