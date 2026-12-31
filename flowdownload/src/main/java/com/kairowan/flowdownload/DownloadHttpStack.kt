package com.kairowan.flowdownload

/**
 * @author 浩楠
 * @date 2026/6/9
 *  描述: 下载网络栈枚举，负责声明库当前使用 OkHttp 直连模式还是 Retrofit 适配模式。
 */
enum class DownloadHttpStack {
    OKHTTP,
    RETROFIT,
}
