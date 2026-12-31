package com.kairowan.flowdownload

import android.content.Context
import androidx.room.Room
import com.kairowan.flowdownload.download.data.DownloadStore
import com.kairowan.flowdownload.download.data.RoomDownloadStore
import com.kairowan.flowdownload.download.data.local.DownloadDatabase
import com.kairowan.flowdownload.download.model.Clock
import com.kairowan.flowdownload.download.model.SystemClock
import com.kairowan.flowdownload.download.network.HttpDownloadEngine
import com.kairowan.flowdownload.download.network.OkHttpDownloadEngine
import com.kairowan.flowdownload.download.network.RetrofitDownloadEngine
import com.kairowan.flowdownload.download.storage.AndroidDownloadDestinationAccess
import com.kairowan.flowdownload.download.storage.DownloadDestinationAccess
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import retrofit2.Retrofit

/**
 * @author 浩楠
 * @date 2026/6/9
 *  描述: 下载库组件装配器，负责为前台仓库和后台 Worker 构建一致的数据库、存储和网络引擎。
 */
object FlowDownloadComponents {
    fun create(
        context: Context,
        config: FlowDownloadConfig,
        clock: Clock = SystemClock,
    ): CreatedComponents {
        val database = Room.databaseBuilder(
            context.applicationContext,
            DownloadDatabase::class.java,
            config.databaseName,
        ).enableMultiInstanceInvalidation().addMigrations(
            DownloadDatabase.MIGRATION_1_2,
            DownloadDatabase.MIGRATION_2_3,
            DownloadDatabase.MIGRATION_3_4,
            DownloadDatabase.MIGRATION_4_5,
            DownloadDatabase.MIGRATION_5_6,
            DownloadDatabase.MIGRATION_6_7,
            DownloadDatabase.MIGRATION_7_8,
        )
            .build()
        val destinationAccess: DownloadDestinationAccess = AndroidDownloadDestinationAccess(
            context = context.applicationContext,
        )
        val store: DownloadStore = RoomDownloadStore(database, destinationAccess)
        val factory = FlowDownloadHttpComponentFactories.resolve(config)
        val okHttpClient = factory.createOkHttpClient(
            config = config,
            builder = defaultOkHttpBuilder(config),
        )
        val engine: HttpDownloadEngine = when (config.httpStack) {
            DownloadHttpStack.OKHTTP -> OkHttpDownloadEngine(
                clock = clock,
                client = okHttpClient,
                progressThrottleMs = config.progressThrottleMillis,
                destinationAccess = destinationAccess,
            )

            DownloadHttpStack.RETROFIT -> RetrofitDownloadEngine(
                clock = clock,
                retrofit = factory.createRetrofit(
                    config = config,
                    okHttpClient = okHttpClient,
                    builder = defaultRetrofitBuilder(okHttpClient),
                ),
                progressThrottleMs = config.progressThrottleMillis,
                destinationAccess = destinationAccess,
            )
        }
        return CreatedComponents(
            database = database,
            store = store,
            engine = engine,
            clock = clock,
            destinationAccess = destinationAccess,
        )
    }

    private fun defaultOkHttpBuilder(config: FlowDownloadConfig): OkHttpClient.Builder {
        return OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(config.connectTimeoutMillis.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(config.readTimeoutMillis.toLong(), TimeUnit.MILLISECONDS)
    }

    private fun defaultRetrofitBuilder(okHttpClient: OkHttpClient): Retrofit.Builder {
        return Retrofit.Builder()
            .baseUrl("https://localhost/")
            .client(okHttpClient)
            .validateEagerly(true)
    }
}

/**
 * 下载库已构建组件集合，用于在不同运行时之间传递统一的依赖实例。
 */
data class CreatedComponents(
    val database: DownloadDatabase,
    val store: DownloadStore,
    val engine: HttpDownloadEngine,
    val clock: Clock,
    val destinationAccess: DownloadDestinationAccess,
)
