package com.vdelaar.mylibby.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EpubCfiTest {
    @Test fun aFoliatePositionIsItsOwnCfi() = assertEquals("epubcfi(/6/4!/4/2)", epubCfi("epubcfi(/6/4!/4/2)"))

    @Test fun aReadiumPositionCarriesItsCfi() = assertEquals(
        "epubcfi(/6/4!/4/2)",
        epubCfi("""readium:{"href":"c2.xhtml","type":"text/html","locations":{"progression":0.5,"cfi":"epubcfi(/6/4!/4/2)"}}"""),
    )

    @Test fun positionsWithoutACfiHaveNone() {
        assertNull(epubCfi(null))
        assertNull(epubCfi("pdf:12"))
        assertNull(epubCfi("""readium:{"href":"c2.xhtml","type":"text/html","locations":{"progression":0.5}}"""))
        assertNull(epubCfi("readium:not json"))
        assertNull(epubCfi("chapter2.xhtml#part"))
    }
}
