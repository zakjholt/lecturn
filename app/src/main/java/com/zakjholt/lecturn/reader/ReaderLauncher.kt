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

    /** Fetches server progress; returns it only when it was saved after this device last read. */
    suspend fun fetchNewer(book: LocalBook, localUpdatedAt: Long): RemoteProgress? {
        val server = serverFor(book) ?: return null
        val bookId = book.grimmoryBookId ?: return null
        val progress = runCatching { Graph.grimmory.progress(server, bookId) }.getOrNull() ?: return null
        return when (book.format) {
            BookFormat.EPUB -> progress.epubProgress?.let { p ->
                val pct = p.percentage ?: return null
                val updated = p.updatedAt.toEpochMillis() ?: progress.lastReadTime.toEpochMillis() ?: 0
                if (updated <= localUpdatedAt + 5_000) return null
                RemoteProgress(pct / 100.0, null, p.href, p.cfi?.takeIf { it.startsWith("epubcfi(") })
            }
            BookFormat.PDF, BookFormat.CBZ -> (if (book.format == BookFormat.PDF) progress.pdfProgress else progress.cbxProgress)?.let { p ->
                val updated = p.updatedAt.toEpochMillis() ?: progress.lastReadTime.toEpochMillis() ?: 0
                if (updated <= localUpdatedAt + 5_000) return null
                RemoteProgress((p.percentage ?: 0f) / 100.0, p.page, null)
            }
        }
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
