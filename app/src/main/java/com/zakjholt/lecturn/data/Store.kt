package com.zakjholt.lecturn.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/** Tiny JSON-file backed store for servers and the local library. */
class Store(context: Context) {
    private val dir = context.filesDir
    private val serversFile = File(dir, "servers.json")
    private val booksFile = File(dir, "books.json")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writeLock = Mutex()

    private val _servers = MutableStateFlow(load(serversFile, ListSerializer(Server.serializer())))
    val servers: StateFlow<List<Server>> = _servers.asStateFlow()

    private val _books = MutableStateFlow(load(booksFile, ListSerializer(LocalBook.serializer())))
    val books: StateFlow<List<LocalBook>> = _books.asStateFlow()

    val booksDir: File = File(dir, "books").apply { mkdirs() }
    val coversDir: File = File(dir, "covers").apply { mkdirs() }

    private fun <T> load(file: File, serializer: kotlinx.serialization.KSerializer<List<T>>): List<T> =
        runCatching { if (file.exists()) json.decodeFromString(serializer, file.readText()) else emptyList() }
            .getOrDefault(emptyList())

    private fun persistServers() {
        val snapshot = _servers.value
        scope.launch {
            writeLock.withLock {
                atomicWrite(serversFile, json.encodeToString(ListSerializer(Server.serializer()), snapshot))
            }
        }
    }

    private fun persistBooks() {
        val snapshot = _books.value
        scope.launch {
            writeLock.withLock {
                atomicWrite(booksFile, json.encodeToString(ListSerializer(LocalBook.serializer()), snapshot))
            }
        }
    }

    private fun atomicWrite(file: File, text: String) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(text)
        tmp.renameTo(file)
    }

    // Servers

    fun server(id: String?): Server? = _servers.value.firstOrNull { it.id == id }

    fun upsertServer(server: Server) {
        _servers.update { list ->
            if (list.any { it.id == server.id }) list.map { if (it.id == server.id) server else it }
            else list + server
        }
        persistServers()
    }

    fun deleteServer(id: String) {
        _servers.update { list -> list.filterNot { it.id == id } }
        persistServers()
    }

    // Books

    fun book(id: String?): LocalBook? = _books.value.firstOrNull { it.id == id }

    fun bookBySource(sourceKey: String): LocalBook? =
        _books.value.firstOrNull { it.sourceKey == sourceKey && File(it.filePath).exists() }

    fun upsertBook(book: LocalBook) {
        _books.update { list ->
            if (list.any { it.id == book.id }) list.map { if (it.id == book.id) book else it }
            else list + book
        }
        persistBooks()
    }

    fun updateBook(id: String, transform: (LocalBook) -> LocalBook) {
        _books.update { list -> list.map { if (it.id == id) transform(it) else it } }
        persistBooks()
    }

    fun deleteBook(id: String) {
        val book = book(id) ?: return
        _books.update { list -> list.filterNot { it.id == id } }
        persistBooks()
        scope.launch {
            File(book.filePath).delete()
            book.coverPath?.let { File(it).delete() }
        }
    }
}
