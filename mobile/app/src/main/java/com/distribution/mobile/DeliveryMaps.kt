package com.distribution.mobile

import android.content.Intent
import android.net.Uri
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
    private fun coordinates(pin: MapPin) = String.format(Locale.US, "%.6f,%.6f", pin.latitude, pin.longitude)
}

fun AllocationStop.pin(): MapPin? = if (latitude != null && longitude != null) MapPin(storeId, storeName ?: storeId, latitude, longitude) else null
fun DispatchPoint.pin() = MapPin("dispatch", name, latitude, longitude)
fun Store.pin() = MapPin(id, name, latitude, longitude)

@Composable fun MapPanel(pins: List<MapPin>, nav: NavHostController, title: String, modifier: Modifier = Modifier, route: Boolean = false) {
    Column(modifier) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = { MapSession.pins = pins; MapSession.title = title; MapSession.route = route; nav.navigate("full-map") }) { Text("Expand") }
        }
        if (pins.isEmpty()) Text("No locations to show") else EmbeddedMap(pins, Modifier.fillMaxWidth().aspectRatio(1f), route = route)
    }
}

object MapSession { var pins: List<MapPin> = emptyList(); var title: String = "Map"; var route: Boolean = false }

@Composable fun FullMap(nav: NavHostController) {
    Screen(MapSession.title, { nav.popBackStack() }) { EmbeddedMap(MapSession.pins, Modifier.fillMaxSize(), route = MapSession.route) }
}

@Composable fun EmbeddedMap(pins: List<MapPin>, modifier: Modifier = Modifier, onTap: ((Double, Double) -> Unit)? = null, route: Boolean = false) {
    val context = LocalContext.current
    val points = JSONArray().apply { pins.forEach { put(JSONObject().put("id",it.id).put("label",it.label).put("lat",it.latitude).put("lon",it.longitude)) } }
    val html = remember(points.toString(), onTap != null, route) { """<!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no"><link rel="stylesheet" href="https://unpkg.com/leaflet@1.9.4/dist/leaflet.css"><style>html,body,#map{height:100%;margin:0}</style></head><body><div id="map"></div><script src="https://unpkg.com/leaflet@1.9.4/dist/leaflet.js"></script><script>
        const points=$points;const map=L.map('map').setView([20.5937,78.9629],4);
        L.tileLayer(${JSONObject.quote(BuildConfig.MAP_TILE_URL)},{attribution:'&copy; OpenStreetMap contributors',maxZoom:19}).addTo(map);
        const bounds=[];points.forEach((p,i)=>{let marker=L.marker([p.lat,p.lon]);${if (route) "if(i>0)marker=L.marker([p.lat,p.lon],{icon:L.divIcon({html:'<b style=\"background:white;padding:4px;border-radius:50%\">'+i+'</b>',className:'',iconSize:[24,24]})});" else ""}marker.addTo(map).bindPopup(p.label);bounds.push([p.lat,p.lon]);});
        ${if (route) "if(bounds.length>1)L.polyline(bounds,{color:'#265D3E',weight:3,dashArray:'6,6'}).addTo(map);" else ""}
        if(bounds.length===1)map.setView(bounds[0],14);else if(bounds.length>1)map.fitBounds(bounds,{padding:[25,25]});
        ${if (onTap != null) "map.on('click',e=>{location.href='dispatch-point://select?lat='+e.latlng.lat+'&lon='+e.latlng.lng;});" else ""}
        </script></body></html>""" }
    AndroidView(factory = { WebView(context).apply { settings.javaScriptEnabled = true; settings.userAgentString = settings.userAgentString + " DistributionMobile/0.1"; webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView?, request: android.webkit.WebResourceRequest?): Boolean {
            val uri = request?.url ?: return false
            if (uri.scheme == "dispatch-point") { val lat = uri.getQueryParameter("lat")?.toDoubleOrNull(); val lon = uri.getQueryParameter("lon")?.toDoubleOrNull(); if (lat != null && lon != null) onTap?.invoke(lat, lon); return true }
            return false
        }
    }; loadDataWithBaseURL("https://localhost/", html, "text/html", "UTF-8", null) } }, modifier = modifier, update = { view -> if (view.tag != html) { view.tag = html; view.loadDataWithBaseURL("https://localhost/", html, "text/html", "UTF-8", null) } })
}

@Composable fun DispatchPointEditor(api: Api, nav: NavHostController) {
    val scope = rememberCoroutineScope()
    var latitude by remember { mutableStateOf<Double?>(null) }
    var longitude by remember { mutableStateOf<Double?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { try { val p = api.dispatchPoint(); latitude = p.latitude; longitude = p.longitude } catch (e: HttpException) { if (e.code() != 404) error = readable(e) } }
    Screen("Dispatch Point", { nav.popBackStack() }) {
        Text("Tap the map to set the factory dispatch location")
        EmbeddedMap(listOfNotNull(if (latitude != null && longitude != null) MapPin("dispatch", "Dispatch Point", latitude!!, longitude!!) else null), Modifier.fillMaxWidth().aspectRatio(1f), onTap = { lat, lon -> latitude = lat; longitude = lon })
        Text("${latitude ?: "—"}, ${longitude ?: "—"}")
        ErrorNotice(error)
        Button(enabled = latitude != null && longitude != null, onClick = { scope.launch { try { api.saveDispatchPoint(DispatchPointInput(latitude!!, longitude!!)); nav.popBackStack() } catch (e: Exception) { error = readable(e) } } }) { Text("Save Dispatch Point") }
    }
}

fun openMaps(context: android.content.Context, url: Uri, preferApp: Boolean = true) {
    val intent = Intent(Intent.ACTION_VIEW, url)
    if (preferApp) intent.setPackage("com.google.android.apps.maps")
    try { context.startActivity(intent) } catch (_: Exception) { context.startActivity(Intent(Intent.ACTION_VIEW, url)) }
}
