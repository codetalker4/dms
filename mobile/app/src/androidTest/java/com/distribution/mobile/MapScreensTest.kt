package com.distribution.mobile

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import com.distribution.mobile.core.*
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class MapScreensTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private lateinit var restore: StateRestorationTester
    private lateinit var nav: NavHostController
    private val store = Store("s", "Market Street Store", "Small", "Market Street", "00000 00000", 12.97, 77.59)
    private val north = DispatchPoint(2, "North Depot", 12.90, 77.60)
    private val south = DispatchPoint(3, "South Depot", 13.06, 77.60)
    private val first = AllocationStop(storeId = "s1", storeName = "Market Street Store", sequence = 1,
        items = emptyList(), latitude = 12.93, longitude = 77.60)
    private val second = first.copy(storeId = "s2", storeName = "River Store", sequence = 2, latitude = 13.03)
    private val routes = listOf(north, south).map { origin ->
        Allocation(origin.id.toString(), "test", "2026-12-22", "Assigned", stops = listOf(first, second),
            dispatchPointId = origin.id, dispatchOrigin = origin)
    }
    private fun start(manager: Boolean = true, hasRoutes: Boolean = false) {
        val deliveryPermissions = listOf("allocations.read_own", "deliveries.record_own")
        val permissions = if (manager) deliveryPermissions + listOf("allocations.read", "allocations.update", "stores.read")
            else deliveryPermissions
        val api = Proxy.newProxyInstance(Api::class.java.classLoader, arrayOf(Api::class.java)) { proxy, method, args ->
            when (method.name) {
                "equals" -> proxy === args?.firstOrNull()
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "Map test API"
                "stores" -> Page(listOf(store), totalCount = 1)
                "allocations", "myAllocations" -> Page(if (hasRoutes) routes else emptyList())
                "allocation", "myAllocation" -> routes.first { it.id == args?.firstOrNull() }
                "myFulfillment" -> Fulfillment(0, true, "Assigned",
                    stops = listOf(FulfillmentStop("s1", "Market Street Store", false, emptyList())),
                    receipt = emptyList(), activity = emptyList())
                "fulfillment" -> Fulfillment(3, true, "Assigned", readyForWarehouseAt = "2026-12-22T10:00:00Z",
                    stops = listOf(FulfillmentStop("s1", "Market Street Store", true, emptyList())),
                    receipt = emptyList(), activity = emptyList())
                "returnCatalog" -> Page<ReturnCatalogItem>()
                else -> error(method.name)
            }
        } as Api
        restore = StateRestorationTester(ui)
        restore.setContent {
            MaterialTheme {
                nav = rememberNavController()
                SignedInNavigation(api, User("test", "Demo User", permissions = permissions), nav, false, null) {}
            }
        }
    }
    private fun back() = ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
    private fun route(expected: String) = ui.runOnIdle { assertEquals(expected, nav.currentDestination?.route) }

    @Test fun listsOpenFromHomeAndBackReturnsDirectly() {
        start()
        for ((label, path) in listOf("Stores" to "stores", "Allocations" to "allocations", "My Deliveries" to "my-allocations")) {
            ui.onNodeWithText(label).performClick()
            ui.onNodeWithTag("map-preview").assertIsDisplayed()
            route(path)
            restore.emulateSavedInstanceStateRestore()
            route(path)
            ui.runOnIdle { assertEquals("home", nav.previousBackStackEntry?.destination?.route) }
            back()
            ui.onNodeWithText("Home").assertIsDisplayed()
        }
    }

    @Test fun managerCanOpenTheSameAssignmentForDeliveryAndWarehouseWork() {
        start(hasRoutes = true)
        ui.onNodeWithText("My Deliveries").performClick()
        ui.onNodeWithText("Pickup: North Depot").performScrollTo().performClick()
        route("my-allocations/{id}")
        ui.onNodeWithText("Navigate to pickup").assertExists()
        ui.onNodeWithText("Delivery and returns").performScrollTo().performClick()
        ui.onNodeWithText("Mark ready for warehouse").assertIsNotEnabled()
        ui.onNodeWithText("Record delivery").performScrollTo().performClick()
        route("my-allocations/{id}/fulfillment/{stopId}/delivery")
        ui.onNodeWithText("Confirm delivery").assertExists()
        back()
        ui.onNodeWithText("Record return").performScrollTo().performClick()
        route("my-allocations/{id}/fulfillment/{stopId}/returns")
        ui.onNodeWithText("Record return pickup").assertExists()
        back()
        back()
        back()
        back()

        ui.onNodeWithText("Allocations").performClick()
        ui.onNodeWithText("Pickup: North Depot").performScrollTo().performClick()
        route("allocation/{id}")
        ui.onNodeWithText("Delivery and warehouse").performScrollTo().performClick()
        ui.onNodeWithText("Reconcile warehouse receipt").assertExists()
        ui.onNodeWithText("Correct delivery").performScrollTo().performClick()
        route("allocation/{id}/fulfillment/{stopId}/delivery")
        ui.onNodeWithText("Save correction").assertExists()
    }

    @Test fun bothExpandActionsDismissToSameListAndFilters() {
        start()
        ui.onNodeWithText("Stores").performClick()
        ui.onNode(hasText("Small") and isSelectable()).performClick()
        for (description in listOf("Stores map. Double tap to expand", "Expand map")) {
            ui.onNodeWithContentDescription(description).performClick()
            ui.onNodeWithText("Stores map").assertIsDisplayed()
            ui.onNodeWithText("Expand").assertDoesNotExist()
            ui.onNodeWithContentDescription("Close map").performClick()
            ui.onNodeWithContentDescription("Expand map").assertIsDisplayed()
            ui.onNode(hasText("Small") and isSelectable()).assertIsSelected()
        }
        ui.onNodeWithContentDescription("Expand map").performClick()
        restore.emulateSavedInstanceStateRestore()
        ui.onNodeWithText("Stores map").assertDoesNotExist()
        ui.onNodeWithText("Dispatch Point not set").assertIsDisplayed()
        ui.onNodeWithText("Set").assertIsDisplayed()
    }

    @Test fun storesWithoutADispatchPointStillShowTheirMapAndList() {
        start()
        ui.onNodeWithText("Stores").performClick()
        ui.onNodeWithText("Market Street Store").assertIsDisplayed()
        ui.onNodeWithText("Dispatch Point not set").assertIsDisplayed()
        ui.onNodeWithText("This item is no longer available.").assertDoesNotExist()
    }

    @Test fun executiveSeesCleanEmptyStateAndLowerMap() {
        start(manager = false)
        ui.onNodeWithText("My Deliveries").performClick()
        route("my-allocations")
        ui.onNodeWithText("No deliveries assigned").assertIsDisplayed()
        ui.onNodeWithText("No locations to show").assertIsDisplayed()
        ui.onNodeWithText("Set").assertDoesNotExist()
        val card = ui.onNodeWithTag("map-preview").fetchSemanticsNode().boundsInRoot
        val screen = ui.onRoot().fetchSemanticsNode().boundsInRoot
        assertTrue(card.top >= screen.height * 0.5f)
        assertTrue(card.bottom < screen.bottom)
        back()
        ui.onNodeWithText("Home").assertIsDisplayed()
    }

    @Test fun eachDeliveryUsesItsOwnPickupLocationAndStopOrder() {
        start(manager = false, hasRoutes = true)
        ui.onNodeWithText("My Deliveries").performClick()
        for ((origin, closest) in listOf(north to first, south to second)) {
            ui.onNodeWithText("Pickup: ${origin.name}").performScrollTo().performClick()
            ui.onNodeWithText("Suggested order by distance from ${origin.name}").assertExists()
            ui.onNodeWithText("Open in Google Maps").assertExists()
            ui.onNodeWithText("1. ${closest.storeName} ·", substring = true).assertExists()
            val ordered = DeliveryRoutes.ordered(origin.pin(), listOf(first.pin()!!, second.pin()!!))
            val url = DeliveryRoutes.url(DeliveryRoutes.legs(origin.pin(), ordered, 4).single())
            assertEquals(origin.latitude, url.getQueryParameter("origin")!!.substringBefore(",").toDouble(), 1e-9)
            assertEquals(closest.latitude, url.getQueryParameter("waypoints")!!.substringBefore(",").toDouble())
            back()
        }
    }
}
