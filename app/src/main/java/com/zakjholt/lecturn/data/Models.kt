package com.zakjholt.lecturn.data

import kotlinx.serialization.Serializable

@Serializable
enum class ServerType { OPDS, GRIMMORY }

@Serializable
data class Server(
    val id: String,
    val name: String,
    val type: ServerType,
    val url: String,
    val username: String = "",
    val password: String = "",
    val accessToken: String? = null,
    val refreshToken: String? = null,
)

@Serializable
enum class BookFormat(val extension: String) {
    EPUB("epub"), PDF("pdf"), CBZ("cbz");

    companion object {
        fun fromName(name: String?): BookFormat? {
            val n = name?.lowercase() ?: return null
            return when {
                n.endsWith(".epub") || n.contains("epub") -> EPUB
                n.endsWith(".pdf") || n.contains("pdf") -> PDF
                n.endsWith(".cbz") || n.contains("cbz") || n.contains("comicbook") || n == "cbx" -> CBZ
                else -> null
            }
        }
    }
}

/**
 * A book stored on this device.
 *
 * [position] is format specific: a Readium locator JSON for EPUB, a zero-based page index for PDF/CBZ.
 */
@Serializable
data class LocalBook(
    val id: String,
    val title: String,
    val author: String = "",
    val filePath: String,
    val format: BookFormat,
    val coverPath: String? = null,
    val addedAt: Long = System.currentTimeMillis(),
    val lastReadAt: Long = 0,
    val progress: Double = 0.0,
    val position: String? = null,
    val sourceKey: String? = null,
    val serverId: String? = null,
    val grimmoryBookId: Long? = null,
    val grimmoryFileId: Long? = null,
)
