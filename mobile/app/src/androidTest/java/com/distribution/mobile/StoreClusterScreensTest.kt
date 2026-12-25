package com.distribution.mobile

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.navigation.compose.rememberNavController
import com.distribution.mobile.core.*
import java.lang.reflect.Proxy
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response

class StoreClusterScreensTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val market = Store("s1", "Market Store", "Small", phoneNumber = "", latitude = 12.9, longitude = 77.6)
    private val river = market.copy(id = "s2", name = "River Store")
    private val point = DispatchPoint(2, "North Depot", 12.94, 77.60)
    private var importPoint: Int? = null

    private fun start(conflictingDefaults: Boolean, multi: Boolean = false, legacyServer: Boolean = false) {
        val api = Proxy.newProxyInstance(Api::class.java.classLoader, arrayOf(Api::class.java)) { proxy, method, args ->
            when (method.name) {
                "equals" -> proxy === args?.firstOrNull()
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "Cluster test API"
                "dispatchNetwork" -> if (legacyServer) throw HttpException(Response.error<DispatchNetwork>(404, "{}".toResponseBody()))
                    else DispatchNetwork(points = listOf(point), multiPointEnabled = multi)
                "dispatchPoint" -> Response.success<DispatchPoint>(204, null)
                "users" -> {
                    assertEquals(true, args?.get(2))
                    Page(listOf(User("a", "Manager A", roles = listOf("Manager")),
                        User("b", "Driver B", roles = listOf("DeliveryExecutive"))), totalCount = 2)
                }
                "stores" -> Page(if (multi) listOf(
                    market.copy(clusterId = "n", dispatchOrigin = point),
                    river.copy(clusterId = "s", dispatchOrigin = point.copy(id = 3))
                ) else listOf(market, river), totalCount = 2)
                "products" -> Page<Product>()
                "clusterOptions" -> if (args?.get(2) == point.id)
                    Page(listOf(ClusterOption("n", "North", point.id)), totalCount = 1)
                else Page(listOf(ClusterOption("n", "North"), ClusterOption("s", "South")), totalCount = 2)
                "allocationCluster" -> {
                    importPoint = args?.get(1) as Int?
                    if (args?.firstOrNull() == "n")
                        AllocationCluster("n", "North", "a", listOf(
                            if (multi) market.copy(clusterId = "n", dispatchOrigin = point) else market
                        ))
                    else AllocationCluster("s", "South", if (conflictingDefaults) "b" else "a", listOf(market, river))
                }
                else -> error(method.name)
            }
        } as Api
        ui.setContent {
            MaterialTheme { AllocationWizard(api, rememberNavController()) }
        }
    }

    private fun loadBoth() {
        ui.onNodeWithText("Load from clusters").performClick()
        ui.onNodeWithText("North").performScrollTo().performClick()
        ui.onNodeWithText("South").performScrollTo().performClick()
        ui.onNodeWithText("Load 2 selected").performClick()
    }

    @Test fun loadBothClustersUsesTheirSharedManagerDefaultAndDeduplicatesStops() {
        start(conflictingDefaults = false)
        loadBoth()
        ui.onNodeWithText("Next").assertIsEnabled().performClick()
        ui.onNodeWithText("2 selected", substring = false).assertExists()
        ui.onNodeWithText("1. Market Store").assertExists()
        ui.onNodeWithText("2. River Store").assertExists()
    }

    @Test fun conflictingDefaultsRequireAnAssigneeChoice() {
        start(conflictingDefaults = true, legacyServer = true)
        loadBoth()
        ui.onNodeWithText("Choose the assignee for this allocation.").assertExists()
        ui.onNodeWithText("Next").assertIsNotEnabled()
        ui.onNodeWithText("Manager A").performScrollTo().performClick()
        ui.onNodeWithText("Next").assertIsEnabled()
    }

    @Test fun selectedDispatchPointLimitsClusterImportsAndManualStores() {
        start(conflictingDefaults = false, multi = true)
        ui.onNodeWithText("Load from clusters").assertIsNotEnabled()
        ui.onNodeWithText("Choose dispatch point").performClick()
        ui.onNodeWithText(point.name).performClick()
        ui.onNodeWithText("Load from clusters").performClick()
        ui.onNodeWithText("South").assertDoesNotExist()
        ui.onNodeWithText("North").performClick()
        ui.onNodeWithText("Load 1 selected").performClick()
        ui.onNodeWithText("Next").assertIsEnabled().performClick()
        ui.onNodeWithText("1. Market Store").assertExists()
        ui.onNodeWithText("Add River Store", substring = true).assertDoesNotExist()
        ui.runOnIdle { assertEquals(point.id, importPoint) }
    }
}
