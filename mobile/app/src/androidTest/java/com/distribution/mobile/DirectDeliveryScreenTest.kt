package com.distribution.mobile

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.navigation.compose.rememberNavController
import com.distribution.mobile.core.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import java.lang.reflect.Proxy

class DirectDeliveryScreenTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun submissionShortfallKeepsTheDraftAndShowsAvailableStock() {
        val catalog = DeliveryCatalogItem("tea", "TEA", "Tea", "box", availableQuantity = 8,
            defaultPrice = "100", suggestedPrice = "90", minPrice = "80", maxPrice = "110")
        val store = Store("shop", "Market Store", "Small", phoneNumber = "9999999999", latitude = 12.9, longitude = 77.6)
        val api = Proxy.newProxyInstance(Api::class.java.classLoader, arrayOf(Api::class.java)) { proxy, method, args ->
            when (method.name) {
                "equals" -> proxy === args?.firstOrNull()
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "Direct delivery test API"
                "store" -> store
                "deliveryCatalog" -> Page(listOf(catalog), totalCount = 1)
                "myStoreDeliveries" -> Page<DirectDelivery>()
                "createDirectDelivery" -> {
                    val input = args?.get(1) as DirectDeliveryInput
                    assertEquals(3, input.items.single().quantity)
                    assertEquals("90", input.items.single().unitPrice)
                    throw HttpException(Response.error<DirectDelivery>(409,
                        """{"code":"insufficient_stock","shortfalls":[{"sku":"TEA","requested":3,"available":2}]}""".toResponseBody()))
                }
                else -> error(method.name)
            }
        } as Api
        ui.setContent {
            MaterialTheme {
                val context = LocalContext.current
                val vm = androidx.compose.runtime.remember { DirectDeliveryViewModel(api, GpsCapture(context), SavedStateHandle()) }
                RecordDirectDelivery(api, User("manager", permissions = listOf("deliveries.create", "deliveries.override_price")),
                    rememberNavController(), store.id, vm)
            }
        }
        ui.waitUntil(5_000) { ui.onAllNodesWithText("Add").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Add").performClick()
        ui.onNode(hasSetTextAction() and hasText("Quantity")).performTextReplacement("3")
        ui.onNodeWithText("Submit delivery").performClick()
        ui.onNodeWithText("Confirm delivery").performClick()
        ui.waitUntil(5_000) { ui.onAllNodesWithText("Only 2 available").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Only 2 available").assertExists()
        ui.onNodeWithText("Submit delivery").assertIsNotEnabled()
    }
}
