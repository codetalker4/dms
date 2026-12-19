package com.distribution.mobile

import android.content.Intent
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.ui.Alignment
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.semantics.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.navigation.NavHostController
import com.distribution.mobile.core.*
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import retrofit2.HttpException
import java.util.Locale
import kotlin.math.*

data class MapPin(val id: String, val label: String, val latitude: Double, val longitude: Double, val phone: String? = null)

object DeliveryRoutes {
    fun distanceKm(a: MapPin, b: MapPin): Double {
        val lat = Math.toRadians(b.latitude - a.latitude)
        val lon = Math.toRadians(b.longitude - a.longitude)
        val x = sin(lat / 2).pow(2) + cos(Math.toRadians(a.latitude)) * cos(Math.toRadians(b.latitude)) * sin(lon / 2).pow(2)
        return 6371.0 * 2 * atan2(sqrt(x), sqrt(1 - x))
    }
    fun ordered(origin: MapPin, stores: List<MapPin>) = stores.sortedWith(compareBy<MapPin> { distanceKm(origin, it) }.thenBy { it.id })
    fun legs(origin: MapPin, stores: List<MapPin>, maxStores: Int): List<List<MapPin>> {
        require(maxStores > 0)
        val result = mutableListOf<List<MapPin>>()
        var start = origin
        stores.chunked(maxStores).forEach { batch -> result += listOf(start) + batch; start = batch.last() }
        return result
    }
    fun url(leg: List<MapPin>): Uri {
        require(leg.size >= 2)
        val builder = Uri.parse("https://www.google.com/maps/dir/").buildUpon()
            .appendQueryParameter("api", "1")
            .appendQueryParameter("origin", coordinates(leg.first()))
            .appendQueryParameter("destination", coordinates(leg.last()))
            .appendQueryParameter("travelmode", "driving")
        if (leg.size > 2) builder.appendQueryParameter("waypoints", leg.drop(1).dropLast(1).joinToString("|") { coordinates(it) })
        return builder.build()
    }
    fun destinationUrl(pin: MapPin): Uri = Uri.parse("https://www.google.com/maps/dir/").buildUpon()
        .appendQueryParameter("api", "1").appendQueryParameter("destination", coordinates(pin))
        .appendQueryParameter("travelmode", "driving").appendQueryParameter("dir_action", "navigate").build()
    private fun coordinates(pin: MapPin) = String.format(Locale.US, "%.6f,%.6f", pin.latitude, pin.longitude)
}

fun AllocationStop.pin(): MapPin? = if (latitude != null && longitude != null) MapPin(storeId, storeName ?: storeId, latitude, longitude) else null
fun DispatchPoint.pin() = MapPin("dispatch", name, latitude, longitude)
fun Store.pin() = MapPin(id, name, latitude, longitude, phoneNumber)

@Composable fun MapPanel(pins: List<MapPin>, nav: NavHostController, title: String, modifier: Modifier = Modifier, route: Boolean = false) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier.fillMaxWidth().aspectRatio(1f)) {
        if (pins.isEmpty()) Text("No locations to show") else EmbeddedMap(pins, Modifier.fillMaxSize(), route = route, interactive = false)
        Box(Modifier.matchParentSize().clickable(role = Role.Button) { expanded = true }.semantics {
            contentDescription = "$title. Double tap to expand"
        })
        IconButton(onClick = { expanded = true }, modifier = Modifier.align(Alignment.TopEnd)) {
            Icon(Icons.Default.Fullscreen, "Expand map")
        }
    }
    if (expanded) Dialog(onDismissRequest = { expanded = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Screen(title, { expanded = false }) { EmbeddedMap(pins, Modifier.fillMaxSize(), route = route) }
    }
}

@Composable fun DispatchPointEditor(api: Api, nav: NavHostController) {
    val scope = rememberCoroutineScope()
    var latitude by remember { mutableStateOf<Double?>(null) }
    var longitude by remember { mutableStateOf<Double?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var unconfirmed by remember { mutableStateOf(false) }
    LaunchedEffect(reload) {
        loading = true
        try {
            val point = api.dispatchPoint()
            latitude = point.latitude
            longitude = point.longitude
            error = null
            unconfirmed = false
        } catch (failure: Exception) {
            val mapped = Diagnostics.failure(failure, Operation.DISPATCH_POINT)
            if (mapped.code == "dispatch_point_missing") { unconfirmed = false; error = null }
            else error = Diagnostics.message(mapped)
        } finally { loading = false }
    }
    Screen("Dispatch Point", { nav.popBackStack() }) {
        Text("Tap the map to set the factory dispatch location")
        EmbeddedMap(listOfNotNull(if (latitude != null && longitude != null) MapPin("dispatch", "Dispatch Point", latitude!!, longitude!!) else null), Modifier.fillMaxWidth().aspectRatio(1f), onTap = { lat, lon -> latitude = lat; longitude = lon })
        Text("${latitude ?: "—"}, ${longitude ?: "—"}")
        ErrorNotice(error) { reload++ }
        Button(enabled = !loading && !busy && !unconfirmed && latitude != null && longitude != null, onClick = {
            scope.launch {
                busy = true
                try {
                    api.saveDispatchPoint(DispatchPointInput(latitude!!, longitude!!))
                    nav.popBackStack()
                } catch (failure: Exception) {
                    val mapped = Diagnostics.failure(failure, Operation.DISPATCH_POINT)
                    unconfirmed = mapped.code == "write_unconfirmed"
                    error = Diagnostics.message(mapped)
                } finally { busy = false }
            }
        }) { Text("Save Dispatch Point") }
    }
}

fun openMapIntent(context: android.content.Context, url: Uri, appOnly: Boolean = false): Boolean = try {
    val intent = Intent(Intent.ACTION_VIEW, url)
    if (appOnly) intent.setPackage("com.google.android.apps.maps")
    context.startActivity(intent)
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}

@Composable fun DeliveryNavigation(allocationId: String, origin: MapPin?, ordered: List<MapPin>) {
    val context = LocalContext.current
    var openedStops by rememberSaveable(allocationId, origin?.latitude, origin?.longitude, ordered.map { it.id }) {
        mutableIntStateOf(0)
    }
    var failedLink by remember { mutableStateOf<Uri?>(null) }
    var navigationError by remember { mutableStateOf<String?>(null) }
    fun failure(link: Uri) {
        failedLink = link
        navigationError = Diagnostics.message(Diagnostics.deviceFailure("navigation_unavailable", Operation.NAVIGATION))
    }
    if (origin != null && ordered.isNotEmpty()) {
        Button(onClick = {
            failedLink = null
            navigationError = null
            val offset = if (openedStops >= ordered.size) 0 else openedStops
            val start = if (offset == 0) origin else ordered[offset - 1]
            val remaining = ordered.drop(offset)
            val nativeLeg = DeliveryRoutes.legs(start, remaining, 10).first()
            if (openMapIntent(context, DeliveryRoutes.url(nativeLeg), appOnly = true)) {
                openedStops = offset + nativeLeg.size - 1
            } else {
                val browserLeg = DeliveryRoutes.legs(start, remaining, 4).first()
                val link = DeliveryRoutes.url(browserLeg)
                if (openMapIntent(context, link)) openedStops = offset + browserLeg.size - 1
                else failure(link)
            }
        }) {
            Text(when {
                openedStops == 0 -> "Open in Google Maps"
                openedStops < ordered.size -> "Open next leg in Google Maps"
                else -> "Open route again"
            })
        }
        if (openedStops in 1 until ordered.size) Text("Next leg starts after stop $openedStops of ${ordered.size}")
    }
    ordered.forEachIndexed { index, pin ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(if (origin == null) pin.label else "${index + 1}. ${pin.label} · ${"%.1f".format(DeliveryRoutes.distanceKm(origin, pin))} km",
                modifier = Modifier.weight(1f))
            TextButton(onClick = {
                val link = DeliveryRoutes.destinationUrl(pin)
                failedLink = null
                navigationError = null
                if (!openMapIntent(context, link)) failure(link)
            }) { Text("Navigate") }
        }
    }
    ErrorNotice(navigationError)
    failedLink?.let { link ->
        TextButton(onClick = {
            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Directions", link.toString()))
        }) { Text("Copy directions link") }
    }
}
