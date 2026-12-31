package com.kairowan.flowdownload

import com.kairowan.flowdownload.download.storage.*
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaStoreOverwriteTest {
    @Test fun creatingRequestPreservesExistingItem() {
        val deletions = mutableListOf<String>()
        val resolver = object : MediaStoreDownloadRequestResolver {
            override val isSupported = true
            override fun findExistingDestinations(
                collection: FlowDownloadMediaStore.Collection,
                volumeName: String,
                displayName: String,
                relativePath: String,
            ) = listOf("content://media/old")

            override fun deleteDestination(destination: String): Boolean = deletions.add(destination)

            override fun createDestination(
                collection: FlowDownloadMediaStore.Collection,
                volumeName: String,
                displayName: String,
                relativePath: String,
                mimeType: String?,
            ) = "content://media/new"
        }
        MediaStoreDownloadRequestFactory(resolver).createRequest(
            MediaStoreDownloadRequestSpec(
                url = "https://example.invalid/new",
                displayName = "file.zip",
                collection = FlowDownloadMediaStore.Collection.DOWNLOADS,
                overwriteExisting = true,
            )
        )
        assertTrue("Deleted before enqueue: $deletions", deletions.isEmpty())
    }
}
