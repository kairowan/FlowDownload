package com.kairowan.flowdownload.download.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.kairowan.flowdownload.download.model.DownloadSummary
import kotlinx.coroutines.flow.Flow

/**
 * @author 浩楠
 * @date 2026/6/9
 *  描述: 下载数据访问接口，向上层提供按状态恢复、按优先级出队和终态清理能力。
 */
@Dao
interface DownloadDao {
    @Query("SELECT * FROM downloads WHERE status IN (:statuses) ORDER BY priority DESC, createdAtEpochMs, id")
    fun observeStatuses(statuses: List<String>): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads WHERE status IN (:active) OR updatedAtEpochMs >= :since")
    fun observeNotifications(active: List<String>, since: Long): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads ORDER BY createdAtEpochMs DESC, id LIMIT :limit OFFSET :offset")
    suspend fun page(limit: Int, offset: Int): List<DownloadEntity>

    @Query("SELECT * FROM downloads WHERE status IN (:statuses) AND updatedAtEpochMs < :before")
    suspend fun expired(statuses: List<String>, before: Long): List<DownloadEntity>

    @Query("UPDATE downloads SET commitSha256 = NULL WHERE destination = :destination AND id != :id AND commitSha256 IS NOT NULL")
    suspend fun relinquish(destination: String, id: String)

    @Query("UPDATE downloads SET commitSha256 = :digest WHERE id = :id AND status = 'running' AND pendingStopReason IS NULL")
    suspend fun prepareCommit(id: String, digest: String): Int

    @Query("SELECT * FROM downloads WHERE id = :id LIMIT 1")
    fun observe(id: String): Flow<DownloadEntity?>

    @Query("SELECT * FROM downloads ORDER BY priority DESC, createdAtEpochMs ASC")
    fun observeAll(): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads WHERE url = :url ORDER BY priority DESC, createdAtEpochMs ASC")
    fun observeByUrl(url: String): Flow<List<DownloadEntity>>

    @Query(
        "SELECT * FROM downloads WHERE destination = :destination " +
            "ORDER BY priority DESC, createdAtEpochMs ASC",
    )
    fun observeByDestination(destination: String): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads WHERE tag = :tag ORDER BY priority DESC, createdAtEpochMs ASC")
    fun observeByTag(tag: String): Flow<List<DownloadEntity>>

    @Query(
        "SELECT * FROM downloads WHERE groupName = :groupName " +
            "ORDER BY priority DESC, createdAtEpochMs ASC",
    )
    fun observeByGroup(groupName: String): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads WHERE id = :id LIMIT 1")
    suspend fun get(id: String): DownloadEntity?

    @Query("SELECT * FROM downloads ORDER BY priority DESC, createdAtEpochMs ASC")
    suspend fun getAll(): List<DownloadEntity>

    @Query("SELECT * FROM downloads WHERE url = :url ORDER BY priority DESC, createdAtEpochMs ASC")
    suspend fun getByUrl(url: String): List<DownloadEntity>

    @Query(
        "SELECT * FROM downloads WHERE destination = :destination " +
            "ORDER BY priority DESC, createdAtEpochMs ASC",
    )
    suspend fun getByDestination(destination: String): List<DownloadEntity>

    @Query("SELECT * FROM downloads WHERE tag = :tag ORDER BY priority DESC, createdAtEpochMs ASC")
    suspend fun getByTag(tag: String): List<DownloadEntity>

    @Query(
        "SELECT * FROM downloads WHERE groupName = :groupName " +
            "ORDER BY priority DESC, createdAtEpochMs ASC",
    )
    suspend fun getByGroup(groupName: String): List<DownloadEntity>

    @Query("SELECT * FROM downloads WHERE status IN (:statuses) ORDER BY priority DESC, createdAtEpochMs ASC")
    suspend fun getByStatuses(statuses: List<String>): List<DownloadEntity>

    @Query(
        "SELECT * FROM downloads WHERE destination = :destination " +
            "AND status IN (:statuses) LIMIT 1",
    )
    suspend fun findByDestination(
        destination: String,
        statuses: List<String>,
    ): DownloadEntity?

    @Query("DELETE FROM downloads WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("UPDATE downloads SET priority = :priority, updatedAtEpochMs = :now WHERE id = :id")
    suspend fun updatePriority(
        id: String,
        priority: Int,
        now: Long,
    )

    @Query(SUMMARY)
    fun observeSummary(tag: String?, groupName: String?): Flow<DownloadSummary>

    @Query(SUMMARY)
    suspend fun summary(tag: String?, groupName: String?): DownloadSummary

    @Insert(onConflict = androidx.room.OnConflictStrategy.REPLACE)
    suspend fun retain(part: RetainedPart)

    @Query("SELECT * FROM retained_parts WHERE modified < :before")
    suspend fun retained(before: Long): List<RetainedPart>

    @Query("SELECT EXISTS(SELECT 1 FROM downloads WHERE destination = :path OR tempDestination = :path)")
    suspend fun references(path: String): Boolean

    @Query("DELETE FROM retained_parts WHERE path = :path")
    suspend fun forget(path: String)

    @Insert
    suspend fun insert(entity: DownloadEntity)

    @Update
    suspend fun update(entity: DownloadEntity)

    @Query("""
        SELECT id FROM downloads WHERE (destination = :path OR tempDestination = :path)
        AND status IN (:statuses) LIMIT 1
    """)
    suspend fun findPathOwner(path: String, statuses: List<String>): String?

    @Query("""
        SELECT id FROM downloads WHERE status = 'queued' AND startAtEpochMs <= :now AND id NOT IN (:excluded)
        ORDER BY priority DESC, createdAtEpochMs ASC, rowid ASC LIMIT :limit
    """)
    suspend fun nextQueued(limit: Int, excluded: List<String>, now: Long): List<String>

    @Query("""
        UPDATE downloads SET status = 'starting', commitSha256 = NULL, errorCategory = NULL, errorMessage = NULL,
          retryable = 0, nextAttemptAtEpochMs = NULL, updatedAtEpochMs = :now
        WHERE id = :id AND status IN ('queued', 'retry_waiting') AND pendingStopReason IS NULL
    """)
    suspend fun claim(id: String, now: Long): Int

    @Query("""
        UPDATE downloads SET status = 'running', bytesDownloaded = :bytes, totalBytes = :total,
          bytesPerSecond = :speed, eTag = :eTag, lastModified = :modified,
          mimeType = COALESCE(:mimeType, mimeType), updatedAtEpochMs = :now
        WHERE id = :id AND status IN ('starting', 'running') AND pendingStopReason IS NULL
    """)
    suspend fun progress(
        id: String, bytes: Long, total: Long?, speed: Long?, eTag: String?,
        modified: String?, mimeType: String?, now: Long,
    ): Int
}

private const val SUMMARY = """
    SELECT COUNT(*) AS totalCount,
        COUNT(CASE WHEN active THEN 1 END) AS activeCount,
        COUNT(CASE WHEN NOT active THEN 1 END) AS terminalCount,
        COUNT(CASE WHEN status = 'queued' THEN 1 END) AS queuedCount,
        COUNT(CASE WHEN status = 'retry_waiting' THEN 1 END) AS retryWaitingCount,
        COUNT(CASE WHEN status = 'running' THEN 1 END) AS runningCount,
        COUNT(CASE WHEN status = 'paused' THEN 1 END) AS pausedCount,
        COUNT(CASE WHEN status = 'success' THEN 1 END) AS successCount,
        COUNT(CASE WHEN status = 'failed' THEN 1 END) AS failedCount,
        COUNT(CASE WHEN status = 'cancelled' THEN 1 END) AS cancelledCount,
        COALESCE(SUM(CASE WHEN active THEN bytesDownloaded END), 0) AS activeBytesDownloaded,
        SUM(CASE WHEN active THEN totalBytes END) AS activeKnownTotalBytes,
        SUM(CASE WHEN status = 'running' THEN bytesPerSecond END) AS runningBytesPerSecond
    FROM (
        SELECT status, bytesDownloaded, totalBytes, bytesPerSecond,
            status IN ('queued', 'retry_waiting', 'starting', 'running', 'paused') AS active
        FROM downloads
        WHERE (:tag IS NULL OR tag = :tag) AND (:groupName IS NULL OR groupName = :groupName)
    )
"""
