package com.kairowan.flowdownload

import android.content.Intent

/**
 * @author 浩楠
 * @date 2026/6/9
 *  描述: 下载动作可执行性快照，供宿主判断某个动作当前是否可点、是否需要额外授权以及可直接复用的跳转 Intent。
 */
data class FlowDownloadActionSupport(
    val actionType: FlowDownloadActionType,
    val canExecute: Boolean,
    val requiresUnknownSourcesPermission: Boolean = false,
    val unsupportedReason: FlowDownloadActionUnsupportedReason? = null,
    val intent: Intent? = null,
)
