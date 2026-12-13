package com.zakjholt.lecturn.reader

import android.content.Context
import com.zakjholt.lecturn.Graph
import com.zakjholt.lecturn.data.BookFormat
import com.zakjholt.lecturn.data.LocalBook
import com.zakjholt.lecturn.data.Server
import com.zakjholt.lecturn.data.ServerType
import com.zakjholt.lecturn.grimmory.GProgress
import com.zakjholt.lecturn.grimmory.toEpochMillis
import com.zakjholt.lecturn.net.HttpException
import com.zakjholt.lecturn.sync.KoAccount
import com.zakjholt.lecturn.sync.KoDocument
import com.zakjholt.lecturn.sync.KoProgress
import com.zakjholt.lecturn.sync.KoSyncClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.abs

/**
 * Progress stored on a server, if it is newer than what this device has. For EPUB, [xpointer] (from a KOReader
 * or CrossPoint device) or [cfi] (from Grimmory's web reader or another Lecturn) pins the exact spot; otherwise
 * [fraction] is all there is. [source] names where it came from, for the "Synced" message.
 */
data class RemoteProgress(
    val fraction: Double,
    val page: Int?,
    val href: String?,
    val cfi: String? = null,
    val xpointer: String? = null,
    val source: String = "Grimmory",
)

/**
 * Syncs reading progress with Grimmory, in two ways:
 *
 * - Grimmory's app API, which its web reader also uses (CFI positions).
 * - Grimmory's KOReader sync endpoint (`/api/koreader`), which KOReader and CrossPoint e-readers use (XPointer
 *   positions). Lecturn logs in with the KOReader account the user set up in Grimmory, so nothing extra needs
 *   configuring. Talking to it directly matters: Grimmory's own XPointer↔CFI conversion can't read CrossPoint's
 *   XPointers and loses the position inside a chapter the other way round.
 */
object ProgressSync {
    /** Grimmory's device id for progress it writes into the KOReader record itself (web reader, Kobo). */
    private const val GRIMMORY_DEVICE = "Grimmory"
    private const val DEVICE_NAME = "Lecturn"
    private const val ACCOUNT_TTL = 15 * 60_000L

    private val ko = KoSyncClient()
    private val pushLock = Mutex()
    private val accounts = mutableMapOf<String, Pair<Long, KoAccount?>>()
    private val hashes = mutableMapOf<String, Triple<Long, Long, String>>()

    /** A random id for this install, so our own KOReader records can be told apart from other devices'. */
    val deviceId: String by lazy {
        val prefs = Graph.app.getSharedPreferences("sync", Context.MODE_PRIVATE)
        prefs.getString("device_id", null) ?: UUID.randomUUID().toString().replace("-", "").uppercase().also {
            prefs.edit().putString("device_id", it).apply()
        }
    }

    private fun grimmoryServer(book: LocalBook): Server? =
        if (book.grimmoryBookId == null) null else Graph.store.server(book.serverId)

    // ---- KOReader sync account and document ids ----

    private suspend fun koAccount(server: Server): KoAccount? {
        val now = System.currentTimeMillis()
        synchronized(accounts) { accounts[server.id]?.takeIf { now - it.first < ACCOUNT_TTL }?.let { return it.second } }
        val account = try {
            Graph.grimmory.koreaderUser(server)?.let {
                KoAccount("${server.url.trimEnd('/')}/api/koreader", it.username!!, it.passwordMD5!!)
            }
        } catch (e: Exception) {
            // Offline or a server error: try again next time rather than remembering "no account".
            return synchronized(accounts) { accounts[server.id]?.second }
        }
        synchronized(accounts) { accounts[server.id] = now to account }
        return account
    }

    /**
     * The KOReader sync account for [book]: its own Grimmory server's, or for a book imported from elsewhere, the
     * first Grimmory server with one (the server finds the book by its file's hash).
     */
    private suspend fun koAccount(book: LocalBook): KoAccount? {
        if (book.format != BookFormat.EPUB) return null
        val own = Graph.store.server(book.serverId)?.takeIf { it.type == ServerType.GRIMMORY }
        val candidates = own?.let { listOf(it) }
            ?: Graph.store.servers.value.filter { it.type == ServerType.GRIMMORY }
        for (server in candidates) koAccount(server)?.let { return it }
        return null
    }

    private suspend fun documentId(book: LocalBook): String? = withContext(Dispatchers.IO) {
        val file = File(book.filePath)
        if (!file.exists()) return@withContext null
        synchronized(hashes) {
            hashes[book.filePath]?.takeIf { it.first == file.length() && it.second == file.lastModified() }
                ?.let { return@withContext it.third }
        }
        val hash = runCatching { KoDocument.partialMd5(file) }.getOrNull() ?: return@withContext null
        synchronized(hashes) { hashes[book.filePath] = Triple(file.length(), file.lastModified(), hash) }
        hash
    }

    private suspend fun koProgress(book: LocalBook): KoProgress? {
        val account = koAccount(book) ?: return null
        val document = documentId(book) ?: return null
        return try {
            ko.progress(account, document)
        } catch (e: HttpException) {
            if (e.code == 401 || e.code == 403) synchronized(accounts) { accounts.clear() }
            null
        } catch (e: Exception) {
            null
        }
    }

    // ---- Pull ----

    /**
     * Fetches server progress. With [localUpdatedAt] of 0 (this device has never read the book) it is
     * always returned; otherwise only when it was saved after this device last read.
     */
    suspend fun fetchNewer(book: LocalBook, localUpdatedAt: Long): RemoteProgress? = coroutineScope {
        val grimmoryAsync = async {
            val server = grimmoryServer(book) ?: return@async null
            runCatching { Graph.grimmory.progress(server, book.grimmoryBookId!!) }.getOrNull()
        }
        val koAsync = async { koProgress(book) }
        val grimmory = grimmoryAsync.await()
        val koreader = koAsync.await()
        fun isNewer(updated: Long?) = localUpdatedAt == 0L || (updated ?: 0L) > localUpdatedAt + 5_000

        // A KOReader or CrossPoint device's own record, with its exact XPointer, when it was written last.
        val lastRead = grimmory?.lastReadTime.toEpochMillis()
        koreader?.takeIf { it.isFromOtherDevice() }?.let { k ->
            val updated = k.timestamp?.let { it * 1000 }
            val fraction = k.percentage?.toDouble()?.coerceIn(0.0, 1.0)
            if (updated != null && (lastRead == null || updated >= lastRead - 5_000) && isNewer(updated)) {
                if (fraction != null || !k.progress.isNullOrBlank()) {
                    return@coroutineScope RemoteProgress(
                        fraction = fraction ?: 0.0,
                        page = null,
                        href = null,
                        xpointer = k.progress?.takeIf { it.startsWith("/body/DocFragment[") },
                        source = k.device?.takeIf { it.isNotBlank() } ?: "KOReader sync",
                    )
                }
            }
        }

        grimmory?.let { fromGrimmory(book, it, ::isNewer) }
    }

    private fun KoProgress.isFromOtherDevice() =
        deviceId != this@ProgressSync.deviceId && deviceId != GRIMMORY_DEVICE

    private fun fromGrimmory(book: LocalBook, progress: GProgress, isNewer: (Long?) -> Boolean): RemoteProgress? {
        val lastRead = progress.lastReadTime.toEpochMillis()

        // Did a KOReader device write last? Then Grimmory's CFI is only right if it could convert the device's
        // position, which shows as matching percentages.
        val koreader = progress.koreaderProgress
        val koreaderTime = koreader?.lastSyncTime.toEpochMillis()
        val koreaderWroteLast = koreader?.percentage != null && koreaderTime != null &&
            koreader.deviceId != null && koreader.deviceId != deviceId && koreader.deviceId != GRIMMORY_DEVICE &&
            (lastRead == null || koreaderTime >= lastRead - 2_000)

        // Exact positions first: a CFI for EPUB, a page for PDF and comics. Percentages are 0..100.
        when (book.format) {
            BookFormat.EPUB -> progress.epubProgress?.let { p ->
                val pct = p.percentage
                val stale = koreaderWroteLast && pct != null && abs(pct - koreader!!.percentage!! * 100) > 1f
                if (pct != null && !stale && isNewer(p.updatedAt.toEpochMillis() ?: lastRead)) {
                    return RemoteProgress(pct / 100.0, null, p.href, p.cfi?.takeIf { it.startsWith("epubcfi(") })
                }
            }
            BookFormat.PDF, BookFormat.CBZ -> {
                val p = if (book.format == BookFormat.PDF) progress.pdfProgress else progress.cbxProgress
                if (p != null && (p.page != null || p.percentage != null) && isNewer(p.updatedAt.toEpochMillis() ?: lastRead)) {
                    return RemoteProgress((p.percentage ?: 0f) / 100.0, p.page, null)
                }
            }
        }

        // Otherwise the overall percentage, e.g. progress that came from KOReader or a Kobo. Grimmory reports the
        // KOReader percentage (0..1) as readProgress when there is one, and a percentage (0..100) otherwise.
        val fraction = koreader?.percentage?.toDouble()
            ?: progress.readProgress?.let { it / 100.0 }
            ?: return null
        if (fraction <= 0.0) return null
        val updated = if (koreaderWroteLast) koreaderTime else lastRead ?: koreaderTime
        return if (isNewer(updated)) {
            RemoteProgress(
                fraction.coerceIn(0.0, 1.0), null, null,
                source = if (koreaderWroteLast) koreader?.device?.takeIf { it.isNotBlank() } ?: "KOReader sync" else "Grimmory",
            )
        } else null
    }

    // ---- Push ----

    /**
     * Saves progress to Grimmory's app API and, for EPUB, to its KOReader sync endpoint. Pushes run one at a time
     * and in that order: Grimmory copies app progress into the KOReader record in a form CrossPoint can't place
     * precisely, so ours must land after it.
     */
    suspend fun push(
        book: LocalBook,
        fraction: Double,
        href: String? = null,
        chapterFraction: Double? = null,
        page: Int? = null,
        cfi: String? = null,
        xpointer: String? = null,
    ) {
        pushLock.withLock { pushLocked(book, fraction, href, chapterFraction, page, cfi, xpointer) }
    }

    private suspend fun pushLocked(
        book: LocalBook,
        fraction: Double,
        href: String?,
        chapterFraction: Double?,
        page: Int?,
        cfi: String?,
        xpointer: String?,
    ) {
        val server = grimmoryServer(book)
        val bookId = book.grimmoryBookId
        val fileId = book.grimmoryFileId
        if (server != null && bookId != null && fileId != null) {
            runCatching {
                Graph.grimmory.updateProgress(server, bookId, fileId, fraction, href, chapterFraction, page, cfi)
            }
        }
        if (xpointer != null) {
            val account = koAccount(book) ?: return
            val document = documentId(book) ?: return
            runCatching { ko.push(account, document, xpointer, fraction, DEVICE_NAME, deviceId) }
        }
    }
}
