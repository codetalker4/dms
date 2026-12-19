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
import retrofit2.Response

class MapScreensTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private lateinit var restore: StateRestorationTester
    private lateinit var nav: NavHostController
    private val store = Store("s", "Market Street Store", "Small", "Market Street", "00000 00000", 12.97, 77.59)
    private fun start(manager: Boolean = true, missingEndpoint: Boolean = false) {
        val permissions = if (manager) listOf("allocations.read", "allocations.read_own", "allocations.update", "stores.read") else listOf("allocations.read_own")
        val api = Proxy.newProxyInstance(Api::class.java.classLoader, arrayOf(Api::class.java)) { proxy, method, args ->
            when (method.name) {
                "equals" -> proxy === args?.firstOrNull()
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "Map test API"
                "dispatchPoint" -> if (missingEndpoint) throw HttpFailure(404, Operation.DISPATCH_POINT, null, null, null)
                    else Response.success<DispatchPoint>(204, null)
                "stores" -> Page(listOf(store), totalCount = 1)
                "allocations", "myAllocations" -> Page<Allocation>()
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
        ui.onNodeWithText("My Deliveries").assertDoesNotExist()
        for ((label, path) in listOf("Stores" to "stores", "Allocations" to "allocations")) {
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

    @Test fun mapFailureLeavesStoreListVisible() {
        start(missingEndpoint = true)
        ui.onNodeWithText("Stores").performClick()
        ui.onNodeWithText("Market Street Store").assertIsDisplayed()
        ui.onNode(hasText("Couldn't load locations") and hasAnyAncestor(hasTestTag("map-preview"))).assertIsDisplayed()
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
}
