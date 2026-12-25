package com.distribution.mobile

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.*
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.distribution.mobile.core.Diagnostics
import com.distribution.mobile.core.Operation
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

private const val assetHost = "appassets.androidplatform.net"
private enum class TileState { Loading, Ready, Failed }

private class MapEvents(
    private val state: (Boolean) -> Unit,
    private val select: (String) -> Unit,
    private val backgroundTap: (Double, Double) -> Unit,
    private val move: (String, Double, Double) -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    @JavascriptInterface fun tileState(ready: Boolean) { main.post { state(ready) } }
    @JavascriptInterface fun pin(id: String) { main.post { select(id) } }
    @JavascriptInterface fun background(lat: Double, lon: Double) {
        if (lat in -90.0..90.0 && lon in -180.0..180.0) main.post { backgroundTap(lat, lon) }
    }
    @JavascriptInterface fun movePin(id: String, lat: Double, lon: Double) {
        if (lat in -90.0..90.0 && lon in -180.0..180.0 && (lat != 0.0 || lon != 0.0))
            main.post { move(id, lat, lon) }
    }
}

private class LeafletView(context: Context, events: MapEvents, onError: () -> Unit) : WebView(context) {
    private var ready = false
    private var lastData = ""
    private var selection: String? = null
    private var fit = 0

    init {
        settings.javaScriptEnabled = true
        settings.allowContentAccess = false
        settings.allowFileAccess = false
        settings.userAgentString += " DistributionMobile/" + BuildConfig.VERSION_NAME + " (" + BuildConfig.MAP_CONTACT + ")"
        addJavascriptInterface(events, "MapEvents")
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                if (request.url.host != assetHost) return null
                val file = request.url.path?.removePrefix("/map/")
                val mime = when (file) {
                    "map.html" -> "text/html"
                    "leaflet.js", "leaflet-rotate.js", "map.js" -> "application/javascript"
                    "leaflet.css", "map.css" -> "text/css"
                    else -> return WebResourceResponse("text/plain", "UTF-8", null)
                }
                return WebResourceResponse(mime, "UTF-8", context.assets.open("map/$file"))
            }
            override fun onPageFinished(view: WebView, url: String) {
                ready = true
                render()
            }
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.url.host == assetHost) onError()
            }
        }
        loadUrl("https://$assetHost/map/map.html")
    }

    fun updateMap(data: String, id: String?, fitRequest: Int) {
        val dataChanged = data != lastData
        val selectionChanged = selection != id
        lastData = data
        selection = id
        if (dataChanged && ready) render()
        else if (selectionChanged && ready) select()
        if (ready && fit != fitRequest) evaluateJavascript("fitAll()", null)
        fit = fitRequest
    }

    private fun render() {
        if (lastData.isBlank()) return
        evaluateJavascript("render($lastData)", null)
        select()
    }

    private fun select() {
        evaluateJavascript("selectPin(" + (selection?.let(JSONObject::quote) ?: "null") + ")", null)
    }
}

@Composable fun EmbeddedMap(
    pins: List<MapPin>, modifier: Modifier = Modifier, onTap: ((Double, Double) -> Unit)? = null,
    route: Boolean = false, interactive: Boolean = true, numbered: Boolean = route,
    selectedId: String? = null, onSelected: (String?) -> Unit = {}, fitRequest: Int = 0,
    onExpand: (() -> Unit)? = null, previewDescription: String = "Map",
    draggablePinId: String? = null, onPinMoved: ((Double, Double) -> Unit)? = null
) {
    val canMovePin = interactive && onPinMoved != null
    val data = remember(pins, route, numbered, interactive, onTap != null, draggablePinId, canMovePin) {
        val points = JSONArray()
        pins.forEach { pin -> points.put(JSONObject().put("id", pin.id).put("label", pin.label)
            .put("lat", pin.latitude).put("lon", pin.longitude)) }
        JSONObject().put("points", points).put("line", route).put("numbered", numbered)
            .put("interactive", interactive).put("rotatable", interactive && onTap == null && draggablePinId == null)
            .put("editablePin", draggablePinId).put("canMovePin", canMovePin)
            .put("tileUrl", BuildConfig.MAP_TILE_URL)
            .put("center", JSONArray(listOf(BuildConfig.MAP_CENTER_LATITUDE, BuildConfig.MAP_CENTER_LONGITUDE))).toString()
    }
    var attempt by remember { mutableIntStateOf(0) }
    key(attempt) {
        var state by remember { mutableStateOf(TileState.Loading) }
        val select by rememberUpdatedState(onSelected)
        val tap by rememberUpdatedState(onTap)
        val move by rememberUpdatedState(onPinMoved.takeIf { canMovePin })
        val editablePin by rememberUpdatedState(draggablePinId)
        val currentPins by rememberUpdatedState(pins)
        LaunchedEffect(state) {
            if (state == TileState.Loading) { delay(15000); state = TileState.Failed }
            if (state == TileState.Failed) {
                Log.w("DistributionMap", "Map assets or visible tiles failed to load")
                Diagnostics.deviceFailure("map_unavailable", Operation.MAP)
            }
        }
        Box(modifier) {
            AndroidView(modifier = Modifier.fillMaxSize(), factory = { ctx ->
                val events = MapEvents(
                    { state = if (it) TileState.Ready else TileState.Failed },
                    { id -> if (currentPins.any { it.id == id }) select(id) },
                    { lat, lon -> select(null); tap?.invoke(lat, lon) },
                    { id, lat, lon -> if (id == editablePin && currentPins.any { it.id == id }) move?.invoke(lat, lon) })
                LeafletView(ctx, events) { state = TileState.Failed }
            }, onRelease = { it.removeJavascriptInterface("MapEvents"); it.destroy() },
                update = { it.updateMap(data, selectedId, fitRequest) })
            if (onExpand != null) Box(Modifier.matchParentSize().clickable(role = Role.Button, onClick = onExpand)
                .semantics { contentDescription = "$previewDescription. Double tap to expand" })
            if (draggablePinId != null && state != TileState.Ready) {
                Surface(Modifier.align(Alignment.TopCenter).padding(6.dp), shape = MaterialTheme.shapes.small) {
                    Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (state == TileState.Loading) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            Text("Loading map", Modifier.padding(8.dp), style = MaterialTheme.typography.labelMedium)
                        } else {
                            Text("Map couldn't load", style = MaterialTheme.typography.labelMedium)
                            TextButton(onClick = { attempt++ }) { Text("Retry") }
                        }
                    }
                }
            } else when (state) {
                TileState.Loading -> Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(28.dp)) }
                TileState.Failed -> Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant),
                    verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Outlined.Map, null)
                    Text("Map couldn't load")
                    OutlinedButton(onClick = { attempt++ }) { Text("Retry") }
                }
                TileState.Ready -> Unit
            }
            Surface(modifier = Modifier.align(Alignment.BottomStart).padding(4.dp),
                shape = MaterialTheme.shapes.small) {
                Text(BuildConfig.MAP_ATTRIBUTION, Modifier.padding(horizontal = 4.dp),
                    style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
