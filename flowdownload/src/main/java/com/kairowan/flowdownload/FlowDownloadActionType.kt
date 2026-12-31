package com.kairowan.flowdownload

/**
 * @author 浩楠
 * @date 2026/6/9
 *  描述: 下载宿主动作类型，统一描述控制类动作以及成功后可触发的文件类动作。
 */
enum class FlowDownloadActionType {
    PAUSE,
    RESUME,
    CANCEL,
    RETRY,
    OPEN,
    INSTALL,
    SHARE,
    ;

    val isFileAction: Boolean
        get() = this == OPEN || this == INSTALL || this == SHARE

    val isCommandAction: Boolean
        get() = !isFileAction
}
