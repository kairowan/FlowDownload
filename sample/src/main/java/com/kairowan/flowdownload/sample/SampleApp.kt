package com.kairowan.flowdownload.sample

import android.app.Application
import com.kairowan.flowdownload.DownloadHttpStack
import com.kairowan.flowdownload.DownloadRuntimeMode
import com.kairowan.flowdownload.FlowDownload
import com.kairowan.flowdownload.FlowDownloadConfig
import com.kairowan.flowdownload.FlowDownloadHttpComponentFactory
import com.kairowan.flowdownload.FlowDownloadNotificationConfig
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.OkHttpClient
import retrofit2.Retrofit

/**
 * 演示宿主自定义网络组件工厂（可反射恢复，兼容 WORK_MANAGER 模式）：
 * 自动为请求注入示例头，并将请求耗时记录到诊断流中。
 */
object SampleHttpComponentFactory : FlowDownloadHttpComponentFactory {
    override fun createOkHttpClient(
        config: FlowDownloadConfig,
        builder: OkHttpClient.Builder,
    ): OkHttpClient {
        return builder
            .addInterceptor { chain ->
                val request = chain.request().newBuilder()
                    .header("X-FlowDownload-Sample", "1.0.0")
                    .build()
                val startNs = System.nanoTime()
                val response = chain.proceed(request)
                val costMs = (System.nanoTime() - startNs) / 1_000_000L
                SampleDiagnostics.record(
                    source = "HTTP",
                    message = "${request.method} ${request.url.encodedPath} -> ${response.code} (${costMs}ms)",
                )
                response
            }
            .build()
    }

    override fun createRetrofit(
        config: FlowDownloadConfig,
        okHttpClient: OkHttpClient,
        builder: Retrofit.Builder,
    ): Retrofit {
        return builder.client(okHttpClient).build()
    }
}

data class DiagnosticEntry(
    val id: Long,
    val timestamp: String,
    val source: String,
    val message: String,
)

/** 聚合 FlowDownload.logger、DownloadEvent 和 HTTP 拦截器的实时诊断日志。 */
object SampleDiagnostics {
    private val sequence = java.util.concurrent.atomic.AtomicLong(0L)
    private val timeFormat = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    }
    private val _entries = MutableStateFlow<List<DiagnosticEntry>>(emptyList())
    val entries: StateFlow<List<DiagnosticEntry>> = _entries.asStateFlow()

    fun record(source: String, message: String) {
        val entry = DiagnosticEntry(
            id = sequence.incrementAndGet(),
            timestamp = timeFormat.get()?.format(Date()).orEmpty(),
            source = source,
            message = message,
        )
        _entries.update { current -> (listOf(entry) + current).take(80) }
    }

    fun clear() {
        _entries.value = emptyList()
    }
}

class SampleApp : Application() {
    lateinit var demoServer: LocalDemoServer
        private set

    override fun onCreate() {
        super.onCreate()
        demoServer = LocalDemoServer().apply { start() }

        FlowDownload.logger = { event ->
            SampleDiagnostics.record(source = "SDK", message = event)
        }
        FlowDownload.refreshUrl = { downloadId ->
            SampleDiagnostics.record(
                source = "AUTH",
                message = "refreshUrl hook triggered for ${downloadId.value.take(8)}",
            )
            // 宿主可在此返回同源 HTTPS 新签名链接；示例返回 null 表示不替换。
            null
        }
        FlowDownload.initialize(
            context = applicationContext,
            config = FlowDownloadConfig(
                maxConcurrentDownloads = 2,
                progressThrottleMillis = 120L,
                retryBackoffMillis = 3_000L,
                runtimeMode = DownloadRuntimeMode.IN_PROCESS,
                httpStack = DownloadHttpStack.OKHTTP,
                httpComponentFactoryClassName = SampleHttpComponentFactory::class.java.name,
                notification = FlowDownloadNotificationConfig(
                    enabled = true,
                    showTerminalNotifications = true,
                    showControlActions = true,
                    showTerminalActions = true,
                    includeShareActionInTerminalActions = true,
                ),
            ),
            httpComponentFactory = SampleHttpComponentFactory,
        )
    }

    override fun onTerminate() {
        demoServer.stop()
        super.onTerminate()
    }
}
