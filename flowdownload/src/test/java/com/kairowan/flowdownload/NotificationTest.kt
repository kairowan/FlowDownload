package com.kairowan.flowdownload

import android.Manifest
import android.app.NotificationManager
import com.kairowan.flowdownload.download.data.DownloadMapper
import com.kairowan.flowdownload.download.model.DownloadRequest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NotificationTest {
    @Test fun permissionDenialSuppressesRegularNotificationsButAllowsForegroundInfo() {
        val app = RuntimeEnvironment.getApplication()
        val manager = app.getSystemService(NotificationManager::class.java)
        val config = FlowDownloadNotificationConfig(showControlActions = false)
        val renderer = DefaultFlowDownloadNotificationRenderer
        val request = DownloadRequest(url = "https://example.invalid/file", destination = "/file")
        val task = DownloadMapper.entityToSnapshot(DownloadMapper.requestToEntity(request, 1))
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        renderer.showActiveNotification(app, config, task)
        renderer.showTerminalNotification(app, config, task)
        assertTrue(manager.activeNotifications.isEmpty())
        assertNotNull(renderer.createForegroundInfo(app, config, task).notification)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        renderer.showActiveNotification(app, config, task)
        assertEquals(1, manager.activeNotifications.size)
    }
}
