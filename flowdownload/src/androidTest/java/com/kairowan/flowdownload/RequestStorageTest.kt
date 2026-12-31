package com.kairowan.flowdownload

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kairowan.flowdownload.download.data.DownloadMapper
import com.kairowan.flowdownload.download.model.DownloadRequest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RequestStorageTest {
    @Test fun androidKeystoreProtectsAndRestoresHeadersAndSignedUrl() {
        val request = DownloadRequest(
            url = "https://example.invalid/file?signature=signed-value",
            destination = "/file",
            headers = mapOf("Authorization" to "Bearer test-value", "Cookie" to "test-cookie"),
        )
        val row = DownloadMapper.requestToEntity(request, 1)
        val restored = DownloadMapper.entityToPersisted(row)
        assertFalse(restored.credentialsUnavailable)
        assertEquals(request.url, restored.url)
        assertEquals(request.headers, restored.headers)
        assertEquals("https://example.invalid/file", DownloadMapper.entityToSnapshot(row).url)
        assertNotEquals(row.headersBlob, DownloadMapper.requestToEntity(request, 2).headersBlob)
        for (text in listOf("signed-value", "test-value", "test-cookie")) {
            assertFalse(row.toString().contains(text))
            assertFalse(restored.toString().contains(text))
            assertFalse(request.toString().contains(text))
        }
    }
}
