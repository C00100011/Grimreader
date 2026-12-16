package com.vdelaar.mylibby.ui.reader.readium

import android.content.Context
import com.vdelaar.mylibby.data.PDF_PREFIX
import com.vdelaar.mylibby.data.READIUM_PREFIX
import com.vdelaar.mylibby.ui.reader.ReadyEvent
import com.vdelaar.mylibby.ui.reader.RelocateEvent
import com.vdelaar.mylibby.ui.reader.TocEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.readium.adapter.pdfium.document.PdfiumDocumentFactory
import org.readium.r2.shared.ExperimentalReadiumApi
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.services.locateProgression
import org.readium.r2.shared.publication.services.positions
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.asset.AssetRetriever
import org.readium.r2.shared.util.getOrElse
import org.readium.r2.shared.util.http.DefaultHttpClient
import org.readium.r2.streamer.PublicationOpener
import org.readium.r2.streamer.parser.DefaultPublicationParser
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** Opens publications with Readium. One opener serves the whole app. */
@OptIn(ExperimentalReadiumApi::class)
object ReadiumSupport {
    private class Opener(val retriever: AssetRetriever, val opener: PublicationOpener)

    @Volatile private var shared: Opener? = null

    private fun opener(context: Context): Opener = shared ?: synchronized(this) {
        shared ?: run {
            // Only local files are opened, so this client never goes to the network.
            val http = DefaultHttpClient()
            val retriever = AssetRetriever(context.applicationContext.contentResolver, http)
            val parser = DefaultPublicationParser(context.applicationContext, http, retriever, PdfiumDocumentFactory(context.applicationContext))
            Opener(retriever, PublicationOpener(parser)).also { shared = it }
        }
    }

    suspend fun open(context: Context, file: File): ReadiumBook {
        val o = opener(context)
        val asset = o.retriever.retrieve(file).getOrElse { throw IOException(it.message) }
        val publication = o.opener.open(asset, allowUserInteraction = false).getOrElse { throw IOException(it.message) }
        return ReadiumBook(publication, file).also { it.load() }
    }
}

/**
 * A publication opened with Readium, plus what the reader needs to know about it: its chapters, its positions (Readium's
 * stable "pages") and how large each chapter is, so that it can report the same events as the Foliate reader does.
 */
@OptIn(ExperimentalReadiumApi::class)
class ReadiumBook(val publication: Publication, private val file: File) {
    private companion object { const val PDF_BYTES_PER_PAGE = 1800L }

    val isPdf: Boolean = publication.conformsTo(Publication.Profile.PDF)

    var positions: List<Locator> = emptyList()
        private set
    private var positionsByHref: Map<String, List<Locator>> = emptyMap()
    private var sectionBytes: List<Long> = emptyList()
    private var bytesBefore: List<Long> = emptyList()
    var totalBytes: Long = 0
        private set
    var toc: List<TocEntry> = emptyList()
        private set
    private var tocLabelByHref: Map<String, String> = emptyMap()

    private fun key(url: Url) = url.removeFragment().toString()
    private fun key(link: Link) = key(link.url())

    suspend fun load() {
        positions = publication.positions()
        positionsByHref = positions.groupBy { key(it.href) }
        val sizes = publication.readingOrder.map { link ->
            runCatching { publication.get(link)?.let { r -> try { r.length().getOrElse { 0L } } finally { r.close() } } ?: 0L }.getOrDefault(0L)
        }
        // A PDF's file size says nothing about how much there is to read (fonts, images): a page of text is about 1.8 KB of reading.
        val effective = if (isPdf) listOf(positions.size * PDF_BYTES_PER_PAGE) else sizes
        sectionBytes = effective
        bytesBefore = effective.runningFold(0L) { a, b -> a + b }.dropLast(1)
        totalBytes = effective.sum()
        val flat = ArrayList<TocEntry>()
        val labels = HashMap<String, String>()
        fun walk(links: List<Link>, depth: Int) {
            for (l in links) {
                val label = l.title.orEmpty().trim()
                if (label.isNotEmpty()) {
                    flat += TocEntry(label, l.url().toString(), depth)
                    labels.putIfAbsent(key(l), label)
                }
                walk(l.children, depth + 1)
            }
        }
        walk(publication.tableOfContents, 0)
        toc = flat
        tocLabelByHref = labels
    }

    val title: String get() = publication.metadata.title.orEmpty()
    val author: String get() = publication.metadata.authors.joinToString(", ") { it.name }

    fun ready() = ReadyEvent(
        title = title,
        author = author,
        language = publication.metadata.languages.firstOrNull().orEmpty(),
        toc = toc,
        sectionCount = publication.readingOrder.size,
        totalBytes = totalBytes,
        fixedLayout = isPdf,
    )

    /** The Foliate-style location report for a Readium [Locator]. */
    fun relocate(locator: Locator): RelocateEvent {
        val href = key(locator.href)
        val index = publication.readingOrder.indexOfFirst { key(it) == href }.coerceAtLeast(0)
        val inSection = (locator.locations.progression ?: 0.0).coerceIn(0.0, 1.0)
        // Grimmory's own PDF reader reports page / pages, so the percentage matches what the web reader shows for the same page.
        val fraction = (if (isPdf && positions.isNotEmpty() && locator.locations.position != null) locator.locations.position!!.toDouble() / positions.size
        else locator.locations.totalProgression ?: fallbackFraction(locator)).coerceIn(0.0, 1.0)
        val sectionPositions = positionsByHref[href].orEmpty()
        val position = locator.locations.position ?: 0
        val firstInSection = sectionPositions.firstOrNull()?.locations?.position ?: position
        val size = sectionBytes.getOrElse(index) { 0L }.toDouble()
        val pageInSection = if (sectionPositions.isEmpty()) 0 else (position - firstInSection + 1).coerceIn(1, sectionPositions.size)
        return RelocateEvent(
            cfi = encode(locator),
            fraction = fraction,
            href = locator.href.toString(),
            tocLabel = tocLabelByHref[href].orEmpty(),
            sectionIndex = index,
            sectionTotal = publication.readingOrder.size,
            remainingSectionBytes = size * (1 - inSection),
            remainingTotalBytes = totalBytes * (1 - fraction),
            locationCurrent = position,
            locationTotal = positions.size,
            pageLabel = if (isPdf && position > 0) position.toString() else "",
            pageInSection = pageInSection,
            pagesInSection = sectionPositions.size,
            bookPage = position,
            bookPages = positions.size,
        )
    }

    private fun fallbackFraction(locator: Locator): Double {
        val position = locator.locations.position ?: return 0.0
        return if (positions.isEmpty()) 0.0 else (position - 1).toDouble() / positions.size
    }

    /** What is stored as the reader's position: `pdf:<page>` for a PDF, `readium:<locator>` for anything else. */
    fun encode(locator: Locator): String =
        if (isPdf) PDF_PREFIX + (locator.locations.position ?: 1)
        else READIUM_PREFIX + locator.toJSON().toString()

    /** [stored] with its EPUB CFI added, for the server and for Foliate; unchanged when it has no CFI. [selector]: the first element on the page. */
    suspend fun withCfi(stored: String, selector: String?): String = withContext(Dispatchers.IO) {
        if (!stored.startsWith(READIUM_PREFIX)) return@withContext stored
        runCatching {
            val locator = Locator.fromJSON(JSONObject(stored.removePrefix(READIUM_PREFIX))) ?: return@withContext stored
            val cfi = EpubArchive(file).use { it.cfiFor(locator.href.toString(), selector, locator.locations.progression ?: 0.0) } ?: return@withContext stored
            encode(locator.copyWithLocations(otherLocations = locator.locations.otherLocations + ("cfi" to cfi)))
        }.getOrDefault(stored)
    }

    /** The place an EPUB CFI (from Foliate or Grimmory's web reader) points at; null when it does not fit this file. */
    private suspend fun fromCfi(cfi: String): Locator? = withContext(Dispatchers.IO) {
        runCatching {
            val target = parseCfi(cfi)?.let { parsed -> EpubArchive(file).use { it.resolve(parsed) } } ?: return@withContext null
            val link = Url.fromDecodedPath(target.href)?.let(publication::linkWithHref) ?: return@withContext null
            publication.locatorFromLink(link)?.copyWithLocations(
                progression = target.progression,
                otherLocations = target.cssSelector?.let { mapOf("cssSelector" to it) }.orEmpty(),
            )
        }.getOrNull()
    }

    /** The range CFI of characters [start] until [end] of the chapter [at] is in; null when it has none. */
    suspend fun cfiFor(at: Locator, start: Int, end: Int): String? = withContext(Dispatchers.IO) {
        runCatching { EpubArchive(file).use { it.cfiFor(TextSpan(at.href.toString(), start, end)) } }.getOrNull()
    }

    private val places = ConcurrentHashMap<String, Locator>()

    /** Where the highlights with these range CFIs are drawn. One that does not fit this file is left out. */
    suspend fun placesOf(cfis: List<String>): Map<String, Locator> = withContext(Dispatchers.IO) {
        val missing = cfis.filterNot(places::containsKey)
        if (missing.isNotEmpty() && !isPdf) runCatching {
            EpubArchive(file).use { epub -> for (cfi in missing) runCatching { placeOf(epub, cfi) }.getOrNull()?.let { places[cfi] = it } }
        }
        places.toMap()
    }

    private fun placeOf(epub: EpubArchive, cfi: String): Locator? {
        val quote = epub.spanOf(cfi)?.let { epub.quote(it) } ?: return null
        val link = Url.fromDecodedPath(quote.href)?.let(publication::linkWithHref) ?: return null
        return publication.locatorFromLink(link)
            ?.copyWithLocations(otherLocations = mapOf("cssSelector" to quote.cssSelector))
            ?.copy(text = Locator.Text(before = quote.before, highlight = quote.text, after = quote.after))
    }

    /** The locator for a stored position, or for [percent] (0..100) when there is no exact place to go to. */
    suspend fun decode(stored: String?, percent: Float): Locator? {
        if (stored != null) {
            when {
                stored.startsWith(PDF_PREFIX) -> stored.removePrefix(PDF_PREFIX).toIntOrNull()?.let { page -> return atPosition(page) }
                stored.startsWith(READIUM_PREFIX) -> runCatching { Locator.fromJSON(JSONObject(stored.removePrefix(READIUM_PREFIX))) }.getOrNull()?.let { return it }
                else -> fromCfi(stored)?.let { return it }
            }
        }
        return if (percent > 0f) atFraction(percent / 100.0) else null
    }

    fun atPosition(page: Int): Locator? = positions.getOrNull((page - 1).coerceIn(0, (positions.size - 1).coerceAtLeast(0)))

    suspend fun atFraction(fraction: Double): Locator? = publication.locateProgression(fraction.coerceIn(0.0, 1.0))

    fun linkFor(target: String): Link? {
        val url = Url(target) ?: return null
        return publication.linkWithHref(url)
    }

    /** The locator behind a [target]: a stored position (bookmark), a search hit, or a chapter from the contents list. */
    suspend fun locatorFor(target: String, percent: Float = 0f): Locator? =
        if (target.startsWith(PDF_PREFIX) || target.startsWith(READIUM_PREFIX) || target.startsWith("epubcfi(")) decode(target, percent)
        else runCatching { Locator.fromJSON(JSONObject(target)) }.getOrNull() ?: linkFor(target)?.let { publication.locatorFromLink(it) }

    fun close() = publication.close()
}
