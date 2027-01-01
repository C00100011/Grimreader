package com.vdelaar.mylibby.core

import com.vdelaar.mylibby.core.network.refreshRejected
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import java.io.IOException

class RefreshRejectedTest {

    private fun http(code: Int, type: String = "application/json") =
        HttpException(Response.error<Unit>(code, "".toResponseBody(type.toMediaType())))

    @Test fun `only Grimmory refusing the token ends the sign-in`() {
        assertTrue(refreshRejected(http(401)))
    }

    @Test fun `a failure that can pass keeps the sign-in`() {
        assertFalse(refreshRejected(IOException("timeout")))
        assertFalse(refreshRejected(kotlinx.serialization.SerializationException("a login page with status 200")))
        for (code in listOf(403, 429, 500, 502, 503)) assertFalse("HTTP $code", refreshRejected(http(code)))
        assertFalse(refreshRejected(http(401, "text/html")))
    }
}
