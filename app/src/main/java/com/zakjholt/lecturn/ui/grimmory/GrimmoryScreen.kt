package com.zakjholt.lecturn.ui.grimmory

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.zakjholt.lecturn.Graph
import com.zakjholt.lecturn.data.BookFormat
import com.zakjholt.lecturn.data.Server
import com.zakjholt.lecturn.grimmory.GBook
import com.zakjholt.lecturn.grimmory.GBookDetail
import com.zakjholt.lecturn.grimmory.GLibrary
import com.zakjholt.lecturn.grimmory.GShelf
import com.zakjholt.lecturn.grimmory.asFraction
import com.zakjholt.lecturn.library.Library
import com.zakjholt.lecturn.reader.openBook
import com.zakjholt.lecturn.ui.components.BookCover
import com.zakjholt.lecturn.ui.components.BookSheet
import com.zakjholt.lecturn.ui.components.DownloadButton
import com.zakjholt.lecturn.ui.components.ThinProgress
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

sealed interface Source {
    val label: String

    data object Continue : Source { override val label = "Continue reading" }
    data object Recent : Source { override val label = "Recently added" }
    data object All : Source { override val label = "All books" }
    data class InLibrary(val library: GLibrary) : Source { override val label = library.name }
    data class OnShelf(val shelf: GShelf) : Source { override val label = shelf.name }
    data class Search(val query: String) : Source { override val label = "“$query”" }
}

class GrimmoryViewModel(serverId: String) : ViewModel() {
    val server: Server? = Graph.store.server(serverId)
    var libraries by mutableStateOf<List<GLibrary>>(emptyList()); private set
    var shelves by mutableStateOf<List<GShelf>>(emptyList()); private set
    var source by mutableStateOf<Source>(Source.Continue); private set
    var books by mutableStateOf<List<GBook>>(emptyList()); private set
    var loading by mutableStateOf(false); private set
    var refreshing by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    private var page = 0
    private var hasNext = false
    private var job: Job? = null
    private var pagingJob: Job? = null

    init {
        val s = server
        if (s == null) {
            error = "Server not found"
        } else {
            viewModelScope.launch {
                runCatching { libraries = Graph.grimmory.libraries(s) }
                runCatching { shelves = Graph.grimmory.shelves(s) }
            }
            select(Source.Continue, fallBackWhenEmpty = true)
        }
    }

    fun refresh() {
        refreshing = true
        select(source, pullToRefresh = true)
    }

    /** Reloads Continue reading quietly, e.g. after returning from the reader. */
    fun refreshContinueReading() {
        if (source == Source.Continue && !loading) select(Source.Continue, pullToRefresh = true)
    }

    /**
     * Shows [newSource]. [fallBackWhenEmpty] is only for the first screen: an account with nothing
     * in progress opens on Recently added instead of an empty list.
     */
    fun select(newSource: Source, pullToRefresh: Boolean = false, fallBackWhenEmpty: Boolean = false) {
        val s = server ?: return
        source = newSource
        job?.cancel()
        pagingJob?.cancel()
        if (!pullToRefresh) books = emptyList()
        loading = !pullToRefresh
        error = null
        page = 0
        hasNext = false
        job = viewModelScope.launch {
            try {
                when (newSource) {
                    Source.Continue -> {
                        books = Graph.grimmory.continueReading(s)
                        if (books.isEmpty() && fallBackWhenEmpty) {
                            source = Source.Recent
                            books = Graph.grimmory.recentlyAdded(s)
                        }
                    }
                    Source.Recent -> books = Graph.grimmory.recentlyAdded(s)
                    else -> {
                        val result = fetchPage(s, newSource, 0)
                        books = result.first
                        hasNext = result.second
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Couldn't reach Grimmory"
            } finally {
                loading = false
                refreshing = false
            }
        }
    }

    private suspend fun fetchPage(s: Server, src: Source, p: Int): Pair<List<GBook>, Boolean> {
        val result = when (src) {
            is Source.Search -> Graph.grimmory.search(s, src.query, p)
            is Source.InLibrary -> Graph.grimmory.books(s, p, libraryId = src.library.id)
            is Source.OnShelf -> Graph.grimmory.books(s, p, shelfId = src.shelf.id)
            else -> Graph.grimmory.books(s, p)
        }
        return result.content to result.hasNext
    }

    fun loadMore() {
        val s = server ?: return
        if (!hasNext || pagingJob?.isActive == true || loading) return
        val src = source
        pagingJob = viewModelScope.launch {
            runCatching { fetchPage(s, src, page + 1) }.onSuccess { (more, next) ->
                if (src == source) {
                    page += 1
                    hasNext = next
                    val seen = books.map { it.id }.toHashSet()
                    books = books + more.filterNot { it.id in seen }
                }
            }
        }
    }

    suspend fun detail(id: Long): GBookDetail? = server?.let { s -> runCatching { Graph.grimmory.detail(s, id) }.getOrNull() }
}

@Composable
fun GrimmoryScreen(serverId: String, onBack: () -> Unit) {
    val vm: GrimmoryViewModel = viewModel(key = "grimmory:$serverId") { GrimmoryViewModel(serverId) }
    val context = LocalContext.current
    val server = vm.server
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<GBook?>(null) }
    val gridState = rememberLazyGridState()

    val nearEnd by remember {
        derivedStateOf {
            val info = gridState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            info.totalItemsCount > 0 && last >= info.totalItemsCount - 10
        }
    }
    LaunchedEffect(nearEnd) { if (nearEnd) vm.loadMore() }
    LifecycleResumeEffect(vm) {
        vm.refreshContinueReading()
        onPauseOrDispose { }
    }

    val sources = remember(vm.libraries, vm.shelves, vm.source) {
        buildList {
            if (vm.source is Source.Search) add(vm.source)
            add(Source.Continue); add(Source.Recent); add(Source.All)
            vm.libraries.forEach { add(Source.InLibrary(it)) }
            vm.shelves.forEach { add(Source.OnShelf(it)) }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") } },
                title = {
                    if (searching) {
                        TextField(
                            value = query,
                            onValueChange = { query = it },
                            placeholder = { Text("Search titles, authors…") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = {
                                if (query.isNotBlank()) {
                                    vm.select(Source.Search(query.trim()))
                                    searching = false
                                }
                            }),
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = Color.Transparent,
                                unfocusedContainerColor = Color.Transparent,
                                focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        Text(server?.name ?: "Grimmory", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
                actions = {
                    IconButton(onClick = { searching = !searching; if (!searching) query = "" }) {
                        Icon(if (searching) Icons.Outlined.Close else Icons.Outlined.Search, "Search")
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(sources, key = { it.toString() }) { src ->
                    FilterChip(
                        selected = src == vm.source,
                        onClick = { vm.select(src) },
                        label = { Text(src.label, maxLines = 1) },
                    )
                }
            }
            PullToRefreshBox(
                isRefreshing = vm.refreshing,
                onRefresh = vm::refresh,
                modifier = Modifier.fillMaxSize(),
            ) {
                when {
                    vm.loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                    vm.error != null -> Column(
                        Modifier.align(Alignment.Center).padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(vm.error.orEmpty(), color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                        Spacer(Modifier.height(12.dp))
                        Button(onClick = { vm.select(vm.source) }) { Text("Retry") }
                    }
                    vm.books.isEmpty() -> Text(
                        when (vm.source) {
                            Source.Continue -> "Nothing in progress yet.\nBooks you’ve started in Lecturn or Grimmory show up here."
                            is Source.Search -> "No books match that search."
                            is Source.OnShelf -> "This shelf is empty."
                            else -> "No books here."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.Center).padding(32.dp),
                    )
                    else -> LazyVerticalGrid(
                        state = gridState,
                        columns = GridCells.Adaptive(112.dp),
                        contentPadding = PaddingValues(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalArrangement = Arrangement.spacedBy(18.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(vm.books, key = { it.id }) { book ->
                            GrimmoryTile(server!!, book) { selected = book }
                        }
                    }
                }
            }
        }
    }

    val book = selected
    if (book != null && server != null) {
        val downloads by Graph.library.downloads.collectAsStateWithLifecycle()
        val books by Graph.store.books.collectAsStateWithLifecycle()
        var detail by remember(book.id) { mutableStateOf<GBookDetail?>(null) }
        LaunchedEffect(book.id) { detail = vm.detail(book.id) }
        val key = Library.grimmoryKey(server, book.id)
        val local = books.firstOrNull { it.sourceKey == key }
        val d = detail
        val meta = listOfNotNull(
            book.seriesName?.let { name -> book.seriesNumber?.let { "$name #${it.toString().removeSuffix(".0")}" } ?: name },
            d?.publishedDate?.take(4),
            d?.pageCount?.let { "$it pages" },
            book.primaryFileType,
            book.readProgress?.takeIf { it > 0f }?.let { "${(it.asFraction() * 100).roundToInt()}% read" },
        ).joinToString(" · ")
        BookSheet(
            title = book.displayTitle,
            authors = book.authorLine,
            meta = meta,
            description = d?.description,
            onDismiss = { selected = null },
            cover = { m -> BookCover(book.displayTitle, book.authorLine, m, remote = Graph.grimmory.cover(server, book.id, book.coverUpdatedOn)) },
        ) {
            val supported = book.primaryFileType == null ||
                BookFormat.fromName(book.primaryFileName) != null || BookFormat.fromName(book.primaryFileType) != null
            DownloadButton(
                label = book.primaryFileType?.uppercase().orEmpty(),
                enabled = supported,
                downloaded = local != null,
                progress = downloads[key],
                onRead = { local?.let { openBook(context, it) } },
                onDownload = {
                    Graph.appScope.launch {
                        runCatching { Graph.library.downloadGrimmory(server, book) }
                            .onSuccess { openBook(context, it) }
                            .onFailure { Toast.makeText(context, it.message ?: "Download failed", Toast.LENGTH_LONG).show() }
                    }
                },
            )
        }
    }
}

@Composable
private fun GrimmoryTile(server: Server, book: GBook, onClick: () -> Unit) {
    val cover = remember(book.id, book.coverUpdatedOn) { Graph.grimmory.cover(server, book.id, book.coverUpdatedOn) }
    Column(Modifier.clickable(onClick = onClick)) {
        Box {
            BookCover(book.displayTitle, book.authorLine, Modifier.fillMaxWidth(), remote = cover)
        }
        Spacer(Modifier.height(8.dp))
        val progress = book.readProgress.asFraction()
        if (progress > 0f) {
            ThinProgress(progress)
            Spacer(Modifier.height(6.dp))
        }
        Text(book.displayTitle, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (book.authorLine.isNotBlank()) {
            Text(
                book.authorLine,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
