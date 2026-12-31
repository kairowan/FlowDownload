package com.kairowan.flowdownload.download.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** 公开快照只保留可显示的 URL。精确查询仍以宿主提交的原始 URL 为准。 */
internal fun displayUrl(url: String): String {
    val parsed = url.toHttpUrlOrNull() ?: return "[invalid URL]"
    if (parsed.query == null && parsed.fragment == null && '@' !in url) return url
    return parsed.newBuilder().username("").password("").query(null).fragment(null).build().toString()
}

internal fun urlIndex(url: String): String {
    val display = displayUrl(url)
    if (display == url) return url
    val digest = MessageDigest.getInstance("SHA-256").digest(url.encodeToByteArray())
    return display + "#" + Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
}

internal class HeaderCodec(private val key: () -> SecretKey) {
    class Request(val url: String, val headers: Map<String, String>, val mirrors: List<String> = emptyList())

    fun encode(id: String, url: String, headers: Map<String, String>, mirrors: List<String> = emptyList()): String {
        val index = urlIndex(url)
        if (headers.isEmpty() && index == url && mirrors.isEmpty()) return ""
        val payload = StringMapCodec.encode(mapOf(
            "url" to url, "headers" to StringMapCodec.encode(headers),
            "mirrors" to StringMapCodec.encode(mirrors.indices.associate { it.toString() to mirrors[it] }),
        ))
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(binding(id, index))
        return Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(payload.encodeToByteArray()))
    }

    fun decode(id: String, index: String, blob: String): Request {
        if (blob.isEmpty()) {
            require('#' !in index) { "Missing protected URL" }
            return Request(index, emptyMap())
        }
        val bytes = Base64.getDecoder().decode(blob)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
        cipher.updateAAD(binding(id, index))
        val payload = StringMapCodec.decode(cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString())
        val mirrors = StringMapCodec.decode(payload["mirrors"].orEmpty())
        return Request(payload.getValue("url"), StringMapCodec.decode(payload.getValue("headers")),
            List(mirrors.size) { mirrors.getValue(it.toString()) })
    }

    private fun binding(id: String, index: String) = "${id.length}:$id$index".encodeToByteArray()

    companion object {
        private const val ALIAS = "com.kairowan.flowdownload.request.v1"
        val android = HeaderCodec { androidKey }

        private val androidKey by lazy {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            store.getKey(ALIAS, null) as? SecretKey ?: KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore",
            ).apply {
                init(
                    KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .build(),
                )
            }.generateKey()
        }
    }
}
