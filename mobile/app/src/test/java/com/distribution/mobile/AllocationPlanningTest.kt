package com.distribution.mobile

import com.distribution.mobile.core.MoneySerializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class AllocationPlanningTest {
    @Test fun stockIsSummedAcrossDifferentStoreStops() {
        val lines = listOf(PlannedQuantity("sku-a", 3), PlannedQuantity("sku-b", 2), PlannedQuantity("sku-a", 4))
        assertEquals(mapOf("sku-a" to 7, "sku-b" to 2), AllocationPlanning.totals(lines))
        assertEquals(mapOf("sku-a" to 7), AllocationPlanning.shortfalls(lines, mapOf("sku-a" to 5, "sku-b" to 2)))
    }

    @Test fun moneyUsesJsonDecimalNumberWithoutFloatingPointConversion() {
        val encoded = Json.encodeToString(MoneySerializer, "118.25")
        assertEquals("118.25", encoded)
        assertEquals("118.25", Json.decodeFromString(MoneySerializer, encoded))
    }
}
