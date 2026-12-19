package com.distribution.mobile

import com.distribution.mobile.core.*
import org.junit.Assert.assertEquals
import org.junit.Test

class MapErrorsTest {
    @Test fun collectionAndDetailMessages() {
        val cases = listOf(
            Triple(403, false, "You don't have access to this."),
            Triple(404, false, "Couldn't load data. Try again."),
            Triple(404, true, "This item is no longer available."),
            Triple(503, false, "Something went wrong on our side. Try again."),
            Triple(409, true, "Insufficient stock")
        )
        cases.forEach { (status, detail, expected) ->
            assertEquals(expected, regionMessage(AppFailure("http", Operation.ALLOCATIONS, "Insufficient stock", status), detail))
        }
        assertEquals("Can't reach the server. Check your connection.",
            regionMessage(AppFailure("timeout", Operation.STORES, "")))
    }
}
