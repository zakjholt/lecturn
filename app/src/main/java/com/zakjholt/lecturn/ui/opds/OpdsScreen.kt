package com.zakjholt.lecturn.ui.opds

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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.zakjholt.lecturn.Graph
import com.zakjholt.lecturn.data.Server
import com.zakjholt.lecturn.library.Library
import com.zakjholt.lecturn.net.authorization
import com.zakjholt.lecturn.opds.OpdsClient
import com.zakjholt.lecturn.opds.OpdsEntry
import com.zakjholt.lecturn.opds.OpdsFeed
import com.zakjholt.lecturn.reader.openBook
import com.zakjholt.lecturn.ui.components.BookCover
import com.zakjholt.lecturn.ui.components.BookSheet
import com.zakjholt.lecturn.ui.components.DownloadButton
import kotlinx.coroutines.launch

class OpdsViewModel(serverId: String, private val url: String?) : ViewModel() {
    val server: Server? = Graph.store.server(serverId)
    var feed by mutableStateOf<OpdsFeed?>(null)
        private set
    var publications by mutableStateOf<List<OpdsEntry>>(emptyList())
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var loading by mutableStateOf(false)
        private set
    private var nextUrl: String? = null
    private var loadingMore = false

    init { load() }

    fun load() {
        val s = server ?: run { error = "Catalog not found"; return }
        loading = true
        error = null
        viewModelScope.launch {
            runCatching { OpdsClient.fetch(s, url ?: s.url) }
                .onSuccess {
                    feed = it
                    publications = it.publications
                    nextUrl = it.nextUrl
                }
                .onFailure { error = it.message ?: "Couldn't load catalog" }
            loading = false
        }
    }

    fun loadMore() {
        val s = server ?: return
        val next = nextUrl ?: return
        if (loadingMore) return
        loadingMore = true
        viewModelScope.launch {
            runCatching { OpdsClient.fetch(s, next) }.onSuccess { page ->
                val seen = publications.map { it.id }.toHashSet()
                publications = publications + page.publications.filterNot { it.id in seen }
                nextUrl = page.nextUrl.takeIf { it != next }
            }
            loadingMore = false
        }
    }

    suspend fun searchUrl(query: String): String? {
        val s = server ?: return null
        val link = feed?.searchLink ?: return null
        val template = OpdsClient.searchTemplate(s, link) ?: return null
        return OpdsClient.searchUrl(template, query)
    }
}

@Composable
fun OpdsScreen(serverId: String, url: String?, onBack: () -> Unit, onNavigate: (String) -> Unit) {
    val vm: OpdsViewModel = viewModel(key = "opds:$serverId:$url") { OpdsViewModel(serverId, url) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<OpdsEntry?>(null) }
    val gridState = rememberLazyGridState()
    val feed = vm.feed
    val server = vm.server

    val nearEnd by remember {
        derivedStateOf {
            val info = gridState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            info.totalItemsCount > 0 && last >= info.totalItemsCount - 8
        }
    }
    LaunchedEffect(nearEnd) { if (nearEnd) vm.loadMore() }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") } },
                title = {
                    if (searching) {
                        TextField(
                            value = query,
                            onValueChange = { query = it },
                            placeholder = { Text("Search ${server?.name ?: "catalog"}") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = {
                                if (query.isNotBlank()) scope.launch {
                                    val target = vm.searchUrl(query.trim())
                                    if (target != null) {
                                        searching = false
                                        onNavigate(target)
                                    } else snackbar.showSnackbar("This catalog doesn't support search")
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
                        Column {
                            Text(feed?.title ?: server?.name ?: "", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (url != null && server != null) {
                                Text(server.name, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                },
                actions = {
                    if (feed?.searchLink != null) {
                        IconButton(onClick = { searching = !searching; if (!searching) query = "" }) {
                            Icon(if (searching) Icons.Outlined.Close else Icons.Outlined.Search, "Search")
                        }
                    }
                },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when {
                vm.loading && feed == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                vm.error != null && feed == null -> Column(
                    Modifier.align(Alignment.Center).padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(vm.error.orEmpty(), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.error)
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = vm::load) { Text("Retry") }
                }
                feed != null -> {
                    val pubs = vm.publications
                    if (feed.navigation.isEmpty() && pubs.isEmpty()) {
                        Text("Nothing here", Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    LazyVerticalGrid(
                        state = gridState,
                        columns = GridCells.Adaptive(112.dp),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        itemsIndexed(feed.navigation, key = { i, e -> "nav$i${e.id}" }, span = { _, _ -> GridItemSpan(maxLineSpan) }) { i, entry ->
                            val summary = remember(entry.summary) { com.zakjholt.lecturn.ui.components.htmlToText(entry.summary) }
                            Column {
                                ListItem(
                                    headlineContent = { Text(entry.title, style = MaterialTheme.typography.titleMedium) },
                                    supportingContent = if (summary != null) {
                                        { Text(summary, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                                    } else null,
                                    leadingContent = { Icon(Icons.Outlined.Folder, null, tint = MaterialTheme.colorScheme.secondary) },
                                    trailingContent = { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null) },
                                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                    modifier = Modifier
                                        .clickable { entry.navigationUrl?.let(onNavigate) }
                                        .padding(horizontal = 0.dp),
                                )
                                if (i < feed.navigation.lastIndex) HorizontalDivider()
                            }
                        }
                        itemsIndexed(pubs, key = { i, e -> "pub$i${e.id}" }) { _, entry ->
                            Column(Modifier.clickable { selected = entry }) {
                                BookCover(
                                    title = entry.title,
                                    author = entry.authors.joinToString(", "),
                                    remoteUrl = entry.thumbnailUrl ?: entry.coverUrl,
                                    authorization = server?.authorization(),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Spacer(Modifier.height(8.dp))
                                Text(entry.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                if (entry.authors.isNotEmpty()) {
                                    Text(
                                        entry.authors.joinToString(", "),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val entry = selected
    if (entry != null && server != null) {
        val downloads by Graph.library.downloads.collectAsStateWithLifecycle()
        val books by Graph.store.books.collectAsStateWithLifecycle()
        BookSheet(
            title = entry.title,
            authors = entry.authors.joinToString(", "),
            description = entry.summary,
            onDismiss = { selected = null },
            cover = { m ->
                BookCover(
                    entry.title, entry.authors.joinToString(", "), m,
                    remoteUrl = entry.coverUrl ?: entry.thumbnailUrl, authorization = server.authorization(),
                )
            },
        ) {
            entry.acquisitions.distinctBy { it.format ?: it.type }.forEach { acq ->
                val key = Library.opdsKey(server, entry, acq)
                val local = books.firstOrNull { it.sourceKey == key }
                DownloadButton(
                    label = acq.label,
                    downloaded = local != null,
                    progress = downloads[key],
                    enabled = acq.format != null,
                    onRead = { local?.let { openBook(context, it) } },
                    onDownload = {
                        Graph.appScope.launch {
                            runCatching { Graph.library.downloadOpds(server, entry, acq) }
                                .onFailure { Toast.makeText(context, it.message ?: "Download failed", Toast.LENGTH_LONG).show() }
                        }
                    },
                )
            }
        }
    }
}
