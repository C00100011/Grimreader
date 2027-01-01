package com.vdelaar.mylibby.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextAppsTest {
    private fun app(pkg: String, action: String, activity: String = "Main") = TextApp(pkg, activity, pkg, action)

    @Test fun translatorsComeBeforeDictionariesAndEachAppIsListedOnce() {
        val r = groupTextApps(
            translators = listOf(app("google", "T"), app("deepl", "T"), app("deepl", "T", "Second")),
            dictionaries = listOf(app("notadict", "D"), app("goldendict", "D"), app("deepl", "D")),
            processText = listOf(app("notadict", "P"), app("trakt", "P"), app("deepl", "P"), app("chatgpt", "P"), app("me", "P")),
            self = "me",
        )
        assertEquals(listOf("deepl" to "T", "google" to "T", "goldendict" to "D", "notadict" to "D"), r.main.map { it.packageName to it.action })
        assertEquals("Main", r.main.first().activity)
        assertEquals(listOf("chatgpt", "trakt"), r.other.map { it.packageName })
    }

    @Test fun withoutTranslatorsTheOtherAppsAreStillOffered() {
        val r = groupTextApps(emptyList(), emptyList(), listOf(app("trakt", "P")), self = "me")
        assertTrue(r.main.isEmpty())
        assertEquals(listOf("trakt"), r.other.map { it.packageName })
    }

    @Test fun lineBreaksOfTheBooksSourceAreNotSentAlong() {
        assertEquals("to look up a word", singleLine("  to look\n      up a\tword \n"))
        assertEquals(null, singleLine(" \n "))
        assertEquals(null, singleLine(null))
    }
}
