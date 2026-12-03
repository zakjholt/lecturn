package com.zakjholt.lecturn.ui.components

import android.text.Html
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

fun htmlToText(html: String?): String? {
    if (html.isNullOrBlank()) return null
    return Html.fromHtml(html, Html.FROM_HTML_MODE_COMPACT).toString().trim().ifBlank { null }
}

/** Bottom sheet showing a book's cover, metadata and actions. */
@Composable
fun BookSheet(
    title: String,
    authors: String,
    onDismiss: () -> Unit,
    cover: @Composable (Modifier) -> Unit,
    meta: String? = null,
    description: String? = null,
    actions: @Composable ColumnScope.() -> Unit,
) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val text = remember(description) { htmlToText(description) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = state) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .navigationBarsPadding()
                .padding(bottom = 24.dp),
        ) {
            Row {
                cover(Modifier.width(120.dp))
                Spacer(Modifier.width(20.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.headlineSmall, maxLines = 4, overflow = TextOverflow.Ellipsis)
                    if (authors.isNotBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(authors, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.secondary)
                    }
                    if (!meta.isNullOrBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), content = actions)
            if (text != null) {
                Spacer(Modifier.height(20.dp))
                Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Download / progress / read button for one file. */
@Composable
fun DownloadButton(
    label: String,
    downloaded: Boolean,
    progress: Float?,
    onDownload: () -> Unit,
    onRead: () -> Unit,
    enabled: Boolean = true,
) {
    when {
        downloaded -> Button(onClick = onRead, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.AutoMirrored.Outlined.MenuBook, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Read $label")
        }
        progress != null -> Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp))
                Text("Downloading $label…", style = MaterialTheme.typography.labelLarge)
            }
            Spacer(Modifier.height(8.dp))
            if (progress >= 0f) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            else LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        else -> FilledTonalButton(onClick = onDownload, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Outlined.Download, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(if (enabled) "Download $label" else "$label (not supported yet)")
        }
    }
}
