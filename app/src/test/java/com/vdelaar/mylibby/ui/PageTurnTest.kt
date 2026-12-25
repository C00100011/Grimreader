package com.vdelaar.mylibby.ui

import com.vdelaar.mylibby.ui.reader.readium.curl.curlSupported
import com.vdelaar.mylibby.ui.reader.readium.curl.pageCount
import com.vdelaar.mylibby.ui.reader.readium.curl.pageIndex
import com.vdelaar.mylibby.ui.reader.readium.curl.parseColumns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which layouts can curl, and which pages the curl takes pictures of. */
class PageTurnTest {
    @Test fun onlyOneColumnOfPaginatedLeftToRightTextCurls() {
        assertTrue(curlSupported(scroll = false, rtl = false, verticalText = false, columns = 1))
        assertFalse(curlSupported(scroll = true, rtl = false, verticalText = false, columns = 1))
        assertFalse(curlSupported(scroll = false, rtl = true, verticalText = false, columns = 1))
        assertFalse(curlSupported(scroll = false, rtl = false, verticalText = true, columns = 1))
        assertFalse(curlSupported(scroll = false, rtl = false, verticalText = false, columns = 2))
        assertFalse("not known yet", curlSupported(scroll = false, rtl = false, verticalText = false, columns = 0))
    }

    @Test fun columnsComeAsAJsonStringOrBare() {
        assertEquals(1, parseColumns("\"1\""))
        assertEquals(2, parseColumns("2"))
        listOf(null, "null", "\"auto\"", "garbage").forEach { assertEquals(0, parseColumns(it)) }
    }

    @Test fun pagesRoundLikeReadium() {
        assertEquals(2, pageIndex(2159, 1080))
        assertEquals(1, pageIndex(1080, 1080))
        assertEquals(3, pageCount(3239, 1080))
        assertEquals(3, pageCount(3779, 1080))
        assertEquals(4, pageCount(3780, 1080))
    }
}
