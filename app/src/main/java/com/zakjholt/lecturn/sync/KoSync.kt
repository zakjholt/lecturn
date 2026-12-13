package com.zakjholt.lecturn.sync

import com.zakjholt.lecturn.net.Http
import com.zakjholt.lecturn.net.HttpException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

/**
 * A KOReader sync ("kosync") account: the protocol KOReader, CrossPoint and Grimmory (at `/api/koreader`) speak.
 * [key] is the MD5 of the password, as the protocol sends it.
 */
data class KoAccount(val baseUrl: String, val username: String, val key: String)

/** Progress as a kosync server stores it. [progress] is a KOReader XPointer; [percentage] is 0..1. */
@Serializable
data class KoProgress(
    val document: String? = null,
    val progress: String? = null,
    val percentage: Float? = null,
    val device: String? = null,
    @SerialName("device_id") val deviceId: String? = null,
    /** Seconds since the epoch, set by the server. */
    val timestamp: Long? = null,
)

object KoDocument {
    /**
     * KOReader's document id: the MD5 of 1 KiB chunks at offsets 0 and 1024 << 2i (i = 0..10). Grimmory and
     * CrossPoint compute the same, so a book downloaded from Grimmory matches the copy on the e-reader.
     */
    fun partialMd5(file: File): String {
        val md5 = MessageDigest.getInstance("MD5")
        val buffer = ByteArray(1024)
        RandomAccessFile(file, "r").use { raf ->
            for (i in -1..10) {
                val offset = if (i < 0) 0L else 1024L shl (2 * i)
                if (offset >= raf.length()) break
                raf.seek(offset)
                val read = raf.read(buffer)
                if (read > 0) md5.update(buffer, 0, read)
            }
        }
        return md5.digest().joinToString("") { "%02x".format(it) }
    }

    fun md5Hex(text: String): String =
        MessageDigest.getInstance("MD5").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
}

class KoSyncClient {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true; isLenient = true }
    private val jsonType = "application/json".toMediaType()

    private fun request(account: KoAccount, path: String): Request.Builder {
        val url = account.baseUrl.trimEnd('/').toHttpUrl().newBuilder().addPathSegments(path).build()
        return Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.koreader.v1+json, application/json")
            .header("x-auth-user", account.username)
            .header("x-auth-key", account.key)
    }

    /** Stored progress for [document], or null if the server has none. */
    suspend fun progress(account: KoAccount, document: String): KoProgress? = withContext(Dispatchers.IO) {
        Http.client.newCall(request(account, "syncs/progress/$document").get().build()).execute().use { response ->
            if (response.code == 404) return@withContext null
            if (!response.isSuccessful) throw HttpException(response.code, "Sync server returned HTTP ${response.code}")
            val text = response.body?.string().orEmpty()
            if (text.isBlank()) return@withContext null
            json.decodeFromString(KoProgress.serializer(), text)
                .takeIf { !it.progress.isNullOrBlank() || it.percentage != null }
        }
    }

    suspend fun push(
        account: KoAccount,
        document: String,
        xpointer: String,
        percentage: Double,
        device: String,
        deviceId: String,
    ) = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("document", document)
            put("progress", xpointer)
            put("percentage", (percentage.coerceIn(0.0, 1.0) * 10_000).toLong() / 10_000.0)
            put("device", device)
            put("device_id", deviceId)
        }.toString().toRequestBody(jsonType)
        Http.client.newCall(request(account, "syncs/progress").put(body).build()).execute().use { response ->
            if (!response.isSuccessful) throw HttpException(response.code, "Sync server returned HTTP ${response.code}")
        }
    }
}
