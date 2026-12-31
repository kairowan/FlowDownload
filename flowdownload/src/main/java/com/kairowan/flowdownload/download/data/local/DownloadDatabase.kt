package com.kairowan.flowdownload.download.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.kairowan.flowdownload.download.data.HeaderCodec
import com.kairowan.flowdownload.download.data.StringMapCodec
import com.kairowan.flowdownload.download.data.urlIndex

/**
 * @author 浩楠
 * @date 2026/6/9
 *  描述: 下载模块内部数据库定义，当前维护任务与保留分片记录。
 */
@Database(
    entities = [DownloadEntity::class, RetainedPart::class],
    version = 8,
    exportSchema = true,
)
abstract class DownloadDatabase : RoomDatabase() {
    abstract fun downloadDao(): DownloadDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE downloads ADD COLUMN pendingStopReason TEXT",
                )
                db.execSQL(
                    "ALTER TABLE downloads ADD COLUMN deletePartialOnCancel INTEGER NOT NULL DEFAULT 0",
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE downloads ADD COLUMN nextAttemptAtEpochMs INTEGER",
                )
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE downloads ADD COLUMN tag TEXT",
                )
                db.execSQL(
                    "ALTER TABLE downloads ADD COLUMN groupName TEXT",
                )
                db.execSQL(
                    "ALTER TABLE downloads ADD COLUMN extrasBlob TEXT NOT NULL DEFAULT ''",
                )
                db.execSQL(
                    "ALTER TABLE downloads ADD COLUMN networkType TEXT NOT NULL DEFAULT 'CONNECTED'",
                )
                db.execSQL(
                    "ALTER TABLE downloads ADD COLUMN requiresCharging INTEGER NOT NULL DEFAULT 0",
                )
                db.execSQL(
                    "ALTER TABLE downloads ADD COLUMN requiresBatteryNotLow INTEGER NOT NULL DEFAULT 0",
                )
                db.execSQL(
                    "ALTER TABLE downloads ADD COLUMN requiresStorageNotLow INTEGER NOT NULL DEFAULT 0",
                )
                db.execSQL(
                    "ALTER TABLE downloads ADD COLUMN requiresDeviceIdle INTEGER NOT NULL DEFAULT 0",
                )
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_downloads_url ON downloads(url)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_downloads_destination ON downloads(destination)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_downloads_tag ON downloads(tag)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_downloads_groupName ON downloads(groupName)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_downloads_status ON downloads(status)",
                )
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE downloads ADD COLUMN limitBytesPerSecond INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE downloads ADD COLUMN parallelism INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE downloads ADD COLUMN startAtEpochMs INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE downloads ADD COLUMN createdMediaUri TEXT")
                db.execSQL("ALTER TABLE downloads ADD COLUMN commitSha256 TEXT")
            }
        }

        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS retained_parts (path TEXT NOT NULL PRIMARY KEY, size INTEGER NOT NULL, modified INTEGER NOT NULL)")
            }
        }

        val MIGRATION_5_6: Migration = protectRequests(HeaderCodec.android)

        internal fun protectRequests(codec: HeaderCodec) = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX index_downloads_tempDestination ON downloads(tempDestination)")
                db.execSQL(
                    "CREATE INDEX index_downloads_status_priority_createdAtEpochMs " +
                        "ON downloads(status ASC, priority DESC, createdAtEpochMs ASC)",
                )
                // 按 rowid 分页，避免更新 URL 索引时跳过尚未迁移的记录。
                var lastRow = Long.MIN_VALUE
                while (true) {
                    val batch = mutableListOf<Array<Any>>()
                    db.query(
                        "SELECT rowid, id, url, headersBlob FROM downloads WHERE rowid > ? ORDER BY rowid LIMIT 100",
                        arrayOf(lastRow),
                    ).use { cursor ->
                        while (cursor.moveToNext()) {
                            lastRow = cursor.getLong(0)
                            val id = cursor.getString(1)
                            val url = cursor.getString(2)
                            val headers = StringMapCodec.decode(cursor.getString(3))
                            batch.add(arrayOf(urlIndex(url), codec.encode(id, url, headers), id))
                        }
                    }
                    if (batch.isEmpty()) break
                    batch.forEach { args ->
                        db.execSQL("UPDATE downloads SET url = ?, headersBlob = ? WHERE id = ?", args)
                    }
                }
                db.execSQL(
                    "UPDATE downloads SET errorMessage = COALESCE(errorCategory, 'Download failed') " +
                        "WHERE errorMessage IS NOT NULL AND (errorMessage LIKE '%://%' OR errorMessage LIKE '%?%')",
                )
            }
        }
    }
}
