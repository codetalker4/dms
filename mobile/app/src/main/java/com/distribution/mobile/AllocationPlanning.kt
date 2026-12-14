package com.distribution.mobile

data class PlannedQuantity(val productId: String, val quantity: Int)

/** Totals one SKU across every store stop before submitting an allocation. */
object AllocationPlanning {
    fun totals(lines: Iterable<PlannedQuantity>): Map<String, Int> =
        lines.groupBy { it.productId }.mapValues { (_, rows) -> rows.sumOf { it.quantity } }

    fun shortfalls(lines: Iterable<PlannedQuantity>, available: Map<String, Int>): Map<String, Int> =
        totals(lines).filter { (id, requested) -> requested > available.getOrDefault(id, 0) }
}
