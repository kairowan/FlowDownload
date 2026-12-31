package com.kairowan.flowdownload.download.storage

import com.kairowan.flowdownload.download.data.DownloadStore
import com.kairowan.flowdownload.download.model.PersistedDownload
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal fun MessageDigest.hexDigest() = digest().joinToString("") { "%02x".format(it) }

internal suspend fun MessageDigest.updateFrom(input: InputStream) {
    val buffer = ByteArray(65536)
    while (true) {
        coroutineContext.ensureActive()
        val count = input.read(buffer)
        if (count < 0) break
        update(buffer, 0, count)
    }
}

// 没有提交摘要的历史记录不能证明当前文件归属。允许清理记录，保留文件。
internal suspend fun DownloadDestinationAccess.matchesCommit(record: PersistedDownload): Boolean {
    val hash = record.commitSha256 ?: return false
    return withContext(Dispatchers.IO) {
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val stream = if (this@matchesCommit is AndroidDownloadDestinationAccess &&
                record.destination.startsWith("content://")
            ) {
                openPublished(record.destination)
            } else {
                val file = File(record.destination)
                if (!file.isFile || Files.isSymbolicLink(file.toPath()) || file.length() != record.bytesDownloaded) {
                    return@withContext false
                }
                file.inputStream()
            } ?: return@withContext false
            stream.use { digest.updateFrom(it) }
            digest.hexDigest() == hash
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }
}

internal suspend fun DownloadStore.reconcileCommit(
    record: PersistedDownload,
    access: DownloadDestinationAccess,
    now: Long,
): Boolean {
    if (record.commitSha256 == null || File(record.tempDestination).exists() || !access.matchesCommit(record)) {
        return false
    }
    return transaction {
        val current = get(record.id) ?: return@transaction false
        if (current.commitSha256 != record.commitSha256 || current.status != record.status) return@transaction false
        markSuccess(record.id, record.bytesDownloaded, record.totalBytes, record.eTag, record.lastModified, record.mimeType, now)
        true
    }
}

/** 只查询可分配空间，不主动驱逐其他应用的缓存。未知容量时继续依靠写入异常。 */
internal fun DownloadDestinationAccess.availableBytes(file: File): Long? {
    val parent = file.parentFile ?: return null
    if (this is AndroidDownloadDestinationAccess) {
        val manager = context.getSystemService(android.os.storage.StorageManager::class.java)
        if (manager != null) {
            try {
                return manager.getAllocatableBytes(manager.getUuidForPath(parent))
            } catch (_: IOException) {
                // 外部存储可能不支持 StorageManager。
            } catch (_: RuntimeException) {
                // 测试环境或内容提供方可能不提供卷信息。
            }
        }
    }
    return try {
        java.nio.file.Files.getFileStore(parent.toPath()).usableSpace.takeIf { it > 0 }
    } catch (_: IOException) {
        null
    } catch (_: UnsupportedOperationException) {
        null
    }
}
