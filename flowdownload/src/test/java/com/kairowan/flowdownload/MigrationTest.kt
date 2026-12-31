package com.kairowan.flowdownload

import androidx.room.Room
import com.kairowan.flowdownload.download.data.*
import com.kairowan.flowdownload.download.data.local.DownloadDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MigrationTest {
    private val context = RuntimeEnvironment.getApplication()
    private val key = KeyGenerator.getInstance("AES").generateKey()
    private val codec = HeaderCodec { key }

    @Test fun migrateV1ThroughV8PreservesQueueAndProtectsCredentials() = runBlocking {
        val name = "migration.db"
        val url = "https://user:password@example.invalid/file?signature=private#fragment"
        val headers = mapOf("Authorization" to "Bearer secret", "Cookie" to "private=1")
        context.openOrCreateDatabase(name, 0, null).use { old ->
            old.execSQL("""
                CREATE TABLE downloads (
                    id TEXT NOT NULL PRIMARY KEY, url TEXT NOT NULL, destination TEXT NOT NULL,
                    tempDestination TEXT NOT NULL, displayName TEXT, priority INTEGER NOT NULL,
                    status TEXT NOT NULL, bytesDownloaded INTEGER NOT NULL, totalBytes INTEGER,
                    eTag TEXT, lastModified TEXT, mimeType TEXT, errorCategory TEXT, errorMessage TEXT,
                    retryable INTEGER NOT NULL, retryCount INTEGER NOT NULL, maxRetries INTEGER NOT NULL,
                    headersBlob TEXT NOT NULL, expectedSha256 TEXT, overwriteExisting INTEGER NOT NULL,
                    createdAtEpochMs INTEGER NOT NULL, updatedAtEpochMs INTEGER NOT NULL, bytesPerSecond INTEGER
                )
            """.trimIndent())
            old.execSQL("""
                INSERT INTO downloads VALUES ('task', ?, 'file', 'file.part', NULL, 4, 'queued',
                17, 100, NULL, NULL, NULL, NULL, ?, 0, 0, 3, ?, NULL, 0, 1, 2, NULL)
            """.trimIndent(), arrayOf(url, "HTTP 401 while downloading $url", StringMapCodec.encode(headers)))
            old.version = 1
        }
        val db = Room.databaseBuilder(context, DownloadDatabase::class.java, name)
            .addMigrations(
                DownloadDatabase.MIGRATION_1_2, DownloadDatabase.MIGRATION_2_3,
                DownloadDatabase.MIGRATION_3_4, DownloadDatabase.MIGRATION_4_5,
                DownloadDatabase.protectRequests(codec), DownloadDatabase.MIGRATION_6_7,
                DownloadDatabase.MIGRATION_7_8,
            ).build()
        try {
            val row = db.downloadDao().getByUrl(urlIndex(url)).single()
            assertEquals(17L, row.bytesDownloaded)
            assertEquals("queued", row.status)
            assertEquals("CONNECTED", row.networkType)
            assertFalse(row.toString().contains("password"))
            assertFalse(row.toString().contains("private"))
            assertFalse(row.headersBlob.contains("secret"))
            val restored = codec.decode(row.id, row.url, row.headersBlob)
            assertEquals(url, restored.url)
            assertEquals(headers, restored.headers)
            assertEquals("https://example.invalid/file", DownloadMapper.entityToSnapshot(row).url)
            assertTrue(runCatching { codec.decode("other", row.url, row.headersBlob) }.isFailure)
            assertTrue(DownloadMapper.entityToPersisted(row.copy(headersBlob = "invalid!")).credentialsUnavailable)
        } finally {
            db.close()
        }
    }
}
