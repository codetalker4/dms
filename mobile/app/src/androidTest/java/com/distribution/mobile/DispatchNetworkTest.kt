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

class DispatchNetworkTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun oldServerShowsTheUpgradeMessageAndLegacyEditor() {
        val legacy = DispatchPoint(name = "Dispatch Point", latitude = 12.94, longitude = 77.60)
        val api = Proxy.newProxyInstance(Api::class.java.classLoader, arrayOf(Api::class.java)) { proxy, method, args ->
            when (method.name) {
                "equals" -> proxy === args?.firstOrNull()
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "Legacy server test API"
                "dispatchNetwork" -> throw HttpException(Response.error<DispatchNetwork>(404, "{}".toResponseBody()))
                "dispatchPoint" -> Response.success(legacy)
                else -> error(method.name)
            }
        } as Api
        ui.setContent { MaterialTheme { DispatchNetworkScreen(api, rememberNavController()) } }
        ui.onNodeWithText("Update the server to set the Factory and manage multiple dispatch points.").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Edit legacy dispatch location").assertExists()
        ui.onNodeWithText("Set Factory location").assertDoesNotExist()
        ui.onNodeWithText("Dispatch Point", substring = false).assertExists()
    }

    @Test fun managerReviewsThePreviousDispatchPointBeforeMovingClusters() {
        val depot = DispatchPoint(2, "North Depot", 12.94, 77.60)
        var cluster = ClusterOption("c", "Market Cluster", 3, "South Depot")
        var received: DispatchClusterChanges? = null
        val api = Proxy.newProxyInstance(Api::class.java.classLoader, arrayOf(Api::class.java)) { proxy, method, args ->
            when (method.name) {
                "equals" -> proxy === args?.firstOrNull()
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "Dispatch network test API"
                "dispatchNetwork" -> DispatchNetwork(points = listOf(depot.copy(clusterCount = if (received == null) 0 else 1)),
                    multiPointEnabled = true)
                "clusterOptions" -> {
                    val point = args?.get(2) as Int?
                    val items = listOf(cluster).filter { point == null || it.dispatchPointId == point }
                    Page(items, totalCount = items.size)
                }
                "assignDispatchClusters" -> {
                    assertEquals(2, args?.get(0))
                    received = args?.get(1) as DispatchClusterChanges
                    cluster = cluster.copy(dispatchPointId = 2, dispatchPointName = "North Depot")
                    Response.success<Unit>(204, null)
                }
                else -> error(method.name)
            }
        } as Api
        ui.setContent { MaterialTheme { DispatchNetworkScreen(api, rememberNavController(), depot.id) } }
        ui.onNodeWithText("Assign clusters").performScrollTo().performClick()
        ui.onNodeWithText("Market Cluster").performClick()
        ui.onNodeWithText("Review 1 selected").performClick()
        ui.onNodeWithText("Market Cluster · South Depot → North Depot").assertIsDisplayed()
        ui.onNodeWithText("Assign", substring = false).performClick()
        ui.onNodeWithText("Market Cluster", substring = false).performScrollTo().assertIsDisplayed()
        ui.runOnIdle { assertEquals(DispatchClusterChanges(listOf(DispatchClusterChange("c", 3))), received) }
    }
}
