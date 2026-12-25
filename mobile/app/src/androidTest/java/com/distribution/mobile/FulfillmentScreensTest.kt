package com.distribution.mobile

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.navigation.compose.rememberNavController
import com.distribution.mobile.core.*
import java.lang.reflect.Proxy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.RequestBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import retrofit2.Response

class FulfillmentScreensTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private var submitted: String? = null
    private val stop = FulfillmentStop("stop", "Market Store", false, listOf(
        VehicleItem("a", "SKU-A", "Tea", 10, null, 15, "20.00"),
        VehicleItem("b", "SKU-B", "Coffee", 0, null, 4, "65.00")
    ))

    private fun start(page: FulfillmentPage, role: List<String>, fulfillment: Fulfillment) {
        val api = Proxy.newProxyInstance(Api::class.java.classLoader, arrayOf(Api::class.java)) { proxy, method, args ->
            when (method.name) {
                "equals" -> proxy === args?.firstOrNull()
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "Fulfillment test API"
                "fulfillment", "myFulfillment" -> fulfillment
                "returnCatalog" -> Page(listOf(ReturnCatalogItem("a", "SKU-A", "Tea"),
                    ReturnCatalogItem("c", "SKU-C", "Biscuits")), totalCount = 2)
                "confirmDelivery", "receiveFulfillment", "recordPickup" -> {
                    submitted = Buffer().apply { (args!![args.size - 2] as RequestBody).writeTo(this) }.readUtf8()
                    Response.success<Unit>(204, null)
                }
                else -> error(method.name)
            }
        } as Api
        ui.setContent {
            MaterialTheme {
                FulfillmentScreen(api, User("u", permissions = role), rememberNavController(), "allocation",
                    own = page != FulfillmentPage.Receipt, page = page, stopId = stop.stopId)
            }
        }
    }

    @Test fun driverCanConfirmAnAddedSkuWithItsQuotedPrice() {
        start(FulfillmentPage.Delivery, listOf("deliveries.record_own"),
            Fulfillment(3, true, "Assigned", stops = listOf(stop), receipt = emptyList(), activity = emptyList()))
        ui.onNodeWithText("Add SKU from vehicle").performScrollTo().performClick()
        ui.onNodeWithText("SKU-B · Coffee · 4 available").performScrollTo().performClick()
        ui.onNodeWithText("0 allocated · 4 available on vehicle · ₹65.00 per unit").assertExists()
        ui.onNodeWithText("Confirm delivery").performScrollTo().performClick()
        ui.runOnIdle {
            val request = Json.parseToJsonElement(submitted!!).jsonObject
            assertEquals("3", request["revision"].toString())
            val extra = request["items"]!!.jsonArray.single { it.jsonObject["productId"].toString() == "\"b\"" }.jsonObject
            assertEquals("1", extra["quantity"].toString())
            assertEquals(65.0, extra["unitPrice"].toString().toDouble(), 0.0)
        }
    }

    @Test fun driverCanRecordCurrentAndOlderSkusInOnePickup() {
        start(FulfillmentPage.Returns, listOf("deliveries.record_own"),
            Fulfillment(3, true, "Assigned", stops = listOf(stop), receipt = emptyList(), activity = emptyList()))
        val tea = ui.onNodeWithText("Add SKU-A · Tea")
        ui.waitUntil(5_000) { ui.onAllNodesWithText("Add SKU-A · Tea").fetchSemanticsNodes().isNotEmpty() }
        tea.performScrollTo().performClick()
        ui.onNodeWithText("Add return SKU").performScrollTo().performClick()
        ui.waitUntil(5_000) { ui.onAllNodesWithText("Add SKU-C · Biscuits").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Add SKU-C · Biscuits").performScrollTo().performClick()
        ui.onAllNodesWithText("Damaged")[1].performScrollTo().performClick()
        ui.onNodeWithText("Record return pickup").performScrollTo().performClick()
        ui.runOnIdle {
            val items = Json.parseToJsonElement(submitted!!).jsonObject["items"]!!.jsonArray.map { it.jsonObject }
            assertEquals(listOf("\"a\"", "\"c\""), items.map { it["productId"].toString() })
            assertEquals(listOf("\"Sellable\"", "\"Damaged\""), items.map { it["condition"].toString() })
        }
    }

    @Test fun warehouseRequiresExplicitConfirmationAndCountsDamagedSeparately() {
        val receipt = ExpectedReceipt("return-a", "CustomerReturn", "stop", 2, "Sellable",
            "SKU-A", "Tea", "Market Store")
        start(FulfillmentPage.Receipt, listOf("allocations.read", "allocations.update"),
            Fulfillment(4, true, "Assigned", readyForWarehouseAt = "2026-12-19T10:00:00Z",
                stops = listOf(stop), receipt = listOf(receipt), activity = emptyList()))
        ui.onNodeWithText("Confirm receipt and close").assertIsNotEnabled()
        ui.onNode(hasSetTextAction() and hasText("Sellable received")).performScrollTo().performTextReplacement("1")
        ui.onNode(hasSetTextAction() and hasText("Damaged received")).performScrollTo().performTextReplacement("1")
        ui.onNode(isToggleable()).performScrollTo().performClick()
        ui.onNodeWithText("Confirm receipt and close").performScrollTo().performClick()
        ui.runOnIdle {
            val item = Json.parseToJsonElement(submitted!!).jsonObject["items"]!!.jsonArray.single().jsonObject
            assertEquals("1", item["sellable"].toString())
            assertEquals("1", item["damaged"].toString())
        }
    }
}
