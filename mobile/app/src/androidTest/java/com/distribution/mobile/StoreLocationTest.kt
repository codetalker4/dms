package com.distribution.mobile

import android.Manifest
import android.os.ParcelFileDescriptor
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.navigation.compose.rememberNavController
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.*
import androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom
import androidx.test.platform.app.InstrumentationRegistry
import com.distribution.mobile.core.*
import java.lang.reflect.Proxy
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class StoreLocationTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val restore = StateRestorationTester(ui)
    private val fix = GpsFix(12.97, 77.59, 55f)
    private val existing = Store("s", "Market Store", "Small", phoneNumber = "9876543210",
        latitude = fix.latitude, longitude = fix.longitude, gpsAccuracyMeters = fix.accuracy)
    private var gpsFails = false
    private var saved: StoreInput? = null
    private var reads = 0

    private fun start(edit: Boolean) {
        if (!edit) {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val packageName = instrumentation.targetContext.packageName
            for (permission in listOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)) {
                val grant = instrumentation.uiAutomation.executeShellCommand("pm grant $packageName $permission")
                ParcelFileDescriptor.AutoCloseInputStream(grant).use { it.readBytes() }
            }
        }
        val vm = StoreGpsViewModel({ LocationSettingsState.Ready }, {
            if (gpsFails) throw SecurityException()
            fix
        })
        val api = Proxy.newProxyInstance(Api::class.java.classLoader, arrayOf(Api::class.java)) { proxy, method, args ->
            when (method.name) {
                "equals" -> proxy === args?.firstOrNull()
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "Store location test API"
                "store" -> { reads++; existing }
                "createStore", "updateStore" -> {
                    saved = args!![1] as StoreInput
                    existing.copy(latitude = saved!!.latitude, longitude = saved!!.longitude)
                }
                else -> error(method.name)
            }
        } as Api
        restore.setContent {
            MaterialTheme { StoreForm(api, rememberNavController(), existing.id.takeIf { edit }, vm) }
        }
    }

    private fun webView(view: View): WebView? =
        if (view is WebView) view
        else if (view is ViewGroup) (0 until view.childCount).firstNotNullOfOrNull { webView(view.getChildAt(it)) }
        else null

    private fun js(script: String): String? {
        val result = LinkedBlockingQueue<String>()
        ui.runOnUiThread {
            val view = webView(ui.activity.window.decorView)
            if (view == null) result.add("null")
            else view.evaluateJavascript(script) { result.add(it ?: "null") }
        }
        return result.poll(2, TimeUnit.SECONDS)?.takeUnless { it == "null" }
    }

    private fun waitForMarker() {
        ui.waitUntil(10_000) {
            js("typeof stores !== 'undefined' && stores.get('store-location')?.marker.dragging.enabled()") == "true"
        }
    }

    private fun markerPosition() = JSONArray(js(
        "(() => { const p = stores.get('store-location').marker.getLatLng(); return [p.lat, p.lng]; })()"
    ))

    private fun coordinateLabel() = ui.onNodeWithTag("store-coordinates")
        .fetchSemanticsNode().config[SemanticsProperties.Text].single().text

    private fun dragMarker() {
        onView(isAssignableFrom(WebView::class.java)).perform(GeneralSwipeAction(
            Swipe.SLOW, GeneralLocation.CENTER,
            CoordinatesProvider { view ->
                GeneralLocation.CENTER.calculateCoordinates(view).apply { this[0] += 90f; this[1] += 45f }
            }, Press.FINGER
        ))
        ui.onNodeWithText("Location adjusted").performScrollTo().assertIsDisplayed()
    }

    @Test fun lowAccuracyCaptureCanBeDraggedAndSavedAfterRestorationAndFailedRecapture() {
        start(edit = false)
        ui.onNodeWithTag("store-location-map").assertDoesNotExist()
        ui.onNodeWithText("Name *").performTextInput(existing.name)
        ui.onNodeWithText("Phone number *").performScrollTo().performTextInput(existing.phoneNumber)
        ui.onNodeWithText("Capture GPS location").performScrollTo().performClick()
        val mapBounds = ui.onNodeWithTag("store-location-map").fetchSemanticsNode().boundsInRoot
        assertTrue(mapBounds.top >= ui.onRoot().fetchSemanticsNode().boundsInRoot.height / 2f)
        waitForMarker()
        val original = coordinateLabel()
        val initialPin = markerPosition()
        assertEquals(fix.latitude, initialPin.getDouble(0), 1e-9)
        assertEquals(fix.longitude, initialPin.getDouble(1), 1e-9)
        ui.onNodeWithText("Save").assertIsNotEnabled()

        val camera = "(() => { const p = map.getCenter(); return [p.lat, p.lng, map.getZoom()]; })()"
        val initialCamera = js(camera)
        dragMarker()
        assertEquals(initialCamera, js(camera))
        val corrected = coordinateLabel()
        assertNotEquals(original, corrected)
        val correctedPin = markerPosition()
        restore.emulateSavedInstanceStateRestore()
        waitForMarker()
        assertEquals(corrected, coordinateLabel())

        ui.runOnIdle { gpsFails = true }
        ui.onNodeWithText("Re-capture GPS").performScrollTo().performClick()
        ui.onNodeWithText("Allow precise location to capture a GPS fix.").assertExists()
        assertEquals(corrected, coordinateLabel())
        ui.onNodeWithText("Save").performScrollTo().assertIsEnabled().performClick()
        ui.runOnIdle {
            assertEquals(correctedPin.getDouble(0), saved!!.latitude, 1e-9)
            assertEquals(correctedPin.getDouble(1), saved!!.longitude, 1e-9)
            assertEquals(fix.accuracy, saved!!.gpsAccuracyMeters)
        }
    }

    @Test fun existingPinCanBeCorrectedWithoutCapturingAgain() {
        start(edit = true)
        waitForMarker()
        val original = coordinateLabel()
        dragMarker()
        val corrected = coordinateLabel()
        assertNotEquals(original, corrected)
        restore.emulateSavedInstanceStateRestore()
        assertEquals(corrected, coordinateLabel())
        ui.onNodeWithText("Save").performScrollTo().performClick()
        ui.runOnIdle {
            assertEquals(1, reads)
            assertNotEquals(existing.latitude, saved!!.latitude)
            assertNotEquals(existing.longitude, saved!!.longitude)
        }
    }
}
