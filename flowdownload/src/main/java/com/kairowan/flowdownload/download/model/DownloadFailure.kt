package com.kairowan.flowdownload.download.model

/**
 * @author 浩楠
 * @date 2026/6/9
 *  描述: 下载失败分类，用于区分网络、HTTP、校验和存储等不同失败场景。
 */
enum class DownloadFailureCategory {
    NETWORK_UNAVAILABLE,
    TIMEOUT,
    HTTP_4XX,
    HTTP_5XX,
    UNAUTHORIZED,
    FORBIDDEN,
    NOT_FOUND,
    RANGE_NOT_SATISFIABLE,
    STORAGE_UNAVAILABLE,
    DISK_FULL,
    CHECKSUM_MISMATCH,
    FILE_CONFLICT,
    CANCELLED,
    PAUSED,
    UNKNOWN,
}

/**
 * 下载失败信息载体，包含失败分类、用户可读消息和是否允许重试。
 */
data class DownloadFailure(
    val category: DownloadFailureCategory,
    val message: String,
    val retryable: Boolean,
    val retryAfterEpochMs: Long? = null,
)
