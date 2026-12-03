package com.zakjholt.lecturn.data

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
enum class ReaderTheme { PAPER, SEPIA, NIGHT }

@Serializable
enum class ReaderFont { ORIGINAL, SERIF, SANS, MONO, DYSLEXIC }

@Serializable
data class ReaderSettings(
    val theme: ReaderTheme = ReaderTheme.PAPER,
    val font: ReaderFont = ReaderFont.ORIGINAL,
    val fontSize: Double = 1.0,
    val lineHeight: Double = 1.5,
    val margins: Double = 1.0,
    val justify: Boolean = true,
    val publisherStyles: Boolean = true,
    val scroll: Boolean = false,
    val keepScreenOn: Boolean = true,
    val volumeKeysTurnPages: Boolean = true,
)

class ReaderSettingsRepo(context: Context) {
    private val prefs = context.getSharedPreferences("reader", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun load(): ReaderSettings = runCatching {
        prefs.getString("settings", null)?.let { json.decodeFromString(ReaderSettings.serializer(), it) }
    }.getOrNull() ?: ReaderSettings()

    fun save(settings: ReaderSettings) {
        prefs.edit().putString("settings", json.encodeToString(ReaderSettings.serializer(), settings)).apply()
    }
}
