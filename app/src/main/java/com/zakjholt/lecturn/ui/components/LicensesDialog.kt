package com.zakjholt.lecturn.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

private data class Notice(val name: String, val license: String, val file: String)

private val Notices = listOf(
    Notice("Lecturn", "GNU General Public License v3.0", "Lecturn-GPL-3.0.txt"),
    Notice("Readium Kotlin Toolkit", "BSD 3-Clause License", "Readium-BSD-3-Clause.txt"),
    Notice("AndroidX and Jetpack Compose", "Apache License 2.0", "Apache-2.0.txt"),
    Notice("Kotlin, kotlinx.coroutines, kotlinx.serialization", "Apache License 2.0", "Apache-2.0.txt"),
    Notice("OkHttp", "Apache License 2.0", "Apache-2.0.txt"),
    Notice("Coil", "Apache License 2.0", "Apache-2.0.txt"),
    Notice("jsoup", "MIT License", "jsoup-MIT.txt"),
    Notice("Newsreader font", "SIL Open Font License 1.1", "Newsreader-OFL.txt"),
    Notice("Inter font", "SIL Open Font License 1.1", "Inter-OFL.txt"),
)

/** Full-screen list of open-source licenses, with each license's text. */
@Composable
fun LicensesDialog(onDismiss: () -> Unit) {
    var open by remember { mutableStateOf<Notice?>(null) }
    val context = LocalContext.current
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(open?.name ?: "Open-source licenses") },
                    navigationIcon = {
                        if (open != null) {
                            IconButton(onClick = { open = null }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
                        } else {
                            IconButton(onClick = onDismiss) { Icon(Icons.Outlined.Close, "Close") }
                        }
                    },
                )
            },
        ) { padding ->
            val notice = open
            if (notice == null) {
                LazyColumn(Modifier.fillMaxSize().padding(padding)) {
                    items(Notices) { n ->
                        ListItem(
                            headlineContent = { Text(n.name) },
                            supportingContent = { Text(n.license) },
                            modifier = Modifier.clickable { open = n },
                        )
                        HorizontalDivider()
                    }
                }
            } else {
                val text = remember(notice) {
                    runCatching {
                        context.assets.open("licenses/${notice.file}").bufferedReader().use { it.readText() }
                    }.getOrDefault("License text unavailable.")
                }
                Column(
                    Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                ) {
                    Text(
                        text,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}
