package com.distribution.mobile

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.navigation.compose.rememberNavController
import com.distribution.mobile.core.*
import java.lang.reflect.Proxy
import org.junit.Rule
import org.junit.Test

class StoreClusterScreensTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val market = Store("s1", "Market Store", "Small", phoneNumber = "", latitude = 12.9, longitude = 77.6)
    private val river = market.copy(id = "s2", name = "River Store")

    private fun start(conflictingDefaults: Boolean) {
        val api = Proxy.newProxyInstance(Api::class.java.classLoader, arrayOf(Api::class.java)) { proxy, method, args ->
            when (method.name) {
                "equals" -> proxy === args?.firstOrNull()
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "Cluster test API"
                "users" -> Page(listOf(User("a", "Driver A"), User("b", "Driver B")), totalCount = 2)
                "stores" -> Page(listOf(market, river), totalCount = 2)
                "products" -> Page<Product>()
                "clusterOptions" -> Page(listOf(ClusterOption("n", "North"), ClusterOption("s", "South")), totalCount = 2)
                "allocationCluster" -> if (args?.firstOrNull() == "n")
                    AllocationCluster("n", "North", "a", listOf(market))
                else AllocationCluster("s", "South", if (conflictingDefaults) "b" else "a", listOf(market, river))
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

    @Test fun loadBothClustersUsesTheirSharedDefaultAndDeduplicatesStops() {
        start(conflictingDefaults = false)
        loadBoth()
        ui.onNodeWithText("Next").assertIsEnabled().performClick()
        ui.onNodeWithText("2 selected", substring = false).assertExists()
        ui.onNodeWithText("1. Market Store").assertExists()
        ui.onNodeWithText("2. River Store").assertExists()
    }

    @Test fun conflictingDefaultsRequireAnExecutiveChoice() {
        start(conflictingDefaults = true)
        loadBoth()
        ui.onNodeWithText("Choose the executive for this allocation.").assertExists()
        ui.onNodeWithText("Next").assertIsNotEnabled()
        ui.onNodeWithText("Driver B").performScrollTo().performClick()
        ui.onNodeWithText("Next").assertIsEnabled()
    }
}
