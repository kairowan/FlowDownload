package com.kairowan.flowdownload.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kairowan.flowdownload.DownloadTask
import com.kairowan.flowdownload.download.model.DownloadSnapshot

/** 页面不可见时停止收集，切换任务时清除前一个任务的快照。 */
@Composable
fun DownloadTask.collectSnapshotAsState(): State<DownloadSnapshot?> = key(this) {
    remember(this) { snapshots }.collectAsStateWithLifecycle(initialValue = null)
}
