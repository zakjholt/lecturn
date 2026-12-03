package com.zakjholt.lecturn.reader

import android.content.Context
import android.content.Intent
import com.zakjholt.lecturn.Graph
import com.zakjholt.lecturn.data.BookFormat
import com.zakjholt.lecturn.data.LocalBook
import com.zakjholt.lecturn.data.Server
import com.zakjholt.lecturn.grimmory.toEpochMillis

const val EXTRA_BOOK_ID = "book_id"

fun openBook(context: Context, book: LocalBook) {
    val target = when (book.format) {
        BookFormat.EPUB -> EpubReaderActivity::class.java
        BookFormat.PDF, BookFormat.CBZ -> PageReaderActivity::class.java
    }
    context.startActivity(Intent(context, target).putExtra(EXTRA_BOOK_ID, book.id))
}

/** Progress stored on the Grimmory server, if it is newer than what this device has. */
data class RemoteProgress(val fraction: Double, val page: Int?, val href: String?, val cfi: String? = null)

object ProgressSync {
    private fun serverFor(book: LocalBook): Server? =
        if (book.grimmoryBookId == null) null else Graph.store.server(book.serverId)

    /**
     * Fetches server progress. With [localUpdatedAt] of 0 (this device has never read the book) it is
     * always returned; otherwise only when it was saved after this device last read.
     */
    suspend fun fetchNewer(book: LocalBook, localUpdatedAt: Long): RemoteProgress? {
        val server = serverFor(book) ?: return null
        val bookId = book.grimmoryBookId ?: return null
        val progress = runCatching { Graph.grimmory.progress(server, bookId) }.getOrNull() ?: return null
        val lastRead = progress.lastReadTime.toEpochMillis()
        fun isNewer(updated: Long?) = localUpdatedAt == 0L || (updated ?: lastRead ?: 0L) > localUpdatedAt + 5_000

        // Exact positions first: a CFI for EPUB, a page for PDF and comics. Percentages are 0..100.
        when (book.format) {
            BookFormat.EPUB -> progress.epubProgress?.let { p ->
                val pct = p.percentage
                if (pct != null && isNewer(p.updatedAt.toEpochMillis())) {
                    return RemoteProgress(pct / 100.0, null, p.href, p.cfi?.takeIf { it.startsWith("epubcfi(") })
                }
            }
            BookFormat.PDF, BookFormat.CBZ -> {
                val p = if (book.format == BookFormat.PDF) progress.pdfProgress else progress.cbxProgress
                if (p != null && (p.page != null || p.percentage != null) && isNewer(p.updatedAt.toEpochMillis())) {
                    return RemoteProgress((p.percentage ?: 0f) / 100.0, p.page, null)
                }
            }
        }

        // Otherwise the overall percentage, e.g. progress that came from KOReader or a Kobo.
        val koreader = progress.koreaderProgress
        val fraction = progress.readProgress?.let { it / 100.0 }
            ?: koreader?.percentage?.toDouble()
            ?: return null
        if (fraction <= 0.0) return null
        val updated = lastRead ?: koreader?.lastSyncTime.toEpochMillis()
        return if (isNewer(updated)) RemoteProgress(fraction.coerceIn(0.0, 1.0), null, null) else null
    }

    suspend fun push(
        book: LocalBook,
        fraction: Double,
        href: String? = null,
        chapterFraction: Double? = null,
        page: Int? = null,
        cfi: String? = null,
    ) {
        val server = serverFor(book) ?: return
        val bookId = book.grimmoryBookId ?: return
        val fileId = book.grimmoryFileId ?: return
        runCatching {
            Graph.grimmory.updateProgress(server, bookId, fileId, fraction, href, chapterFraction, page, cfi)
        }
    }
}
