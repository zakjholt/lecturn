package com.zakjholt.lecturn.reader

import android.content.Context
import android.content.Intent
import com.zakjholt.lecturn.data.BookFormat
import com.zakjholt.lecturn.data.LocalBook

const val EXTRA_BOOK_ID = "book_id"

fun openBook(context: Context, book: LocalBook) {
    val target = when (book.format) {
        BookFormat.EPUB -> EpubReaderActivity::class.java
        BookFormat.PDF, BookFormat.CBZ -> PageReaderActivity::class.java
    }
    context.startActivity(Intent(context, target).putExtra(EXTRA_BOOK_ID, book.id))
}
