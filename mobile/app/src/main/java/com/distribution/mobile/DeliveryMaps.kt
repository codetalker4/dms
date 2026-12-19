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

data class MapPin(val id: String, val label: String, val latitude: Double, val longitude: Double)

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
fun Store.pin() = MapPin(id, name, latitude, longitude)

@Composable fun MapPanel(pins: List<MapPin>, nav: NavHostController, title: String, modifier: Modifier = Modifier, route: Boolean = false) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier.fillMaxWidth().aspectRatio(1f)) {
        if (pins.isEmpty()) Text("No locations to show") else EmbeddedMap(pins, Modifier.fillMaxSize(), route = route)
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

@Composable fun EmbeddedMap(pins: List<MapPin>, modifier: Modifier = Modifier, onTap: ((Double, Double) -> Unit)? = null, route: Boolean = false) {
    val context = LocalContext.current
    val tap by rememberUpdatedState(onTap)
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    val points = remember(pins) {
        JSONArray().apply { pins.forEach { put(JSONObject().put("label",it.label).put("lat",it.latitude).put("lon",it.longitude)) } }
            .toString().replace("<", "\\u003c")
    }
    val html = remember(points, onTap != null, route) { """<!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no"><link rel="stylesheet" href="https://unpkg.com/leaflet@1.9.4/dist/leaflet.css"><style>html,body,#map{height:100%;margin:0}</style></head><body><div id="map"></div><script src="https://unpkg.com/leaflet@1.9.4/dist/leaflet.js"></script><script>
        const points=$points;
        const reportFailure=()=>{location.href='dispatch-point://map-error';};
        if(typeof L==='undefined'){reportFailure();}else{
        const map=L.map('map').setView([20.5937,78.9629],4);
        const tiles=L.tileLayer(${JSONObject.quote(BuildConfig.MAP_TILE_URL)},{attribution:'&copy; OpenStreetMap contributors',maxZoom:19}).addTo(map);
        let anyTileLoaded=false;
        tiles.on('tileload',()=>{anyTileLoaded=true;});
        tiles.on('tileerror',()=>{if(!anyTileLoaded)setTimeout(()=>{if(!anyTileLoaded)reportFailure();},500);});
        const bounds=[];points.forEach((p,i)=>{let marker=L.marker([p.lat,p.lon]);${if (route) "if(i>0)marker=L.marker([p.lat,p.lon],{icon:L.divIcon({html:'<b style=\"background:white;padding:4px;border-radius:50%\">'+i+'</b>',className:'',iconSize:[24,24]})});" else ""}const label=document.createElement('span');label.textContent=p.label;marker.addTo(map).bindPopup(label);bounds.push([p.lat,p.lon]);});
        ${if (route) "if(bounds.length>1)L.polyline(bounds,{color:'#265D3E',weight:3,dashArray:'6,6'}).addTo(map);" else ""}
        if(bounds.length===1)map.setView(bounds[0],14);else if(bounds.length>1)map.fitBounds(bounds,{padding:[25,25]});
        ${if (onTap != null) "map.on('click',e=>{location.href='dispatch-point://select?lat='+e.latlng.lat+'&lon='+e.latlng.lng;});" else ""}
        }</script></body></html>""" }
    Column {
        ErrorNotice(error) { error = null; attempt++ }
        key(attempt) {
            AndroidView(factory = { WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.userAgentString += " DistributionMobile/" + BuildConfig.VERSION_NAME
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: android.webkit.WebResourceRequest): Boolean {
                        val uri = request.url
                        if (request.isForMainFrame && uri.scheme == "dispatch-point") {
                            when (uri.host) {
                                "map-error" -> if (error == null) error = Diagnostics.message(Diagnostics.deviceFailure("map_unavailable", Operation.MAP))
                                "select" -> {
                                    val lat = uri.getQueryParameter("lat")?.toDoubleOrNull()
                                    val lon = uri.getQueryParameter("lon")?.toDoubleOrNull()
                                    if (lat != null && lon != null && lat in -90.0..90.0 && lon in -180.0..180.0)
                                        tap?.invoke(lat, lon)
                                }
                            }
                        }
                        return true
                    }
                }
            } }, modifier = modifier, onRelease = { it.destroy() }, update = { view ->
                if (view.tag != html) {
                    view.tag = html
                    view.loadDataWithBaseURL("https://localhost/", html, "text/html", "UTF-8", null)
                }
            })
        }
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
