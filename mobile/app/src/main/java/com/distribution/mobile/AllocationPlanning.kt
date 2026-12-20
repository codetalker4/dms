package com.distribution.mobile

data class PlannedQuantity(val productId: String, val quantity: Int)

/** Totals one SKU across every store stop before submitting an allocation. */
object AllocationPlanning {
    fun totals(lines: Iterable<PlannedQuantity>): Map<String, Int> =
        lines.groupBy { it.productId }.mapValues { (_, rows) -> rows.sumOf { it.quantity } }

    fun shortfalls(lines: Iterable<PlannedQuantity>, available: Map<String, Int>): Map<String, Int> =
        totals(lines).filter { (id, requested) -> requested > available.getOrDefault(id, 0) }
    fun sharedExecutive(defaults: List<String?>, active: Set<String>): String? =
        defaults.distinct().singleOrNull()?.takeIf { it in active }

    fun <T> mergeStops(existing: List<T>, incoming: List<T>, id: (T) -> String, merge: (T, T) -> T): List<T> {
        val byId = existing.associateByTo(linkedMapOf(), id)
        incoming.forEach { added ->
            val key = id(added)
            byId[key] = byId[key]?.let { merge(it, added) } ?: added
        }
        return byId.values.toList()
    }
}
