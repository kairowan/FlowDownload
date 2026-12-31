package com.kairowan.flowdownload

import android.app.PendingIntent

/**
 * @author 浩楠
 * @date 2026/6/9
 *  描述: 通知动作描述模型，封装通知按钮类型、文案、图标以及可直接挂载的 PendingIntent。
 */
data class FlowDownloadNotificationAction(
    val type: FlowDownloadActionType,
    val title: CharSequence,
    val iconResId: Int,
    val pendingIntent: PendingIntent,
)
