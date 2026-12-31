package com.kairowan.flowdownload.download.storage

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.net.toUri
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * @author 浩楠
 * @date 2026/6/9
 *  描述: Android 平台下载目标实现，额外支持 MediaStore 和 SAF content Uri 目标写入。
 */
internal class AndroidDownloadDestinationAccess(
    internal val context: Context,
) : DownloadDestinationAccess {
    private val contentResolver = context.contentResolver
    private val partialRoot by lazy {
        File(context.cacheDir, "flowdownload/partial")
    }

    override fun canonicalize(destination: String): String {
        val trimmed = destination.trim()
        return if (isContentDestination(trimmed)) {
            trimmed.toUri().normalizeScheme().toString()
        } else {
            LocalFileDownloadDestinationAccess.canonicalize(trimmed)
        }
    }

    override fun resolveTempFilePath(
        destination: String,
        explicitTempFilePath: String?,
    ): String {
        explicitTempFilePath?.takeIf(String::isNotBlank)?.let {
            return File(it).canonicalFile.absolutePath
        }
        if (!isContentDestination(destination)) {
            return LocalFileDownloadDestinationAccess.resolveTempFilePath(
                destination = destination,
                explicitTempFilePath = null,
            )
        }

        val suffix = extensionSuffix(resolveDisplayName(destination, explicitDisplayName = null))
        return File(partialRoot, "${cacheKey(destination)}$suffix.part").canonicalFile.absolutePath
    }

    override fun resolveDisplayName(
        destination: String,
        explicitDisplayName: String?,
    ): String {
        explicitDisplayName?.takeIf(String::isNotBlank)?.let { return it }
        if (!isContentDestination(destination)) {
            return LocalFileDownloadDestinationAccess.resolveDisplayName(
                destination = destination,
                explicitDisplayName = null,
            )
        }

        return destination.toUri().lastPathSegment
            ?.substringAfterLast('/')
            ?.takeIf(String::isNotBlank)
            ?: "download-${cacheKey(destination).take(8)}"
    }

    override fun prepareDestination(destination: String, tempFile: File) {
        ensureParentDirectory(tempFile)
        if (!isContentDestination(destination)) {
            LocalFileDownloadDestinationAccess.prepareDestination(destination, tempFile)
        }
    }

    override fun exists(destination: String): Boolean {
        if (isContentDestination(destination)) {
            // 禁止覆盖时，仅允许写入明确为空的占位文件。
            return try {
                contentResolver.openAssetFileDescriptor(destination.toUri(), "r")?.use { it.length != 0L } ?: true
            } catch (_: IOException) {
                true
            } catch (_: SecurityException) {
                true
            }
        }
        return LocalFileDownloadDestinationAccess.exists(destination)
    }

    internal fun openPublished(destination: String): java.io.InputStream? {
        val uri = destination.toUri()
        if (isPending(uri)) return null
        return contentResolver.openInputStream(uri)
    }

    private fun isPending(uri: Uri): Boolean {
        if (Build.VERSION.SDK_INT < 29 || !isMediaStoreDestination(uri)) return false
        return contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.IS_PENDING), null, null, null)
            ?.use { it.moveToFirst() && it.getInt(0) == 1 } == true
    }

    internal fun discardPlaceholder(destination: String) {
        val uri = destination.toUri()
        if (Build.VERSION.SDK_INT < 29 || !isMediaStoreDestination(uri)) return
        try {
            if (!exists(destination) && isPending(uri)) {
                contentResolver.delete(uri, "is_pending = 1", null)
            }
        } catch (_: SecurityException) {
            // 权限已被撤回。保留记录，由系统回收 pending 条目。
        }
    }

    override fun delete(destination: String): Boolean {
        if (!isContentDestination(destination)) {
            return LocalFileDownloadDestinationAccess.delete(destination)
        }

        return runCatching {
            contentResolver.delete(destination.toUri(), null, null) > 0
        }.getOrDefault(false)
    }

    override fun finalizeDownload(
        tempFile: File,
        destination: String,
        overwriteExisting: Boolean,
    ) {
        if (!isContentDestination(destination)) {
            LocalFileDownloadDestinationAccess.finalizeDownload(
                tempFile = tempFile,
                destination = destination,
                overwriteExisting = overwriteExisting,
            )
            return
        }

        if (!overwriteExisting && exists(destination)) throw IOException("Destination already exists")
        val targetUri = destination.toUri()
        // 内容提供方通常不支持原子替换。必须先完整备份，失败时保留无法回写的备份。
        var backup: File? = null
        try {
            if (overwriteExisting && exists(destination)) {
                val copy = File.createTempFile("flow-backup-", ".bak", partialRoot.apply { mkdirs() })
                try {
                    contentResolver.openInputStream(targetUri)?.use { input ->
                        copy.outputStream().use { input.copyTo(it) }
                    } ?: throw IOException("Cannot back up destination")
                    backup = copy
                } catch (error: Exception) {
                    copy.delete()
                    throw error
                }
            }
            try {
                writeTo(targetUri, tempFile)
                publishMediaStoreItem(targetUri)
            } catch (error: Exception) {
                try {
                    writeTo(targetUri, backup)
                } catch (restore: Exception) {
                    error.addSuppressed(restore)
                    backup = null
                }
                throw error
            }
        } catch (error: RuntimeException) {
            throw IOException("Cannot write content destination", error)
        } finally {
            backup?.delete()
        }
        tempFile.delete()
    }

    private fun writeTo(uri: Uri, file: File?) {
        openWritableStream(uri).use { output ->
            file?.inputStream()?.use { it.copyTo(output) }
            output.flush()
        }
    }

    private fun openWritableStream(uri: Uri) =
        listOf("rwt", "wt").firstNotNullOfOrNull { mode ->
            runCatching {
                contentResolver.openOutputStream(uri, mode)
            }.getOrNull()
        } ?: throw IOException("Failed to open output stream for $uri")

    private fun extensionSuffix(displayName: String): String {
        val extension = displayName.substringAfterLast('.', "")
            .takeIf(String::isNotBlank)
            ?: return ""
        return ".$extension"
    }

    private fun ensureParentDirectory(file: File) {
        val parent = file.parentFile ?: return
        if (!parent.exists() && !parent.mkdirs()) {
            throw IOException("Failed to create directory ${parent.absolutePath}")
        }
    }

    private fun cacheKey(destination: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(destination.encodeToByteArray())
        return digest.digest().joinToString(separator = "") { byte ->
            "%02x".format(byte)
        }
    }

    private fun publishMediaStoreItem(uri: Uri) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || !isMediaStoreDestination(uri)) {
            return
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING, 0)
        }
        if (contentResolver.update(uri, values, null, null) != 1) {
            throw IOException("Failed to publish MediaStore item")
        }
    }

    private fun isMediaStoreDestination(uri: Uri): Boolean {
        return uri.scheme.equals(other = "content", ignoreCase = true) &&
            uri.authority.equals(other = MediaStore.AUTHORITY, ignoreCase = true)
    }

    private fun isContentDestination(destination: String): Boolean =
        destination.startsWith(prefix = "content://", ignoreCase = true)
}
