package com.vdelaar.mylibby.ui.reader.readium

import com.vdelaar.mylibby.tts.TtsSegment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.readium.r2.shared.ExperimentalReadiumApi
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.services.content.Content
import org.readium.r2.shared.publication.services.content.TextContentTokenizer
import org.readium.r2.shared.publication.services.content.content
import org.readium.r2.shared.util.tokenizer.TextUnit

/**
 * Hands out the book's text for reading aloud, one paragraph at a time and split into sentences, from [start] on.
 * What foliate's tts.js does for the Foliate reader. Not thread-safe: one call at a time.
 */
@OptIn(ExperimentalReadiumApi::class)
class ReadiumTts(publication: Publication, start: Locator?) {
    private class Block(val id: Int, val sentences: List<Content.TextElement.Segment>)

    private val tokenizer = TextContentTokenizer(publication.metadata.language, TextUnit.Sentence)
    private val content = publication.content(start)

    // One iterator per direction, because an iterator that turns around gives the same paragraph again.
    private val after = content?.iterator()
    private val before = content?.iterator()

    private val blocks = ArrayDeque<Block>()
    private var current = -1
    private var sentence = 0
    private var lastId = 0

    /** The next paragraph, or null at the end of the book. */
    suspend fun next(): List<TtsSegment>? {
        if (current == blocks.lastIndex) blocks.addLast(load { after?.nextOrNull() } ?: return null)
        current++
        sentence = 0
        return currentFrom(0)
    }

    /** The previous paragraph, or the first one again at the start of the book. */
    suspend fun previous(): List<TtsSegment>? {
        if (current < 0) return next()
        if (current == 0) load { before?.previousOrNull() }?.let { blocks.addFirst(it); current++ }
        current = (current - 1).coerceAtLeast(0)
        sentence = 0
        return currentFrom(0)
    }

    /** The current paragraph, from the sentence that was being read. */
    suspend fun resume(): List<TtsSegment>? = if (current < 0) next() else currentFrom(sentence)

    /** Remembers that the sentence [mark] is being read, and returns where it is in the book. */
    fun onStarted(mark: String): Locator? {
        val (id, index) = mark.split(':').mapNotNull { it.toIntOrNull() }.takeIf { it.size == 2 } ?: return null
        val at = blocks.indexOfFirst { it.id == id }
        val segment = blocks.getOrNull(at)?.sentences?.getOrNull(index) ?: return null
        // The next paragraph is asked for while the last sentence of this one still plays.
        if (at == current) sentence = index
        return segment.locator
    }

    private fun currentFrom(first: Int): List<TtsSegment> {
        val block = blocks[current]
        return block.sentences.mapIndexed { i, s -> TtsSegment("${block.id}:$i", s.text.replace(Regex("\\s+"), " ").trim()) }.drop(first)
    }

    private suspend fun load(step: suspend () -> Content.Element?): Block? = withContext(Dispatchers.Default) {
        while (true) {
            val element = step() ?: return@withContext null
            val sentences = tokenizer.tokenize(element).filterIsInstance<Content.TextElement>().flatMap { it.segments }.filter { it.text.isNotBlank() }
            if (sentences.isNotEmpty()) return@withContext Block(lastId++, sentences)
        }
        @Suppress("UNREACHABLE_CODE") null
    }
}
