package com.kairowan.flowdownload.download.model

/**
 * @author 浩楠
 * @date 2026/6/9
 *  描述: 下载请求冲突策略，定义同一目标地址已被活跃任务占用时应当拒绝、复用还是替换。
 */
enum class DownloadConflictPolicy {
    REJECT,
    REUSE_EXISTING,
    REPLACE_EXISTING,
}
