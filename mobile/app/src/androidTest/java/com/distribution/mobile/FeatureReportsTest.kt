package com.distribution.mobile

import androidx.activity.ComponentActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.navigation.compose.rememberNavController
import androidx.test.platform.app.InstrumentationRegistry
import com.distribution.mobile.core.*
import java.io.File
import org.junit.Rule
import org.junit.Test
import java.lang.reflect.Proxy

class FeatureReportsTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun reportsHomeLabelsTheThreeWorkflows() {
        ui.setContent { ReportTestTheme { ReportsScreen(api(), rememberNavController()) } }
        ui.onNodeWithText("Inventory summary").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Stock and price history").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Deliveries report").performScrollTo().assertIsDisplayed()
        captureReport("reports-home")
        ui.onNodeWithText("All times shown in", substring = true).performScrollTo().assertIsDisplayed()
    }

    @Test fun emptyDeliveryReportHasContextAndAnEmptyState() {
        ui.setContent { ReportTestTheme { DeliveriesReportScreen(api(), rememberNavController()) } }
        val empty = ui.onNodeWithText("No deliveries match these filters")
        ui.waitUntil(5_000) { ui.onAllNodesWithText("No deliveries match these filters").fetchSemanticsNodes().isNotEmpty() }
        empty.performScrollTo().assertIsDisplayed()
        captureReport("deliveries-report-empty")
    }

    private fun captureReport(name: String) {
        if (InstrumentationRegistry.getArguments().getString("reportScreenshots") != "true") return
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefix = InstrumentationRegistry.getArguments().getString("screenshotPrefix").orEmpty()
        File(context.cacheDir, "$prefix$name.png").outputStream().use { output ->
            ui.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output)
        }
    }

    @Composable private fun ReportTestTheme(content: @Composable () -> Unit) {
        MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme(), content = content)
    }

    private fun api(): Api = Proxy.newProxyInstance(Api::class.java.classLoader, arrayOf(Api::class.java)) { proxy, method, args ->
        when (method.name) {
            "equals" -> proxy === args?.firstOrNull()
            "hashCode" -> System.identityHashCode(proxy)
            "toString" -> "Reports test API"
            "deliveryReportOptions" -> DeliveryReportOptions(emptyList(), emptyList())
            "deliveriesReport" -> DeliveryReport(emptyList(), 1, 20, 0, DeliveryTotals(0, 0, "0.00"))
            else -> error(method.name)
        }
    } as Api
}
