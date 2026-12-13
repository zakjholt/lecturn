package com.zakjholt.lecturn.grimmory

import com.zakjholt.lecturn.data.Server
import com.zakjholt.lecturn.data.Store
import com.zakjholt.lecturn.net.Http
import com.zakjholt.lecturn.net.HttpException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.time.Instant

// ---- DTOs (subset of Grimmory's /api/v1/app API) ----

@Serializable
data class GTokens(val accessToken: String? = null, val refreshToken: String? = null)

@Serializable
data class GPage<T>(
    val content: List<T> = emptyList(),
    val page: Int = 0,
    val totalPages: Int = 0,
    val totalElements: Long = 0,
    val hasNext: Boolean = false,
)

@Serializable
data class GBook(
    val id: Long,
    val title: String? = null,
    val authors: List<String>? = null,
    val readStatus: String? = null,
    val seriesName: String? = null,
    val seriesNumber: Float? = null,
    val readProgress: Float? = null,
    val primaryFileId: Long? = null,
    val primaryFileType: String? = null,
    val primaryFileName: String? = null,
    val coverUpdatedOn: JsonElement? = null,
    val lastReadTime: JsonElement? = null,
) {
    val displayTitle: String get() = title?.takeIf { it.isNotBlank() } ?: primaryFileName ?: "Untitled"
    val authorLine: String get() = authors.orEmpty().joinToString(", ")
}

@Serializable
data class GFile(
    val id: Long,
    val fileName: String? = null,
    val bookType: String? = null,
    val extension: String? = null,
    @SerialName("primary") val primary: Boolean = false,
    @SerialName("book") val book: Boolean = true,
)

@Serializable
data class GEpubProgress(
    val cfi: String? = null,
    val href: String? = null,
    val percentage: Float? = null,
    val updatedAt: JsonElement? = null,
)

@Serializable
data class GPageProgress(
    val page: Int? = null,
    val percentage: Float? = null,
    val updatedAt: JsonElement? = null,
)

@Serializable
data class GBookDetail(
    val id: Long,
    val title: String? = null,
    val subtitle: String? = null,
    val authors: List<String>? = null,
    val description: String? = null,
    val publisher: String? = null,
    val publishedDate: String? = null,
    val pageCount: Int? = null,
    val seriesName: String? = null,
    val seriesNumber: Float? = null,
    val libraryName: String? = null,
    val readStatus: String? = null,
    val readProgress: Float? = null,
    val primaryFileType: String? = null,
    val files: List<GFile>? = null,
    val coverUpdatedOn: JsonElement? = null,
    val epubProgress: GEpubProgress? = null,
    val pdfProgress: GPageProgress? = null,
    val cbxProgress: GPageProgress? = null,
)

@Serializable
data class GKoreaderProgress(
    /** KOReader reports progress as a fraction, 0..1. */
    val percentage: Float? = null,
    val device: String? = null,
    val deviceId: String? = null,
    val lastSyncTime: JsonElement? = null,
)

/** The KOReader sync login a Grimmory user set up in Grimmory's settings. */
@Serializable
data class GKoreaderUser(
    val username: String? = null,
    val passwordMD5: String? = null,
    val syncEnabled: Boolean = false,
)

@Serializable
data class GProgress(
    /** Percent, 0..100. */
    val readProgress: Float? = null,
    val readStatus: String? = null,
    val lastReadTime: JsonElement? = null,
    val epubProgress: GEpubProgress? = null,
    val pdfProgress: GPageProgress? = null,
    val cbxProgress: GPageProgress? = null,
    val koreaderProgress: GKoreaderProgress? = null,
)

@Serializable
data class GLibrary(val id: Long, val name: String = "Library", val bookCount: Long = 0)

@Serializable
data class GShelf(val id: Long, val name: String = "Shelf", val bookCount: Int = 0)

/** A cover image request: [url] plus a stable cache key and optional auth header. */
data class RemoteImage(val url: String, val cacheKey: String, val authorization: String? = null)

/** Reading progress fractions from Grimmory are percentages (0..100). */
fun Float?.asFraction(): Float = when {
    this == null -> 0f
    this > 1f -> (this / 100f).coerceIn(0f, 1f)
    else -> this.coerceIn(0f, 1f)
}

fun JsonElement?.toEpochMillis(): Long? {
    val prim = this as? JsonPrimitive ?: return null
    if (prim.isString) return runCatching { Instant.parse(prim.content).toEpochMilli() }.getOrNull()
    val number = prim.content.toDoubleOrNull() ?: return null
    // Jackson writes Instants as seconds (with fraction) when timestamps are enabled.
    return if (number > 1e11) number.toLong() else (number * 1000).toLong()
}

private const val CONTINUE_READING_LIMIT = 30
private val IN_PROGRESS_STATUSES = listOf("READING", "RE_READING")

class GrimmoryClient(private val store: Store) {
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        coerceInputValues = true
        isLenient = true
    }
    private val authLock = Mutex()
    private val jsonType = "application/json".toMediaType()

    private fun base(server: Server): HttpUrl = server.url.trimEnd('/').toHttpUrl()

    private fun url(server: Server, path: String, query: Map<String, Any?> = emptyMap()): HttpUrl {
        val b = base(server).newBuilder()
        path.trim('/').split('/').forEach { b.addPathSegment(it) }
        query.forEach { (k, v) ->
            when (v) {
                null -> Unit
                is Iterable<*> -> v.filterNotNull().forEach { b.addQueryParameter(k, it.toString()) }
                else -> b.addQueryParameter(k, v.toString())
            }
        }
        return b.build()
    }

    suspend fun login(baseUrl: String, username: String, password: String): GTokens {
        val body = buildJsonObject {
            put("username", username)
            put("password", password)
        }.toString().toRequestBody(jsonType)
        val request = Request.Builder()
            .url(baseUrl.trimEnd('/').toHttpUrl().newBuilder().addPathSegments("api/v1/auth/login").build())
            .post(body)
            .build()
        val text = try {
            Http.getString(request)
        } catch (e: HttpException) {
            if (e.code == 401 || e.code == 403 || e.code == 400) throw HttpException(e.code, "Wrong username or password")
            throw e
        }
        val tokens = json.decodeFromString(GTokens.serializer(), text)
        if (tokens.accessToken.isNullOrBlank()) throw IllegalStateException("Login failed: no token returned")
        return tokens
    }

    /** Gets fresh tokens, preferring the refresh token and falling back to the stored password. */
    private suspend fun reauthenticate(server: Server, staleToken: String?): Server = authLock.withLock {
        val current = store.server(server.id) ?: server
        if (current.accessToken != null && current.accessToken != staleToken) return current

        val refreshed = current.refreshToken?.let { refresh ->
            runCatching {
                val body = buildJsonObject { put("refreshToken", refresh) }.toString().toRequestBody(jsonType)
                val req = Request.Builder().url(url(current, "api/v1/auth/refresh")).post(body).build()
                json.decodeFromString(GTokens.serializer(), Http.getString(req))
            }.getOrNull()?.takeIf { !it.accessToken.isNullOrBlank() }
        }
        val tokens = refreshed ?: login(current.url, current.username, current.password)
        val updated = current.copy(
            accessToken = tokens.accessToken,
            refreshToken = tokens.refreshToken ?: current.refreshToken,
        )
        store.upsertServer(updated)
        updated
    }

    /** Ensures [server] has a usable token and returns the up-to-date server. */
    suspend fun authorized(server: Server): Server {
        val current = store.server(server.id) ?: server
        return if (current.accessToken.isNullOrBlank()) reauthenticate(current, null) else current
    }

    private suspend fun <T> request(
        server: Server,
        build: (Server) -> Request,
        parse: (String) -> T,
    ): T = withContext(Dispatchers.IO) {
        var s = authorized(server)
        var response = Http.client.newCall(build(s).withAuth(s)).execute()
        if (response.code == 401) {
            response.close()
            s = reauthenticate(s, s.accessToken)
            response = Http.client.newCall(build(s).withAuth(s)).execute()
        }
        response.use {
            if (!it.isSuccessful) throw HttpException(it.code, "Grimmory returned HTTP ${it.code}")
            parse(it.body?.string().orEmpty())
        }
    }

    private fun Request.withAuth(server: Server): Request =
        newBuilder().header("Authorization", "Bearer ${server.accessToken}").build()

    private suspend fun <T> get(
        server: Server,
        path: String,
        serializer: KSerializer<T>,
        query: Map<String, Any?> = emptyMap(),
    ): T = request(server, { Request.Builder().url(url(it, path, query)).build() }) { json.decodeFromString(serializer, it) }

    suspend fun libraries(server: Server): List<GLibrary> =
        get(server, "api/v1/app/libraries", ListSerializer(GLibrary.serializer()))

    suspend fun shelves(server: Server): List<GShelf> =
        get(server, "api/v1/app/shelves", ListSerializer(GShelf.serializer()))

    suspend fun books(server: Server, page: Int, libraryId: Long? = null, shelfId: Long? = null, size: Int = 40): GPage<GBook> =
        get(
            server, "api/v1/app/books", GPage.serializer(GBook.serializer()),
            mapOf("page" to page, "size" to size, "libraryId" to libraryId, "shelfId" to shelfId),
        )

    suspend fun search(server: Server, query: String, page: Int, size: Int = 40): GPage<GBook> =
        get(
            server, "api/v1/app/books/search", GPage.serializer(GBook.serializer()),
            mapOf("q" to query, "page" to page, "size" to size),
        )

    /**
     * Books the user is reading, most recently read first.
     *
     * Grimmory's own continue-reading endpoint filters by the user's assigned libraries, and for admin
     * accounts (which see every library) it passes no library list, so the query matches nothing and the
     * list always comes back empty. When it does, this builds the same list from the regular book list,
     * filtered to books marked as reading, which works for every account.
     */
    suspend fun continueReading(server: Server): List<GBook> {
        val direct = get(
            server, "api/v1/app/books/continue-reading", ListSerializer(GBook.serializer()),
            mapOf("limit" to CONTINUE_READING_LIMIT),
        )
        if (direct.isNotEmpty()) return direct
        return inProgressFromBookList(server)
    }

    private suspend fun inProgressFromBookList(server: Server): List<GBook> {
        val found = LinkedHashMap<Long, GBook>()
        var page = 0
        do {
            val result = get(
                server, "api/v1/app/books", GPage.serializer(GBook.serializer()),
                mapOf("page" to page, "size" to 50, "status" to IN_PROGRESS_STATUSES),
            )
            result.content.forEach { found.putIfAbsent(it.id, it) }
            page++
        } while (result.hasNext && page < 4)
        return found.values
            .filter { (it.readStatus ?: "").uppercase() in IN_PROGRESS_STATUSES }
            .filterNot { it.primaryFileType.equals("AUDIOBOOK", ignoreCase = true) }
            .sortedByDescending { it.lastReadTime.toEpochMillis() ?: 0L }
            .take(CONTINUE_READING_LIMIT)
    }

    suspend fun recentlyAdded(server: Server): List<GBook> =
        get(server, "api/v1/app/books/recently-added", ListSerializer(GBook.serializer()), mapOf("limit" to 60))

    suspend fun detail(server: Server, bookId: Long): GBookDetail =
        get(server, "api/v1/app/books/$bookId", GBookDetail.serializer())

    suspend fun progress(server: Server, bookId: Long): GProgress =
        get(server, "api/v1/app/books/$bookId/progress", GProgress.serializer())

    /**
     * Pushes reading progress in the shape Grimmory's own web reader uses, so both stay in sync.
     * [fraction] is the whole-book progress 0..1; [chapterFraction] the progress inside [href].
     */
    suspend fun updateProgress(
        server: Server,
        bookId: Long,
        fileId: Long,
        fraction: Double,
        href: String? = null,
        chapterFraction: Double? = null,
        page: Int? = null,
        cfi: String? = null,
    ) {
        val body = buildJsonObject {
            putJsonObject("fileProgress") {
                put("bookFileId", fileId)
                put("progressPercent", (fraction * 1000).toLong() / 10.0)
                if (href != null) put("positionHref", href)
                (cfi ?: page?.toString())?.let { put("positionData", it) }
                if (chapterFraction != null) put("contentSourceProgressPercent", chapterFraction * 100)
            }
        }.toString()
        request(
            server,
            { Request.Builder().url(url(it, "api/v1/app/books/$bookId/progress")).put(body.toRequestBody(jsonType)).build() },
        ) { }
    }

    /**
     * The user's KOReader sync login (the one CrossPoint or KOReader uses with this server), or null if they
     * haven't set one up, turned sync off, or lack the permission.
     */
    suspend fun koreaderUser(server: Server): GKoreaderUser? = try {
        get(server, "api/v1/koreader-users/me", GKoreaderUser.serializer())
            .takeIf { it.syncEnabled && !it.username.isNullOrBlank() && !it.passwordMD5.isNullOrBlank() }
    } catch (e: HttpException) {
        if (e.code == 403 || e.code == 404) null else throw e
    }

    /** Builds an authenticated request for downloading a book file. */
    suspend fun downloadRequest(server: Server, bookId: Long, viaContent: Boolean): Request {
        val s = authorized(server)
        val path = if (viaContent) "api/v1/books/$bookId/content" else "api/v1/books/$bookId/download"
        return Request.Builder().url(url(s, path)).header("Authorization", "Bearer ${s.accessToken}").build()
    }

    suspend fun refreshAfterUnauthorized(server: Server): Server = reauthenticate(server, server.accessToken)

    fun cover(server: Server, bookId: Long, version: JsonElement? = null): RemoteImage {
        val s = store.server(server.id) ?: server
        val v = (version as? JsonPrimitive)?.content.orEmpty()
        val u = url(s, "api/v1/media/book/$bookId/thumbnail", mapOf("token" to s.accessToken))
        return RemoteImage(
            url = u.toString(),
            cacheKey = "grimmory:${s.id}:$bookId:$v",
            authorization = s.accessToken?.let { "Bearer $it" },
        )
    }
}
