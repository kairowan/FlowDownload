package com.kairowan.flowdownload.download.data

import java.io.File

/**
 * @author 浩楠
 * @date 2026/6/9
 *  描述: 下载路径工具，负责统一规范最终文件路径、临时文件路径和默认展示名称。
 */
object DownloadPathResolver {
    fun isContentUri(destination: String): Boolean =
        destination.trim().startsWith(prefix = "content://", ignoreCase = true)

    // 不把宿主提供的 id 作为路径片段，不接管同名 .part 文件。
    internal fun isolatedTemp(basePath: String, id: String): String {
        val key = java.util.UUID.nameUUIDFromBytes(id.encodeToByteArray())
        return File(File(basePath).parentFile, ".flowdownload-$key.part").absolutePath
    }

    fun tempPathFor(
        destination: String,
        explicitTempFilePath: String? = null,
    ): String {
        return explicitTempFilePath?.let { File(it).canonicalFile.absolutePath }
            ?: "$destination.part"
    }

    fun canonicalize(path: String): String {
        return if (isContentUri(path)) {
            path.trim()
        } else {
            File(path).canonicalFile.absolutePath
        }
    }

    fun displayNameFor(destination: String, explicitName: String?): String =
        explicitName?.takeIf(String::isNotBlank)
            ?: if (isContentUri(destination)) {
                destination.substringAfterLast('/').ifBlank { destination }
            } else {
                File(destination).name
            }
}
