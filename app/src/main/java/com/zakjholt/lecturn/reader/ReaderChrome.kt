package com.zakjholt.lecturn.reader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.FormatListBulleted
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.zakjholt.lecturn.ui.theme.NewsreaderDisplay
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zakjholt.lecturn.data.ReaderFont
import com.zakjholt.lecturn.data.ReaderSettings
import com.zakjholt.lecturn.data.ReaderTheme
import kotlin.math.roundToInt

data class TocItem(val title: String, val level: Int, val key: Any)

/** Observable reader UI state shared by the EPUB and page readers. */
class ReaderUiState {
    var loading by mutableStateOf(true)
    var error by mutableStateOf<String?>(null)
    var chromeVisible by mutableStateOf(false)
    var title by mutableStateOf("")
    var chapter by mutableStateOf<String?>(null)
    var progress by mutableFloatStateOf(0f)
    var position by mutableIntStateOf(0)
    var totalPositions by mutableIntStateOf(0)
    var chapterMinutesLeft by mutableStateOf<Int?>(null)
    var toc by mutableStateOf<List<TocItem>>(emptyList())
    var showToc by mutableStateOf(false)
    var showSettings by mutableStateOf(false)
    var settings by mutableStateOf(ReaderSettings())
    var message by mutableStateOf<String?>(null)
}

fun ReaderTheme.background(): Color = when (this) {
    ReaderTheme.PAPER -> Color(0xFFFFFFFF)
    ReaderTheme.SEPIA -> Color(0xFFFAF4E8)
    ReaderTheme.NIGHT -> Color(0xFF000000)
}

fun ReaderTheme.foreground(): Color = when (this) {
    ReaderTheme.PAPER -> Color(0xFF121212)
    ReaderTheme.SEPIA -> Color(0xFF121212)
    ReaderTheme.NIGHT -> Color(0xFFFEFEFE)
}

@Composable
fun ReaderChrome(
    state: ReaderUiState,
    onBack: () -> Unit,
    onSeek: (Float) -> Unit,
    onTocSelected: (TocItem) -> Unit,
    onSettingsChanged: (ReaderSettings) -> Unit,
    isReflowable: Boolean,
) {
    val theme = state.settings.theme
    Box(Modifier.fillMaxSize()) {
        if (state.loading || state.error != null) {
            Box(Modifier.fillMaxSize().background(theme.background()), contentAlignment = Alignment.Center) {
                if (state.error != null) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(32.dp)) {
                        Text(state.error.orEmpty(), color = theme.foreground(), textAlign = TextAlign.Center)
                        Spacer(Modifier.height(16.dp))
                        Button(onClick = onBack) { Text("Back") }
                    }
                } else {
                    CircularProgressIndicator()
                }
            }
        }

        // Quiet progress line when the chrome is hidden.
        if (!state.chromeVisible && !state.loading && state.error == null) {
            Text(
                "${(state.progress * 100).roundToInt()}%",
                color = theme.foreground().copy(alpha = 0.45f),
                fontSize = 11.sp,
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 6.dp),
            )
        }

        AnimatedVisibility(
            visible = state.chromeVisible,
            enter = slideInVertically { -it } + fadeIn(),
            exit = slideOutVertically { -it } + fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 3.dp, shadowElevation = 4.dp) {
                Row(
                    Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
                    Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                        Text(state.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        state.chapter?.let {
                            Text(
                                it,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (state.toc.isNotEmpty()) {
                        IconButton(onClick = { state.showToc = true }) {
                            Icon(Icons.AutoMirrored.Outlined.FormatListBulleted, "Contents")
                        }
                    }
                    IconButton(onClick = { state.showSettings = true }) {
                        Text("Aa", fontFamily = NewsreaderDisplay, fontSize = 21.sp, modifier = Modifier.semantics { contentDescription = "Reading settings" })
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = state.chromeVisible,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 3.dp, shadowElevation = 4.dp) {
                Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 10.dp)) {
                    var dragging by remember { mutableStateOf<Float?>(null) }
                    Slider(
                        value = dragging ?: state.progress,
                        onValueChange = { dragging = it },
                        onValueChangeFinished = {
                            dragging?.let(onSeek)
                            dragging = null
                        },
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        val shown = dragging ?: state.progress
                        Text(
                            if (state.totalPositions > 0 && dragging == null) {
                                "Page ${state.position} of ${state.totalPositions}"
                            } else if (state.totalPositions > 0) {
                                "Page ${(shown * state.totalPositions).roundToInt().coerceAtLeast(1)} of ${state.totalPositions}"
                            } else "",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val minutes = state.chapterMinutesLeft
                        if (minutes != null && dragging == null) {
                            Text(
                                if (minutes <= 1) "Under a minute left in chapter" else "$minutes min left in chapter",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            "${(shown * 100).roundToInt()}%",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }

    if (state.showToc) TocSheet(state, onTocSelected)
    if (state.showSettings) SettingsSheet(state.settings, isReflowable, onDismiss = { state.showSettings = false }, onChange = onSettingsChanged)
}

@Composable
private fun TocSheet(state: ReaderUiState, onSelected: (TocItem) -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = false)
    val currentIndex = state.toc.indexOfLast { it.title == state.chapter }.coerceAtLeast(0)
    val listState = rememberLazyListState()
    LaunchedEffect(Unit) { listState.scrollToItem((currentIndex - 3).coerceAtLeast(0)) }
    ModalBottomSheet(onDismissRequest = { state.showToc = false }, sheetState = sheet) {
        Text(
            "Contents",
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
        )
        LazyColumn(state = listState, modifier = Modifier.navigationBarsPadding()) {
            itemsIndexed(state.toc) { i, item ->
                val current = i == currentIndex && state.chapter != null
                Text(
                    item.title,
                    style = if (item.level == 0) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
                    fontWeight = if (current) FontWeight.Bold else FontWeight.Normal,
                    color = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            state.showToc = false
                            onSelected(item)
                        }
                        .padding(start = (24 + item.level * 16).dp, end = 24.dp, top = 12.dp, bottom = 12.dp),
                )
            }
        }
    }
}

@Composable
private fun SettingsSheet(
    settings: ReaderSettings,
    isReflowable: Boolean,
    onDismiss: () -> Unit,
    onChange: (ReaderSettings) -> Unit,
) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 24.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.fillMaxWidth()) {
                ReaderTheme.entries.forEach { t ->
                    val selected = settings.theme == t
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).clickable { onChange(settings.copy(theme = t)) },
                    ) {
                        Box(
                            Modifier
                                .size(52.dp)
                                .clip(CircleShape)
                                .background(if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant)
                                .padding(if (selected) 3.dp else 1.dp)
                                .clip(CircleShape)
                                .background(t.background()),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("Aa", color = t.foreground(), fontFamily = NewsreaderDisplay, fontSize = 18.sp)
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(t.name.lowercase().replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }

            if (isReflowable) {
                LabeledSlider("Text size", "${(settings.fontSize * 100).roundToInt()}%", settings.fontSize.toFloat(), 0.6f..2.5f, 18) {
                    onChange(settings.copy(fontSize = (it * 20).roundToInt() / 20.0))
                }

                Text("Font", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    ReaderFont.entries.forEach { f ->
                        FilterChip(
                            selected = settings.font == f,
                            onClick = { onChange(settings.copy(font = f)) },
                            label = {
                                Text(
                                    when (f) {
                                        ReaderFont.ORIGINAL -> "Book"
                                        ReaderFont.SERIF -> "Newsreader"
                                        ReaderFont.SANS -> "Sans"
                                        ReaderFont.MONO -> "Mono"
                                        ReaderFont.DYSLEXIC -> "Dyslexic"
                                    },
                                    maxLines = 1,
                                    fontSize = 12.sp,
                                )
                            },
                        )
                    }
                }

                LabeledSlider("Margins", "${(settings.margins * 100).roundToInt()}%", settings.margins.toFloat(), 0.5f..2.5f, 7) {
                    onChange(settings.copy(margins = (it * 4).roundToInt() / 4.0))
                }

                SwitchRow("Use publisher’s styles", settings.publisherStyles) { onChange(settings.copy(publisherStyles = it)) }
                if (!settings.publisherStyles) {
                    LabeledSlider("Line spacing", "%.1f".format(settings.lineHeight), settings.lineHeight.toFloat(), 1.0f..2.2f, 11) {
                        onChange(settings.copy(lineHeight = (it * 10).roundToInt() / 10.0))
                    }
                    SwitchRow("Justify text", settings.justify) { onChange(settings.copy(justify = it)) }
                }
                SwitchRow("Continuous scrolling", settings.scroll) { onChange(settings.copy(scroll = it)) }
            }
            SwitchRow("Volume keys turn pages", settings.volumeKeysTurnPages) { onChange(settings.copy(volumeKeysTurnPages = it)) }
            SwitchRow("Keep screen on", settings.keepScreenOn) { onChange(settings.copy(keepScreenOn = it)) }
        }
    }
}

@Composable
private fun LabeledSlider(
    label: String,
    valueLabel: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    onChange: (Float) -> Unit,
) {
    var local by remember(value) { mutableFloatStateOf(value) }
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.labelLarge)
            Text(valueLabel, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Slider(
            value = local,
            onValueChange = { local = it },
            onValueChangeFinished = { onChange(local) },
            valueRange = range,
            steps = steps,
        )
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
