package com.zakjholt.lecturn

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.zakjholt.lecturn.data.ReaderSettingsRepo
import com.zakjholt.lecturn.data.Store
import com.zakjholt.lecturn.grimmory.GrimmoryClient
import com.zakjholt.lecturn.library.Library
import com.zakjholt.lecturn.net.Http
import com.zakjholt.lecturn.reader.ReadiumEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Poor man's dependency graph. */
object Graph {
    lateinit var app: Application
        private set
    lateinit var store: Store
        private set
    lateinit var readerSettings: ReaderSettingsRepo
        private set
    lateinit var grimmory: GrimmoryClient
        private set
    lateinit var library: Library
        private set
    lateinit var readium: ReadiumEngine
        private set

    /** Scope for work that should outlive a screen, like downloads. */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    fun init(app: Application) {
        this.app = app
        store = Store(app)
        readerSettings = ReaderSettingsRepo(app)
        grimmory = GrimmoryClient(store)
        readium = ReadiumEngine(app)
        library = Library(app, store, grimmory, readium)
    }
}

class LecturnApp : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        Graph.init(this)
    }

    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this)
            .okHttpClient(Http.client)
            .crossfade(true)
            .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.2).build() }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("covers"))
                    .maxSizeBytes(256L * 1024 * 1024)
                    .build()
            }
            .respectCacheHeaders(false)
            .build()
}
