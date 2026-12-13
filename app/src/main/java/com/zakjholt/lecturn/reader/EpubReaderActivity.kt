package com.zakjholt.lecturn.reader

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.fragment.app.FragmentContainerView
import androidx.lifecycle.lifecycleScope
import com.zakjholt.lecturn.Graph
import com.zakjholt.lecturn.R
import com.zakjholt.lecturn.data.LocalBook
import com.zakjholt.lecturn.data.ReaderFont
import com.zakjholt.lecturn.data.ReaderSettings
import com.zakjholt.lecturn.data.ReaderTheme
import com.zakjholt.lecturn.ui.theme.LecturnTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.readium.r2.navigator.epub.EpubNavigatorFactory
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.navigator.epub.EpubPreferences
import org.readium.r2.navigator.epub.css.FontStyle
import org.readium.r2.navigator.input.InputListener
import org.readium.r2.navigator.input.TapEvent
import org.readium.r2.navigator.preferences.FontFamily
import org.readium.r2.navigator.preferences.TextAlign
import org.readium.r2.navigator.preferences.Theme
import org.readium.r2.navigator.util.DirectionalNavigationAdapter
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.services.locateProgression
import org.readium.r2.shared.publication.services.positions
import org.readium.r2.shared.util.AbsoluteUrl
import java.io.File
import kotlin.math.roundToInt

class EpubReaderActivity : AppCompatActivity() {

    private lateinit var book: LocalBook
    private val ui = ReaderUiState()
    private var publication: Publication? = null
    private var navigator: EpubNavigatorFragment? = null
    private lateinit var root: FrameLayout
    private var lastPushAt = 0L
    private var pushJob: Job? = null
    private var lastLocator: Locator? = null
    private var positions: EpubPositions? = null
    /** Sync positions of the page on screen, worked out once it settles; null while not yet known. */
    private var lastAnchor: Anchor? = null
    private var anchorJob: Job? = null
    private var started = false
    private var lastPositionByHref: Map<String, Int> = emptyMap()

    override fun onCreate(savedInstanceState: Bundle?) {
        // Never let the FragmentManager restore the navigator: it needs a publication we open ourselves.
        super.onCreate(null)
        val loaded = Graph.store.book(intent.getStringExtra(EXTRA_BOOK_ID))
        if (loaded == null) {
            finish()
            return
        }
        book = loaded
        ui.title = book.title
        ui.settings = Graph.readerSettings.load()
        ui.progress = book.progress.toFloat()

        WindowCompat.setDecorFitsSystemWindows(window, false)
        root = FrameLayout(this)
        val container = FragmentContainerView(this).apply { id = R.id.reader_container }
        val chrome = ComposeView(this).apply {
            setContent {
                LecturnTheme(dark = ui.settings.theme == ReaderTheme.NIGHT) {
                    ReaderChrome(
                        state = ui,
                        onBack = { finish() },
                        onSeek = ::seek,
                        onTocSelected = { item -> navigator?.go(item.key as Link, animated = false) },
                        onSettingsChanged = ::applySettings,
                        isReflowable = true,
                    )
                }
            }
        }
        root.addView(container, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(chrome, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        setContentView(root)
        applyWindowSettings(ui.settings)
        setChromeVisible(false)

        lifecycleScope.launch { open() }
    }

    private suspend fun open() {
        val pub = try {
            Graph.readium.open(File(book.filePath))
        } catch (e: Exception) {
            ui.loading = false
            ui.error = e.message ?: "Couldn't open this book"
            return
        }
        publication = pub
        ui.toc = flattenToc(pub.tableOfContents)
        val mapper = EpubPositions(File(book.filePath))
        positions = mapper

        var initial: Locator? = book.position?.let { json ->
            runCatching { Locator.fromJSON(JSONObject(json)) }.getOrNull()
        }

        // Pick up where another device (an e-reader, Grimmory's web reader) left off.
        val remote = withTimeoutOrNull(5_000) { ProgressSync.fetchNewer(book, book.lastReadAt.takeIf { initial != null } ?: 0) }
        // On a first open always take the server's position; later, only when it moved noticeably.
        if (remote != null && (initial == null || kotlin.math.abs(remote.fraction - book.progress) > 0.002)) {
            val synced = locatorFor(pub, mapper, remote)
            if (synced != null) {
                initial = synced
                Toast.makeText(this, "Synced position from ${remote.source}", Toast.LENGTH_SHORT).show()
            }
        }

        val factory = EpubNavigatorFactory(pub)
        val fragmentFactory = factory.createFragmentFactory(
            initialLocator = initial,
            initialPreferences = ui.settings.toEpubPreferences(),
            configuration = EpubNavigatorFragment.Configuration {
                servedAssets += "fonts/.*"
                addFontFamilyDeclaration(NEWSREADER) {
                    addFontFace {
                        addSource("fonts/Newsreader.ttf")
                        setFontStyle(FontStyle.NORMAL)
                        setFontWeight(200..800)
                    }
                    addFontFace {
                        addSource("fonts/Newsreader-Italic.ttf")
                        setFontStyle(FontStyle.ITALIC)
                        setFontWeight(200..800)
                    }
                }
            },
            listener = object : EpubNavigatorFragment.Listener {
                override fun onExternalLinkActivated(url: AbsoluteUrl) {
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url.toString()))) }
                }
            },
        )
        supportFragmentManager.fragmentFactory = fragmentFactory
        if (isFinishing || isDestroyed) return
        val fragment = fragmentFactory.instantiate(classLoader, EpubNavigatorFragment::class.java.name) as EpubNavigatorFragment
        supportFragmentManager.beginTransaction()
            .replace(R.id.reader_container, fragment, "navigator")
            .commitNowAllowingStateLoss()
        navigator = fragment

        fragment.addInputListener(DirectionalNavigationAdapter(fragment, animatedTransition = true))
        fragment.addInputListener(object : InputListener {
            override fun onTap(event: TapEvent): Boolean {
                setChromeVisible(!ui.chromeVisible)
                return true
            }
        })

        ui.loading = false

        lifecycleScope.launch {
            fragment.currentLocator.collect { onLocator(it) }
        }
        lifecycleScope.launch {
            val positions = runCatching { pub.positions() }.getOrDefault(emptyList())
            ui.totalPositions = positions.size
            lastPositionByHref = positions.groupBy { it.href.toString() }
                .mapValues { (_, list) -> list.maxOf { it.locations.position ?: 0 } }
            lastLocator?.let(::updateChapterTime)
        }
    }

    /**
     * Turns server progress into a Readium locator: an XPointer (from a KOReader or CrossPoint device) or a CFI
     * (from Grimmory's web reader or another Lecturn) when it resolves, otherwise the percentage.
     */
    private suspend fun locatorFor(pub: Publication, mapper: EpubPositions, remote: RemoteProgress): Locator? {
        val target = withContext(Dispatchers.IO) {
            remote.xpointer?.let { mapper.resolveXPointer(it) } ?: remote.cfi?.let { mapper.resolve(it) }
        }
        target?.let { t -> locatorForTarget(pub, mapper, t, remote.fraction)?.let { return it } }
        return pub.locateProgression(remote.fraction.coerceIn(0.0, 1.0))
    }

    private suspend fun locatorForTarget(
        pub: Publication,
        mapper: EpubPositions,
        target: EpubPositions.Target,
        totalProgression: Double,
    ): Locator? {
        val link = pub.readingOrder.firstOrNull { mapper.pathOf(it.url().toString()) == target.path } ?: return null
        val base = pub.locatorFromLink(link) ?: return null
        return base.copy(
            locations = Locator.Locations(
                progression = target.chapterProgression,
                totalProgression = totalProgression,
                otherLocations = mapOf("cssSelector" to target.cssSelector),
            ),
            text = Locator.Text(before = target.before, highlight = target.highlight),
        )
    }

    /** A position in the two forms servers sync: a CFI for Grimmory, an XPointer for KOReader sync. */
    private data class Anchor(val cfi: String?, val xpointer: String?)

    /**
     * Sync positions for the first element visible on screen. If Readium can't say which that is, they are
     * worked out from how far through the chapter the page is, so a push never goes out without one: Grimmory
     * clears its KOReader record when it gets progress without a position, and e-readers then think there's none.
     */
    private suspend fun currentAnchor(locator: Locator): Anchor? {
        val nav = navigator
        val mapper = positions ?: return null
        val visible = if (nav != null) runCatching { nav.firstVisibleElementLocator() }.getOrNull() else null
        val selector = visible?.locations?.otherLocations?.get("cssSelector") as? String
        val href = (visible?.href ?: locator.href).toString()
        return withContext(Dispatchers.IO) { anchorFor(mapper, href, selector, locator) }
    }

    private fun anchorFor(mapper: EpubPositions, href: String, selector: String?, locator: Locator): Anchor {
        val progression = locator.locations.progression ?: 0.0
        val sameChapter = href.substringBefore('#') == locator.href.toString().substringBefore('#')
        val cfi = selector?.let { mapper.cfiFor(href, it) }
            ?: if (sameChapter) mapper.cfiForProgression(href, progression) else null
        val xpointer = selector?.let { mapper.xpointerFor(href, it) }
            ?: if (sameChapter) mapper.xpointerForProgression(href, progression) else null
        return Anchor(cfi, xpointer)
    }

    /** Called when the reader comes back to the foreground: another device may have moved on meanwhile. */
    private suspend fun pullWhileOpen() {
        val pub = publication ?: return
        val mapper = positions ?: return
        val nav = navigator ?: return
        val remote = withTimeoutOrNull(5_000) { ProgressSync.fetchNewer(book, book.lastReadAt) } ?: return
        if (kotlin.math.abs(remote.fraction - book.progress) <= 0.002 && remote.xpointer == null && remote.cfi == null) return
        val locator = locatorFor(pub, mapper, remote) ?: return
        if (navigator !== nav || isFinishing) return
        nav.go(locator, animated = false)
        Toast.makeText(this, "Synced position from ${remote.source}", Toast.LENGTH_SHORT).show()
    }

    private fun flattenToc(links: List<Link>, level: Int = 0): List<TocItem> =
        links.flatMap { link ->
            listOf(TocItem(link.title ?: "Untitled", level, link)) + flattenToc(link.children, level + 1)
        }

    private fun onLocator(locator: Locator) {
        lastLocator = locator
        val total = locator.locations.totalProgression ?: return
        ui.progress = total.toFloat()
        ui.position = locator.locations.position ?: 0
        ui.chapter = locator.title ?: chapterFor(locator)
        updateChapterTime(locator)

        Graph.store.updateBook(book.id) {
            it.copy(
                progress = total,
                position = locator.toJSON().toString(),
                lastReadAt = System.currentTimeMillis(),
            )
        }
        book = Graph.store.book(book.id) ?: book

        // Once the page settles, work out its sync positions, then sync (at most every 20s).
        anchorJob?.cancel()
        lastAnchor = null
        anchorJob = lifecycleScope.launch {
            delay(600)
            val anchor = withTimeoutOrNull(2_000) { currentAnchor(locator) }
            lastAnchor = anchor
            val now = System.currentTimeMillis()
            if (now - lastPushAt > 20_000) {
                lastPushAt = now
                pushProgress(locator, anchor)
            }
        }
    }

    /** Roughly 0.75 minutes per Readium position (about 1,000 characters). */
    private fun updateChapterTime(locator: Locator) {
        val last = lastPositionByHref[locator.href.toString()]
        val current = locator.locations.position
        ui.chapterMinutesLeft = if (last != null && current != null) {
            ((last - current + 1) * 0.75).roundToInt().coerceAtLeast(1)
        } else null
    }

    private fun chapterFor(locator: Locator): String? {
        val href = locator.href.toString().substringBefore('#')
        return ui.toc.lastOrNull { item ->
            (item.key as Link).href.toString().substringBefore('#') == href
        }?.title
    }

    private fun pushProgress(locator: Locator, anchor: Anchor?) {
        pushJob?.cancel()
        pushJob = Graph.appScope.launch { push(locator, anchor) }
    }

    private suspend fun push(locator: Locator, known: Anchor?) {
        val fraction = locator.locations.totalProgression ?: return
        val anchor = known ?: positions?.let { mapper ->
            withContext(Dispatchers.IO) { anchorFor(mapper, locator.href.toString(), null, locator) }
        }
        ProgressSync.push(
            book = book,
            fraction = fraction,
            href = locator.href.toString().substringBefore('#'),
            chapterFraction = locator.locations.progression,
            cfi = anchor?.cfi,
            xpointer = anchor?.xpointer,
        )
    }

    private fun seek(fraction: Float) {
        val pub = publication ?: return
        lifecycleScope.launch {
            pub.locateProgression(fraction.toDouble().coerceIn(0.0, 1.0))?.let { navigator?.go(it, animated = false) }
        }
    }

    private fun applySettings(settings: ReaderSettings) {
        ui.settings = settings
        Graph.readerSettings.save(settings)
        navigator?.submitPreferences(settings.toEpubPreferences())
        applyWindowSettings(settings)
    }

    private fun applyWindowSettings(settings: ReaderSettings) {
        root.setBackgroundColor(settings.theme.background().toArgb())
        window.decorView.setBackgroundColor(settings.theme.background().toArgb())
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
        val nav = navigator
        if (nav != null && ui.settings.volumeKeysTurnPages && !ui.chromeVisible) {
            when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_DOWN -> { nav.goForward(animated = true); return true }
                KeyEvent.KEYCODE_VOLUME_UP -> { nav.goBackward(animated = true); return true }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onStart() {
        super.onStart()
        if (started) lifecycleScope.launch { pullWhileOpen() }
        started = true
    }

    override fun onStop() {
        super.onStop()
        lastLocator?.let { locator ->
            val anchor = lastAnchor
            pushJob?.cancel()
            Graph.appScope.launch { withContext(NonCancellable) { push(locator, anchor) } }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        publication?.close()
    }
}

private val NEWSREADER = FontFamily("Newsreader")

fun ReaderSettings.toEpubPreferences(): EpubPreferences = EpubPreferences(
    theme = when (theme) {
        ReaderTheme.PAPER -> Theme.LIGHT
        ReaderTheme.SEPIA -> Theme.SEPIA
        ReaderTheme.NIGHT -> Theme.DARK
    },
    fontFamily = when (font) {
        ReaderFont.ORIGINAL -> null
        ReaderFont.SERIF -> NEWSREADER
        ReaderFont.SANS -> FontFamily.SANS_SERIF
        ReaderFont.MONO -> FontFamily.MONOSPACE
        ReaderFont.DYSLEXIC -> FontFamily.OPEN_DYSLEXIC
    },
    fontSize = fontSize,
    pageMargins = margins,
    publisherStyles = publisherStyles,
    lineHeight = if (publisherStyles) null else lineHeight,
    textAlign = if (publisherStyles) null else if (justify) TextAlign.JUSTIFY else TextAlign.START,
    scroll = scroll,
)
