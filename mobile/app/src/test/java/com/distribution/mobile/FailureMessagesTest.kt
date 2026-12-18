package com.distribution.mobile

import com.distribution.mobile.core.*
import kotlinx.coroutines.CancellationException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import java.net.ConnectException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLHandshakeException

class FailureMessagesTest {
    private val messages = FailureMessages({ id, _ -> id.toString() }, { true })

    @Test fun distinguishes_login_failures() {
        assertEquals("unreachable", messages.describe(ConnectException(), Operation.SIGN_IN).code)
        assertEquals("tls", messages.describe(SSLHandshakeException("private detail"), Operation.SIGN_IN).code)
        assertEquals("session_storage", messages.describe(SessionStorageFailure(), Operation.SIGN_IN).code)
        assertEquals("credentials_rejected",
            messages.describe(HttpFailure(401, Operation.SIGN_IN, null, null, null)).code)
        assertEquals("sign_in_required",
            messages.describe(HttpFailure(401, Operation.SESSION, null, null, null)).code)
    }

    @Test fun timeout_after_a_stock_write_is_an_unconfirmed_change() {
        assertEquals("write_unconfirmed",
            messages.describe(ConnectionFailure(Operation.STOCK, SocketTimeoutException(), writeSent = true)).code)
        assertEquals("timeout",
            messages.describe(ConnectionFailure(Operation.STOCK, SocketTimeoutException())).code)
    }

    @Test fun handles_proxy_html_and_preserves_rate_limit_details() {
        val proxy = HttpException(Response.error<Unit>(502, "<html>private proxy details</html>".toResponseBody("text/html".toMediaType())))
        val failure = messages.describe(proxy, Operation.SIGN_IN)
        assertEquals("service_unavailable", failure.code)
        assertFalse(failure.message.contains("proxy details"))
        assertEquals(20, messages.describe(HttpFailure(429, Operation.SIGN_IN, null, null, 20)).retryAfterSeconds)
    }

    @Test(expected = CancellationException::class)
    fun cancellation_does_not_become_a_user_error() {
        messages.describe(CancellationException())
    }
}
