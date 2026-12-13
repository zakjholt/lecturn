package com.zakjholt.lecturn.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color as AndroidColor
import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.util.LruCache
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.zakjholt.lecturn.Graph
import com.zakjholt.lecturn.data.BookFormat
import com.zakjholt.lecturn.data.LocalBook
import com.zakjholt.lecturn.data.ReaderSettings
import com.zakjholt.lecturn.data.ReaderTheme
import com.zakjholt.lecturn.library.NaturalOrder
import com.zakjholt.lecturn.library.isImage
import com.zakjholt.lecturn.ui.theme.LecturnTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import java.io.File
import java.util.zip.ZipFile

/** Random access to rendered pages of a fixed-layout book. */
interface PageSource : Closeable {
    val count: Int
    suspend fun render(index: Int, targetWidth: Int): Bitmap?
}

class PdfPageSource(file: File) : PageSource {
    private val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer = PdfRenderer(pfd)
    private val lock = Mutex()
    override val count: Int = renderer.pageCount

    override suspend fun render(index: Int, targetWidth: Int): Bitmap? = lock.withLock {
        withContext(Dispatchers.IO) {
            renderer.openPage(index).use { page ->
                val width = targetWidth.coerceIn(400, 2400)
                val height = (page.height * width.toFloat() / page.width).toInt().coerceAtLeast(1)
                Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                    it.eraseColor(AndroidColor.WHITE)
                    page.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                }
            }
        }
    }

    override fun close() {
        runCatching { renderer.close() }
        runCatching { pfd.close() }
    }
}

class CbzPageSource(file: File) : PageSource {
    private val zip = ZipFile(file)
    private val entries = zip.entries().asSequence()
        .filter { !it.isDirectory && isImage(it.name) }
        .sortedWith(compareBy(NaturalOrder) { it.name })
        .toList()
    private val lock = Mutex()
    override val count: Int = entries.size

    override suspend fun render(index: Int, targetWidth: Int): Bitmap? = lock.withLock {
        withContext(Dispatchers.IO) {
            val bytes = zip.getInputStream(entries[index]).use { it.readBytes() }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= targetWidth) sample *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        }
    }

    override fun close() {
        runCatching { zip.close() }
    }
}

class PageReaderActivity : ComponentActivity() {
    private lateinit var book: LocalBook
    private val ui = ReaderUiState()
    private var source: PageSource? = null
    private val cache = object : LruCache<Int, Bitmap>(96 * 1024 * 1024) {
        override fun sizeOf(key: Int, value: Bitmap): Int = value.byteCount
    }
    private var currentPage = 0
    private var lastPushAt = 0L
    private val pageCommands = MutableSharedFlow<Int>(extraBufferCapacity = 4)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val loaded = Graph.store.book(intent.getStringExtra(EXTRA_BOOK_ID))
        if (loaded == null) {
            finish()
            return
        }
        book = loaded
        ui.title = book.title
        ui.settings = Graph.readerSettings.load()
        WindowCompat.setDecorFitsSystemWindows(window, false)
        applyWindowSettings(ui.settings)
        setChromeVisible(false)

        var initialPage by mutableStateOf<Int?>(null)
        setContent {
            LecturnTheme(dark = ui.settings.theme == ReaderTheme.NIGHT) {
                Box(Modifier.fillMaxSize().background(ui.settings.theme.background())) {
                    val src = source
                    val start = initialPage
                    if (src != null && start != null) {
                        val pager = rememberPagerState(initialPage = start) { src.count }
                        PagerReader(src, pager)
                    }
                    ReaderChrome(
                        state = ui,
                        onBack = { finish() },
                        onSeek = { f -> pageCommands.tryEmit(((src?.count ?: 1) - 1).times(f).toInt()) },
                        onTocSelected = {},
                        onSettingsChanged = ::applySettings,
                        isReflowable = false,
                    )
                }
            }
        }

        lifecycleScope.launch {
            val opened = runCatching {
                withContext(Dispatchers.IO) {
                    val file = File(book.filePath)
                    if (book.format == BookFormat.PDF) PdfPageSource(file) else CbzPageSource(file)
                }
            }.getOrElse {
                ui.loading = false
                ui.error = "Couldn't open this book: ${it.message}"
                return@launch
            }
            if (opened.count == 0) {
                ui.loading = false
                ui.error = "This book has no pages"
                return@launch
            }
            var start = book.position?.toIntOrNull() ?: (book.progress * opened.count).toInt()
            val remote = withTimeoutOrNull(4_000) { ProgressSync.fetchNewer(book, if (book.position != null) book.lastReadAt else 0) }
            if (remote != null) {
                val remotePage = remote.page?.minus(1) ?: (remote.fraction * opened.count).toInt()
                if (remotePage != start) {
                    start = remotePage
                    Toast.makeText(this@PageReaderActivity, "Synced position from ${remote.source}", Toast.LENGTH_SHORT).show()
                }
            }
            source = opened
            ui.totalPositions = opened.count
            initialPage = start.coerceIn(0, opened.count - 1)
            onPage(initialPage!!)
            ui.loading = false
        }
    }

    @Composable
    private fun PagerReader(src: PageSource, pager: PagerState) {
        val scope = rememberCoroutineScope()
        val zoomed = remember { mutableStateMapOf<Int, Boolean>() }
        LaunchedEffect(pager) { snapshotFlow { pager.currentPage }.collect { onPage(it) } }
        LaunchedEffect(pager) { pageCommands.collect { pager.scrollToPage(it.coerceIn(0, src.count - 1)) } }
        val widthPx = with(LocalDensity.current) { LocalConfiguration.current.screenWidthDp * density }.toInt()

        HorizontalPager(
            state = pager,
            beyondViewportPageCount = 1,
            userScrollEnabled = zoomed[pager.currentPage] != true,
            modifier = Modifier.fillMaxSize(),
        ) { index ->
            ZoomablePage(
                src = src,
                index = index,
                targetWidth = (widthPx * 1.5f).toInt(),
                onZoomChanged = { zoomed[index] = it },
                onTap = { x ->
                    when {
                        x < 0.3f -> scope.launch { if (pager.currentPage > 0) pager.animateScrollToPage(pager.currentPage - 1) }
                        x > 0.7f -> scope.launch { if (pager.currentPage < src.count - 1) pager.animateScrollToPage(pager.currentPage + 1) }
                        else -> setChromeVisible(!ui.chromeVisible)
                    }
                },
            )
        }
    }

    @Composable
    private fun ZoomablePage(
        src: PageSource,
        index: Int,
        targetWidth: Int,
        onZoomChanged: (Boolean) -> Unit,
        onTap: (Float) -> Unit,
    ) {
        val bitmap by produceState<Bitmap?>(cache.get(index), index) {
            if (value == null) {
                value = runCatching { src.render(index, targetWidth) }.getOrNull()?.also { cache.put(index, it) }
            }
        }
        var scale by remember { mutableFloatStateOf(1f) }
        var offset by remember { mutableStateOf(Offset.Zero) }

        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { onTap(it.x / size.width) },
                        onDoubleTap = { tap ->
                            if (scale > 1f) {
                                scale = 1f
                                offset = Offset.Zero
                            } else {
                                scale = 2.5f
                                val center = Offset(size.width / 2f, size.height / 2f)
                                offset = (center - tap) * 1.5f
                            }
                            onZoomChanged(scale > 1f)
                        },
                    )
                }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        do {
                            val event = awaitPointerEvent()
                            if (event.changes.size > 1 || scale > 1.01f) {
                                scale = (scale * event.calculateZoom()).coerceIn(1f, 5f)
                                val maxX = size.width * (scale - 1f) / 2f
                                val maxY = size.height * (scale - 1f) / 2f
                                val pan = event.calculatePan()
                                offset = Offset(
                                    (offset.x + pan.x).coerceIn(-maxX, maxX),
                                    (offset.y + pan.y).coerceIn(-maxY, maxY),
                                )
                                if (scale <= 1.01f) {
                                    scale = 1f
                                    offset = Offset.Zero
                                }
                                onZoomChanged(scale > 1f)
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                        } while (event.changes.any { it.pressed })
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            val bmp = bitmap
            if (bmp == null) {
                CircularProgressIndicator()
            } else {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "Page ${index + 1}",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = offset.x
                            translationY = offset.y
                        },
                )
            }
        }
    }

    private fun onPage(page: Int) {
        val count = source?.count ?: return
        currentPage = page
        val fraction = if (count <= 1) 1.0 else (page + 1).toDouble() / count
        ui.position = page + 1
        ui.progress = fraction.toFloat()
        Graph.store.updateBook(book.id) {
            it.copy(progress = fraction, position = page.toString(), lastReadAt = System.currentTimeMillis())
        }
        val now = System.currentTimeMillis()
        if (now - lastPushAt > 20_000) {
            lastPushAt = now
            Graph.appScope.launch { ProgressSync.push(book, fraction, page = page + 1) }
        }
    }

    private fun applySettings(settings: ReaderSettings) {
        ui.settings = settings
        Graph.readerSettings.save(settings)
        applyWindowSettings(settings)
    }

    private fun applyWindowSettings(settings: ReaderSettings) {
        if (settings.keepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = settings.theme != ReaderTheme.NIGHT
            isAppearanceLightNavigationBars = settings.theme != ReaderTheme.NIGHT
        }
    }

    private fun setChromeVisible(visible: Boolean) {
        ui.chromeVisible = visible
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (visible) show(WindowInsetsCompat.Type.systemBars()) else hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (source != null && ui.settings.volumeKeysTurnPages && !ui.chromeVisible) {
            when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_DOWN -> { pageCommands.tryEmit(currentPage + 1); return true }
                KeyEvent.KEYCODE_VOLUME_UP -> { pageCommands.tryEmit(currentPage - 1); return true }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onStop() {
        super.onStop()
        val count = source?.count ?: return
        if (book.grimmoryBookId != null) {
            val page = currentPage
            Graph.appScope.launch {
                withContext(NonCancellable) {
                    ProgressSync.push(book, if (count <= 1) 1.0 else (page + 1).toDouble() / count, page = page + 1)
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        source?.close()
    }
}
