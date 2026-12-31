package com.kairowan.flowdownload.download.storage

import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * @author 浩楠
 * @date 2026/6/9
 *  描述: 下载目标访问抽象，统一屏蔽文件路径与其他目标介质在规范化、冲突检测、删除和最终落盘上的差异。
 */
interface DownloadDestinationAccess {
    fun canonicalize(destination: String): String

    fun resolveTempFilePath(destination: String, explicitTempFilePath: String?): String

    fun resolveDisplayName(destination: String, explicitDisplayName: String?): String

    @Throws(IOException::class)
    fun prepareDestination(destination: String, tempFile: File)

    fun exists(destination: String): Boolean

    fun delete(destination: String): Boolean

    @Throws(IOException::class)
    fun finalizeDownload(tempFile: File, destination: String, overwriteExisting: Boolean)
}

/**
 * 本地文件目标实现，负责目录准备、冲突检查和临时文件到最终文件的原子落盘。
 */
internal object LocalFileDownloadDestinationAccess : DownloadDestinationAccess {
    override fun canonicalize(destination: String): String = File(destination).canonicalFile.absolutePath

    override fun resolveTempFilePath(
        destination: String,
        explicitTempFilePath: String?,
    ): String {
        return explicitTempFilePath?.let { File(it).canonicalFile.absolutePath }
            ?: "$destination.part"
    }

    override fun resolveDisplayName(
        destination: String,
        explicitDisplayName: String?,
    ): String {
        return explicitDisplayName?.takeIf(String::isNotBlank)
            ?: File(destination).name
    }

    override fun prepareDestination(destination: String, tempFile: File) {
        ensureParentDirectory(File(destination))
        ensureParentDirectory(tempFile)
    }

    override fun exists(destination: String): Boolean = File(destination).exists()

    override fun delete(destination: String): Boolean = File(destination).delete()

    override fun finalizeDownload(
        tempFile: File,
        destination: String,
        overwriteExisting: Boolean,
    ) {
        val destinationFile = File(destination)
        ensureParentDirectory(destinationFile)

        val source = tempFile.toPath()
        val target = destinationFile.toPath()
        if (!overwriteExisting) {
            if (destinationFile.exists()) throw IOException("Destination already exists")
            Files.move(source, target)
            return
        }
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            // 跨文件系统时先复制到目标目录，最后一步才触碰已有文件。
            val staging = Files.createTempFile(target.toAbsolutePath().parent, ".flowdownload-", ".part")
            try {
                Files.copy(source, staging, StandardCopyOption.REPLACE_EXISTING)
                Files.move(staging, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                tempFile.delete()
            } finally {
                Files.deleteIfExists(staging)
            }
        }
    }

    private fun ensureParentDirectory(file: File) {
        val parent = file.parentFile ?: return
        if (!parent.exists() && !parent.mkdirs()) {
            throw IOException("Failed to create directory ${parent.absolutePath}")
        }
    }
}
