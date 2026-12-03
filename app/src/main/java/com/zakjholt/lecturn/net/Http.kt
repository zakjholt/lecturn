package com.zakjholt.lecturn.net

import com.zakjholt.lecturn.data.Server
import com.zakjholt.lecturn.data.ServerType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

class HttpException(val code: Int, message: String) : IOException(message)

object Http {
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    /** Resolves [href] against [base], returning [href] unchanged if it can't be resolved. */
    fun resolve(base: String, href: String): String =
        base.toHttpUrlOrNull()?.resolve(href)?.toString() ?: href

    fun normalizeBaseUrl(input: String): String {
        var url = input.trim()
        if (!url.startsWith("http://") && !url.startsWith("https://")) url = "https://$url"
        return url
    }

    suspend fun execute(request: Request): Response = withContext(Dispatchers.IO) {
        client.newCall(request).execute()
    }

    suspend fun getString(request: Request): String = withContext(Dispatchers.IO) {
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw HttpException(response.code, "HTTP ${response.code} for ${request.url}")
            response.body?.string() ?: ""
        }
    }

    data class DownloadResult(val fileName: String?, val contentType: String?)

    /** Streams [request] into [dest], reporting progress in 0..1 (or -1 if unknown). */
    suspend fun download(request: Request, dest: File, onProgress: (Float) -> Unit): DownloadResult =
        withContext(Dispatchers.IO) {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw HttpException(response.code, "HTTP ${response.code}")
                val body = response.body ?: throw IOException("Empty response")
                val total = body.contentLength()
                val tmp = File(dest.parentFile, dest.name + ".part")
                body.byteStream().use { input ->
                    tmp.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var read: Int
                        var done = 0L
                        var lastReport = 0L
                        while (input.read(buffer).also { read = it } >= 0) {
                            coroutineContext.ensureActive()
                            output.write(buffer, 0, read)
                            done += read
                            if (done - lastReport > 128 * 1024) {
                                lastReport = done
                                onProgress(if (total > 0) done.toFloat() / total else -1f)
                            }
                        }
                    }
                }
                if (!tmp.renameTo(dest)) {
                    tmp.copyTo(dest, overwrite = true)
                    tmp.delete()
                }
                onProgress(1f)
                DownloadResult(
                    fileName = parseContentDispositionFileName(response.header("Content-Disposition")),
                    contentType = response.header("Content-Type"),
                )
            }
        }

    private fun parseContentDispositionFileName(header: String?): String? {
        if (header == null) return null
        Regex("filename\\*=(?:UTF-8'')?([^;]+)", RegexOption.IGNORE_CASE).find(header)?.let {
            return java.net.URLDecoder.decode(it.groupValues[1].trim('"', ' '), "UTF-8")
        }
        Regex("filename=\"?([^\";]+)\"?", RegexOption.IGNORE_CASE).find(header)?.let {
            return it.groupValues[1].trim()
        }
        return null
    }
}

/** Value of the Authorization header to send to [this] server, if any. */
fun Server.authorization(): String? = when (type) {
    ServerType.OPDS -> if (username.isNotBlank()) Credentials.basic(username, password) else null
    ServerType.GRIMMORY -> accessToken?.let { "Bearer $it" }
}

fun Request.Builder.authFor(server: Server?): Request.Builder {
    server?.authorization()?.let { header("Authorization", it) }
    return this
}
