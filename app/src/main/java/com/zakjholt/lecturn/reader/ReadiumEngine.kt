package com.zakjholt.lecturn.reader

import android.content.Context
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.util.asset.AssetRetriever
import org.readium.r2.shared.util.getOrElse
import org.readium.r2.shared.util.http.DefaultHttpClient
import org.readium.r2.streamer.PublicationOpener
import org.readium.r2.streamer.parser.DefaultPublicationParser
import java.io.File
import java.io.IOException

class ReadiumEngine(context: Context) {
    private val httpClient = DefaultHttpClient()
    private val assetRetriever = AssetRetriever(context.contentResolver, httpClient)
    private val opener = PublicationOpener(
        publicationParser = DefaultPublicationParser(
            context = context,
            httpClient = httpClient,
            assetRetriever = assetRetriever,
            pdfFactory = null,
        ),
    )

    /** Opens the EPUB at [file]. The caller must [Publication.close] it. */
    suspend fun open(file: File): Publication {
        val asset = assetRetriever.retrieve(file).getOrElse {
            throw IOException("Couldn't read file: ${it.message}")
        }
        return opener.open(asset, allowUserInteraction = false).getOrElse {
            asset.close()
            throw IOException("Couldn't open book: ${it.message}")
        }
    }
}
