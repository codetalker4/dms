package com.distribution.mobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.distribution.mobile.core.DeliveryCatalogItem
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneId

class FeatureFormattingTest {
    @Test fun localDateUsesDeviceClockStyleAndOmitsTheCurrentYear() {
        val zone = ZoneId.of("Asia/Kolkata")
        val now = Instant.parse("2026-12-25T00:00:00Z")
        assertEquals("18 Dec, 21:56", shortTime("2026-12-18T16:26:09Z", true, zone, now))
        assertEquals("18 Dec 2025, 9:56 PM", shortTime("2025-12-18T16:26:09Z", false, zone, now))
    }

    @Test fun moneyAndSignedChangesKeepPrecisionAndIndianGrouping() {
        assertEquals("₹1,18,000.00", reportMoney("118000"))
        assertEquals("−24", signed(BigDecimal("-24")))
        assertEquals("+₹1.70", signed(BigDecimal("1.7"), ::reportMoney))
        assertEquals("0", signed(BigDecimal.ZERO))
    }

    @Test fun draftChecksStockAndTheServerQuotedPriceBand() {
        val product = DeliveryCatalogItem("sku", "TEA", "Tea", "box", availableQuantity = 4,
            defaultPrice = "100.00", suggestedPrice = "95.00", minPrice = "80.00", maxPrice = "110.00")
        val line = DeliveryDraftLine(product, quantity = "3")
        assertTrue(line.valid())
        assertEquals(BigDecimal("285.00"), line.total())
        assertFalse(line.copy(quantity = "5").valid())
        assertFalse(line.copy(price = "79.99").valid())
    }
}
