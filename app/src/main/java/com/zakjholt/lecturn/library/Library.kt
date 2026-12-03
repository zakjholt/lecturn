package com.zakjholt.lecturn.library

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.zakjholt.lecturn.data.BookFormat
import com.zakjholt.lecturn.data.LocalBook
import com.zakjholt.lecturn.data.Server
import com.zakjholt.lecturn.data.Store
import com.zakjholt.lecturn.grimmory.GBook
import com.zakjholt.lecturn.grimmory.GrimmoryClient
import com.zakjholt.lecturn.net.Http
import com.zakjholt.lecturn.net.HttpException
import com.zakjholt.lecturn.net.authFor
import com.zakjholt.lecturn.opds.OpdsAcquisition
import com.zakjholt.lecturn.opds.OpdsEntry
import com.zakjholt.lecturn.reader.ReadiumEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.readium.r2.shared.publication.services.cover
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.zip.ZipFile

class UnsupportedFormatException(message: String) : IOException(message)

/** Downloads, imports and catalogs books on the device. */
class Library(
    private val context: Context,
    private val store: Store,
    private val grimmory: GrimmoryClient,
    private val readium: ReadiumEngine,
) {
    private val _downloads = MutableStateFlow<Map<String, Float>>(emptyMap())

    /** In-flight downloads keyed by source key, with progress 0..1 (or -1 when unknown). */
    val downloads: StateFlow<Map<String, Float>> = _downloads.asStateFlow()

    private fun reportProgress(key: String, value: Float?) {
        _downloads.update { if (value == null) it - key else it + (key to value) }
    }

    companion object {
        fun opdsKey(server: Server, entry: OpdsEntry, acq: OpdsAcquisition) =
            "opds:${server.id}:${entry.id}:${acq.format ?: acq.type}"

        fun grimmoryKey(server: Server, bookId: Long) = "grimmory:${server.id}:$bookId"
    }

    suspend fun downloadOpds(server: Server, entry: OpdsEntry, acq: OpdsAcquisition): LocalBook {
        val key = opdsKey(server, entry, acq)
        store.bookBySource(key)?.let { return it }
        val id = UUID.randomUUID().toString()
        val tmp = File(store.booksDir, "$id.download")
        try {
            reportProgress(key, 0f)
            val request = Request.Builder().url(acq.url).authFor(server).build()
            val result = Http.download(request, tmp) { reportProgress(key, it) }
            val format = acq.format
                ?: BookFormat.fromName(result.fileName)
                ?: BookFormat.fromName(result.contentType)
                ?: sniffFormat(tmp)
                ?: throw UnsupportedFormatException("This file type isn't supported yet")
            val file = File(store.booksDir, "$id.${format.extension}")
            tmp.renameTo(file)
            val cover = entry.coverUrl?.let { downloadCover(id, Request.Builder().url(it).authFor(server).build()) }
                ?: extractCover(id, file, format)
            val book = LocalBook(
                id = id,
                title = entry.title,
                author = entry.authors.joinToString(", "),
                filePath = file.absolutePath,
                format = format,
                coverPath = cover?.absolutePath,
                sourceKey = key,
                serverId = server.id,
            )
            store.upsertBook(book)
            return book
        } finally {
            tmp.delete()
            reportProgress(key, null)
        }
    }

    suspend fun downloadGrimmory(server: Server, gbook: GBook): LocalBook {
        val key = grimmoryKey(server, gbook.id)
        store.bookBySource(key)?.let { return it }
        val hinted = BookFormat.fromName(gbook.primaryFileName) ?: BookFormat.fromName(gbook.primaryFileType)
        if (hinted == null && gbook.primaryFileType != null) {
            throw UnsupportedFormatException("${gbook.primaryFileType} books aren't supported yet")
        }
        val id = UUID.randomUUID().toString()
        val tmp = File(store.booksDir, "$id.download")
        try {
            reportProgress(key, 0f)
            val result = try {
                Http.download(grimmory.downloadRequest(server, gbook.id, viaContent = false), tmp) { reportProgress(key, it) }
            } catch (e: HttpException) {
                when (e.code) {
                    // No download permission: the reader endpoint serves the same file.
                    403 -> Http.download(grimmory.downloadRequest(server, gbook.id, viaContent = true), tmp) { reportProgress(key, it) }
                    401 -> {
                        grimmory.refreshAfterUnauthorized(server)
                        Http.download(grimmory.downloadRequest(server, gbook.id, viaContent = false), tmp) { reportProgress(key, it) }
                    }
                    else -> throw e
                }
            }
            val format = hinted
                ?: BookFormat.fromName(result.fileName)
                ?: sniffFormat(tmp)
                ?: throw UnsupportedFormatException("This file type isn't supported yet")
            val file = File(store.booksDir, "$id.${format.extension}")
            tmp.renameTo(file)
            val image = grimmory.cover(server, gbook.id, gbook.coverUpdatedOn)
            val coverRequest = Request.Builder().url(image.url).apply {
                image.authorization?.let { header("Authorization", it) }
            }.build()
            val cover = downloadCover(id, coverRequest) ?: extractCover(id, file, format)
            val book = LocalBook(
                id = id,
                title = gbook.displayTitle,
                author = gbook.authorLine,
                filePath = file.absolutePath,
                format = format,
                coverPath = cover?.absolutePath,
                sourceKey = key,
                serverId = server.id,
                grimmoryBookId = gbook.id,
                grimmoryFileId = gbook.primaryFileId,
                progress = gbook.readProgress?.let { if (it > 1f) it / 100.0 else it.toDouble() } ?: 0.0,
            )
            store.upsertBook(book)
            return book
        } finally {
            tmp.delete()
            reportProgress(key, null)
        }
    }

    suspend fun import(uri: Uri): LocalBook = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
        val id = UUID.randomUUID().toString()
        val tmp = File(store.booksDir, "$id.import")
        resolver.openInputStream(uri)?.use { input -> tmp.outputStream().use { input.copyTo(it) } }
            ?: throw IOException("Couldn't read the file")
        val format = BookFormat.fromName(name) ?: BookFormat.fromName(resolver.getType(uri)) ?: sniffFormat(tmp)
        if (format == null) {
            tmp.delete()
            throw UnsupportedFormatException("Only EPUB, PDF and CBZ files are supported")
        }
        val file = File(store.booksDir, "$id.${format.extension}")
        tmp.renameTo(file)

        var title = name?.substringBeforeLast('.') ?: "Untitled"
        var author = ""
        if (format == BookFormat.EPUB) {
            runCatching {
                val pub = readium.open(file)
                try {
                    pub.metadata.title?.takeIf { it.isNotBlank() }?.let { title = it }
                    author = pub.metadata.authors.joinToString(", ") { it.name }
                } finally {
                    pub.close()
                }
            }
        }
        val book = LocalBook(
            id = id,
            title = title,
            author = author,
            filePath = file.absolutePath,
            format = format,
            coverPath = extractCover(id, file, format)?.absolutePath,
            sourceKey = "file:$name:${file.length()}",
        )
        store.upsertBook(book)
        book
    }

    private fun sniffFormat(file: File): BookFormat? = runCatching {
        val header = ByteArray(8)
        file.inputStream().use { it.read(header) }
        when {
            header[0] == '%'.code.toByte() && header[1] == 'P'.code.toByte() -> BookFormat.PDF
            header[0] == 'P'.code.toByte() && header[1] == 'K'.code.toByte() -> ZipFile(file).use { zip ->
                if (zip.getEntry("META-INF/container.xml") != null) BookFormat.EPUB
                else if (zip.entries().asSequence().any { isImage(it.name) }) BookFormat.CBZ
                else null
            }
            else -> null
        }
    }.getOrNull()

    private suspend fun downloadCover(id: String, request: Request): File? = runCatching {
        val file = File(store.coversDir, "$id.jpg")
        Http.download(request, file) {}
        // Make sure it's actually an image.
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        if (opts.outWidth <= 0) {
            file.delete(); null
        } else file
    }.getOrNull()

    private suspend fun extractCover(id: String, file: File, format: BookFormat): File? = runCatching {
        val bitmap: Bitmap? = when (format) {
            BookFormat.EPUB -> {
                val pub = readium.open(file)
                try { pub.cover() } finally { pub.close() }
            }
            BookFormat.PDF -> withContext(Dispatchers.IO) { renderPdfCover(file) }
            BookFormat.CBZ -> withContext(Dispatchers.IO) { cbzCover(file) }
        }
        bitmap?.let { saveCover(id, it) }
    }.getOrNull()

    private fun saveCover(id: String, bitmap: Bitmap): File {
        val scaled = if (bitmap.width > 600) {
            Bitmap.createScaledBitmap(bitmap, 600, (bitmap.height * 600f / bitmap.width).toInt(), true)
        } else bitmap
        val out = File(store.coversDir, "$id.jpg")
        out.outputStream().use { scaled.compress(Bitmap.CompressFormat.JPEG, 88, it) }
        return out
    }

    private fun renderPdfCover(file: File): Bitmap? {
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                if (renderer.pageCount == 0) return null
                renderer.openPage(0).use { page ->
                    val width = 600
                    val height = (page.height * width.toFloat() / page.width).toInt().coerceAtLeast(1)
                    val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bmp
                }
            }
        }
    }

    private fun cbzCover(file: File): Bitmap? {
        return ZipFile(file).use { zip ->
        val first = zip.entries().asSequence().filter { !it.isDirectory && isImage(it.name) }
            .sortedWith(compareBy(NaturalOrder) { it.name }).firstOrNull() ?: return null
        val bytes = zip.getInputStream(first).use { it.readBytes() }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= 600) sample *= 2
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        }
    }
}

fun isImage(name: String): Boolean {
    val n = name.lowercase()
    if (n.startsWith("__macosx") || n.substringAfterLast('/').startsWith(".")) return false
    return n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png") || n.endsWith(".webp") || n.endsWith(".gif")
}

/** Sorts "page2" before "page10". */
object NaturalOrder : Comparator<String> {
    private val chunk = Regex("(\\d+|\\D+)")
    override fun compare(a: String, b: String): Int {
        val ca = chunk.findAll(a.lowercase()).map { it.value }.toList()
        val cb = chunk.findAll(b.lowercase()).map { it.value }.toList()
        for (i in 0 until minOf(ca.size, cb.size)) {
            val x = ca[i]
            val y = cb[i]
            val nx = x.toBigIntegerOrNull()
            val ny = y.toBigIntegerOrNull()
            val c = if (nx != null && ny != null) nx.compareTo(ny) else x.compareTo(y)
            if (c != 0) return c
        }
        return ca.size - cb.size
    }
}
