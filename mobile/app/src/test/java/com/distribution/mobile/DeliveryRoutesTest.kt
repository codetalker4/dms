package com.distribution.mobile

import org.junit.Assert.assertEquals
import org.junit.Test

class DeliveryRoutesTest {
    private val origin = MapPin("dispatch", "Dispatch Point", 12.0, 77.0)

    @Test fun orders_all_stores_by_distance() {
        val far = MapPin("far", "Far", 13.0, 77.0)
        val near = MapPin("near", "Near", 12.1, 77.0)
        assertEquals(listOf("near", "far"), DeliveryRoutes.ordered(origin, listOf(far, near)).map { it.id })
    }

    @Test fun legs_include_every_store_and_join_at_previous_destination() {
        val stores = (1..11).map { MapPin(it.toString(), "Store $it", 12.0 + it / 100.0, 77.0) }
        val legs = DeliveryRoutes.legs(origin, stores, 10)
        assertEquals(2, legs.size)
        assertEquals(stores.map { it.id }, legs.flatMap { it.drop(1) }.map { it.id })
        assertEquals(legs[0].last(), legs[1].first())
    }
}
