package com.kairowan.flowdownload.sample

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 轻量级本地回环演示服务器（仅监听 127.0.0.1），
 * 让 Sample App 在完全离线环境下也能真实体验：
 * - HTTP Range 206 断点续传与强 ETag
 * - 多路分片并发下载（parallelism = 4）与 SHA-256 校验
 * - 503 + Retry-After 自动退避重试
 * - 批量优先级调度与分组加权进度
 * - 文本/图片/二进制文件的完整落盘与系统打开/分享
 */
class LocalDemoServer {
    data class DemoAsset(
        val path: String,
        val displayName: String,
        val mimeType: String,
        val sizeBytes: Int,
        val sha256: String,
        val etag: String,
        val chunkDelayMs: Long,
    )

    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var executor: ExecutorService? = null
    private val flakyAttempts = ConcurrentHashMap<String, AtomicInteger>()

    @Volatile
    var port: Int = 0
        private set

    val baseUrl: String
        get() = "http://127.0.0.1:$port"

    private val assets: Map<String, AssetSpec> = buildAssetCatalog()

    fun start() {
        if (!running.compareAndSet(false, true)) return
        val socket = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
        serverSocket = socket
        port = socket.localPort
        val pool = Executors.newCachedThreadPool()
        executor = pool
        pool.execute {
            while (running.get()) {
                val client = try {
                    socket.accept()
                } catch (_: Exception) {
                    break
                }
                pool.execute { handleClient(client) }
            }
        }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        runCatching { serverSocket?.close() }
        serverSocket = null
        executor?.shutdownNow()
        executor = null
    }

    fun urlFor(path: String): String = "$baseUrl$path"

    fun assetInfo(path: String): DemoAsset {
        val spec = requireNotNull(assets[path]) { "Unknown demo asset: $path" }
        return spec.info
    }

    fun resetFlakyCounter(key: String = FLAKY_PATH) {
        flakyAttempts.remove(key)
    }

    private fun handleClient(socket: Socket) {
        socket.use { conn ->
            conn.soTimeout = 15_000
            val input = BufferedInputStream(conn.getInputStream())
            val requestLine = readLine(input) ?: return
            val parts = requestLine.split(' ')
            if (parts.size < 2) return
            val method = parts[0]
            val rawTarget = parts[1]
            val path = rawTarget.substringBefore('?')
            val query = rawTarget.substringAfter('?', "")

            val headers = LinkedHashMap<String, String>()
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                }
            }

            val out = conn.getOutputStream()
            if (method != "GET" && method != "HEAD") {
                writeSimpleResponse(out, 405, "Method Not Allowed", "Only GET/HEAD supported")
                return
            }

            val spec = assets[path]
            if (spec == null) {
                writeSimpleResponse(out, 404, "Not Found", "Asset not found: $path")
                return
            }

            // 模拟 503 + Retry-After：前 2 次返回 503，第 3 次起恢复正常下载。
            if (path == FLAKY_PATH) {
                val attemptKey = if (query.isNotBlank()) "$path?$query" else path
                val attempt = flakyAttempts.computeIfAbsent(attemptKey) { AtomicInteger(0) }.incrementAndGet()
                if (attempt <= 2) {
                    val body = "Simulated transient 503 (attempt $attempt/2)".toByteArray(StandardCharsets.UTF_8)
                    val headerText = buildString {
                        append("HTTP/1.1 503 Service Unavailable\r\n")
                        append("Content-Type: text/plain; charset=utf-8\r\n")
                        append("Retry-After: 3\r\n")
                        append("Content-Length: ${body.size}\r\n")
                        append("Connection: close\r\n\r\n")
                    }
                    out.write(headerText.toByteArray(StandardCharsets.US_ASCII))
                    if (method != "HEAD") out.write(body)
                    out.flush()
                    return
                }
            }

            val total = spec.info.sizeBytes
            val rangeHeader = headers["range"]
            val ifRange = headers["if-range"]
            val allowRange = ifRange == null || ifRange == spec.info.etag

            var start = 0
            var end = total - 1
            var isPartial = false

            if (rangeHeader != null && allowRange && rangeHeader.startsWith("bytes=")) {
                val rangeSpec = rangeHeader.removePrefix("bytes=").substringBefore(',').trim()
                val dash = rangeSpec.indexOf('-')
                if (dash >= 0) {
                    val startText = rangeSpec.substring(0, dash).trim()
                    val endText = rangeSpec.substring(dash + 1).trim()
                    val parsedStart = startText.toIntOrNull()
                    val parsedEnd = endText.toIntOrNull()
                    if (parsedStart != null && parsedStart in 0 until total) {
                        start = parsedStart
                        end = (parsedEnd ?: (total - 1)).coerceIn(start, total - 1)
                        isPartial = true
                    } else if (parsedStart != null && parsedStart >= total) {
                        val headerText = buildString {
                            append("HTTP/1.1 416 Range Not Satisfiable\r\n")
                            append("Content-Range: bytes */$total\r\n")
                            append("Content-Length: 0\r\n")
                            append("Connection: close\r\n\r\n")
                        }
                        out.write(headerText.toByteArray(StandardCharsets.US_ASCII))
                        out.flush()
                        return
                    }
                }
            }

            val length = end - start + 1
            val statusLine = if (isPartial) "HTTP/1.1 206 Partial Content" else "HTTP/1.1 200 OK"
            val responseHeaders = buildString {
                append("$statusLine\r\n")
                append("Content-Type: ${spec.info.mimeType}\r\n")
                append("Accept-Ranges: bytes\r\n")
                append("ETag: ${spec.info.etag}\r\n")
                append("Content-Length: $length\r\n")
                if (isPartial) {
                    append("Content-Range: bytes $start-$end/$total\r\n")
                }
                append("Connection: close\r\n\r\n")
            }
            out.write(responseHeaders.toByteArray(StandardCharsets.US_ASCII))
            out.flush()
            if (method == "HEAD") return

            // 分块流式写出，让 UI 能够流畅观测进度、速度、暂停与 Range 续传。
            val chunkSize = 24 * 1024
            var offset = start
            while (offset <= end && running.get()) {
                val count = minOf(chunkSize, end - offset + 1)
                if (spec.fixedBytes != null) {
                    out.write(spec.fixedBytes, offset, count)
                } else {
                    out.write(generateSlice(spec.seed, offset, count))
                }
                out.flush()
                offset += count
                if (spec.info.chunkDelayMs > 0L && offset <= end && length > 1) {
                    try {
                        Thread.sleep(spec.info.chunkDelayMs)
                    } catch (_: InterruptedException) {
                        return
                    }
                }
            }
        }
    }

    private fun readLine(input: BufferedInputStream): String? {
        val buffer = ByteArrayOutputStream()
        var prev = -1
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (buffer.size() == 0) null else buffer.toString(StandardCharsets.US_ASCII.name())
            }
            if (b == '\n'.code) {
                val bytes = buffer.toByteArray()
                val len = if (prev == '\r'.code && bytes.isNotEmpty()) bytes.size - 1 else bytes.size
                return String(bytes, 0, len, StandardCharsets.US_ASCII)
            }
            buffer.write(b)
            prev = b
        }
    }

    private fun writeSimpleResponse(out: OutputStream, code: Int, reason: String, text: String) {
        val body = text.toByteArray(StandardCharsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 $code $reason\r\n")
            append("Content-Type: text/plain; charset=utf-8\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(headers.toByteArray(StandardCharsets.US_ASCII))
        out.write(body)
        out.flush()
    }

    private data class AssetSpec(
        val info: DemoAsset,
        val seed: Int,
        val fixedBytes: ByteArray? = null,
    )

    private fun buildAssetCatalog(): Map<String, AssetSpec> {
        val noteContent = buildString {
            appendLine("# FlowDownload Sample Report")
            appendLine()
            appendLine("This file was downloaded locally via FlowDownload.")
            appendLine("- Supports HTTP Range 206 resume & strong ETag validation")
            appendLine("- Supports multi-segment parallel download with SHA-256 verification")
            appendLine("- Supports In-Process priority queue & WorkManager background constraints")
            appendLine("- Supports FlowDownloadActions (Open / Share / Install)")
        }.toByteArray(StandardCharsets.UTF_8)

        val pngBytes = createDemoPngBytes()

        val specs = listOf(
            syntheticSpec(STANDARD_PATH, "flow-standard-package.bin", "application/octet-stream", 1_600_000, 11, 22L),
            syntheticSpec(PARALLEL_PATH, "flow-parallel-4x.bin", "application/octet-stream", 2_400_000, 23, 18L),
            syntheticSpec(THROTTLED_PATH, "flow-throttled-stream.bin", "application/octet-stream", 900_000, 31, 6L),
            syntheticSpec(FLAKY_PATH, "flow-auto-retry.bin", "application/octet-stream", 720_000, 47, 16L),
            syntheticSpec(DELAYED_PATH, "flow-scheduled-asset.bin", "application/octet-stream", 640_000, 53, 14L),
            syntheticSpec(CONFLICT_PATH, "flow-conflict-target.bin", "application/octet-stream", 1_400_000, 61, 28L),
            syntheticSpec(PACK_1_PATH, "pack-core-engine.bin", "application/octet-stream", 960_000, 71, 20L),
            syntheticSpec(PACK_2_PATH, "pack-ui-theme.bin", "application/octet-stream", 840_000, 73, 20L),
            syntheticSpec(PACK_3_PATH, "pack-audio-bank.bin", "application/octet-stream", 1_080_000, 79, 20L),
            syntheticSpec(PACK_4_PATH, "pack-hd-textures.bin", "application/octet-stream", 1_200_000, 83, 20L),
            fixedSpec(NOTE_PATH, "flowdownload-report.txt", "text/plain", noteContent, 0L),
            fixedSpec(IMAGE_PATH, "flowdownload-cover.png", "image/png", pngBytes, 0L),
        )
        return specs.associateBy { it.info.path }
    }

    private fun syntheticSpec(
        path: String,
        displayName: String,
        mimeType: String,
        sizeBytes: Int,
        seed: Int,
        chunkDelayMs: Long,
    ): AssetSpec {
        val digest = MessageDigest.getInstance("SHA-256")
        var offset = 0
        val block = 32 * 1024
        while (offset < sizeBytes) {
            val count = minOf(block, sizeBytes - offset)
            digest.update(generateSlice(seed, offset, count))
            offset += count
        }
        val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
        return AssetSpec(
            info = DemoAsset(
                path = path,
                displayName = displayName,
                mimeType = mimeType,
                sizeBytes = sizeBytes,
                sha256 = sha256,
                etag = "\"flow-${sha256.take(16)}\"",
                chunkDelayMs = chunkDelayMs,
            ),
            seed = seed,
        )
    }

    private fun fixedSpec(
        path: String,
        displayName: String,
        mimeType: String,
        bytes: ByteArray,
        chunkDelayMs: Long,
    ): AssetSpec {
        val sha256 = MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
        return AssetSpec(
            info = DemoAsset(
                path = path,
                displayName = displayName,
                mimeType = mimeType,
                sizeBytes = bytes.size,
                sha256 = sha256,
                etag = "\"flow-${sha256.take(16)}\"",
                chunkDelayMs = chunkDelayMs,
            ),
            seed = 0,
            fixedBytes = bytes,
        )
    }

    private fun generateSlice(seed: Int, offset: Int, count: Int): ByteArray {
        val data = ByteArray(count)
        for (i in 0 until count) {
            val pos = offset + i
            data[i] = ((pos * 31 + seed * 17 + (pos ushr 8)) and 0xFF).toByte()
        }
        return data
    }

    /** 最小合法 1x1 翡翠绿 PNG 字节，用于 MediaStore Pictures 演示，无需外部图片资源。 */
    private fun createDemoPngBytes(): ByteArray = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
        0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
        0x08, 0x02, 0x00, 0x00, 0x00, 0x90.toByte(), 0x77, 0x53, 0xDE.toByte(),
        0x00, 0x00, 0x00, 0x0C, 0x49, 0x44, 0x41, 0x54,
        0x08, 0xD7.toByte(), 0x63, 0x60, 0x98.toByte(), 0xA8.toByte(), 0x02, 0x00,
        0x00, 0xE7.toByte(), 0x00, 0xBE.toByte(), 0x6A, 0x35, 0x5A, 0x3D,
        0x00, 0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44,
        0xAE.toByte(), 0x42, 0x60, 0x82.toByte(),
    )

    companion object {
        const val STANDARD_PATH = "/files/standard.bin"
        const val PARALLEL_PATH = "/files/parallel.bin"
        const val THROTTLED_PATH = "/files/throttled.bin"
        const val FLAKY_PATH = "/files/flaky.bin"
        const val DELAYED_PATH = "/files/delayed.bin"
        const val CONFLICT_PATH = "/files/conflict.bin"
        const val PACK_1_PATH = "/files/pack-1.bin"
        const val PACK_2_PATH = "/files/pack-2.bin"
        const val PACK_3_PATH = "/files/pack-3.bin"
        const val PACK_4_PATH = "/files/pack-4.bin"
        const val NOTE_PATH = "/files/report.txt"
        const val IMAGE_PATH = "/files/cover.png"
        val WRONG_SHA256 = "0".repeat(64)
    }
}
