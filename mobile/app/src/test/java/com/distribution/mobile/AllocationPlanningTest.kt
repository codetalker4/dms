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

    @Test fun sharedExecutiveRequiresAnActiveCommonDefault() {
        assertEquals("a", AllocationPlanning.sharedExecutive(listOf("a", "a"), setOf("a", "b")))
        assertEquals(null, AllocationPlanning.sharedExecutive(listOf("a", "b"), setOf("a", "b")))
        assertEquals(null, AllocationPlanning.sharedExecutive(listOf("a", null), setOf("a")))
        assertEquals(null, AllocationPlanning.sharedExecutive(listOf("a"), setOf("b")))
    }

    @Test fun importingDeduplicatesStoresAndKeepsEnteredLinesAndOrder() {
        data class Stop(val id: String, val quantity: Int = 0, val price: String = "", val cluster: String? = null)
        val existing = listOf(Stop("b", 8, "22.50"), Stop("a", 4, "11.00", "north"))
        val imported = listOf(Stop("a", cluster = "south"), Stop("b", cluster = "south"),
            Stop("c", cluster = "south"), Stop("c", cluster = "south"))
        val result = AllocationPlanning.mergeStops(existing, imported, Stop::id) { first, next ->
            if (first.cluster == null) first.copy(cluster = next.cluster) else first
        }
        assertEquals(listOf(Stop("b", 8, "22.50", "south"), existing.last(), Stop("c", cluster = "south")), result)
    }
}
