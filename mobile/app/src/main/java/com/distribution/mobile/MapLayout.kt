package com.distribution.mobile

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.distribution.mobile.core.*

@Composable fun AddAction(label: String, add: () -> Unit) {
    IconButton(onClick = add) { Icon(Icons.Default.Add, label) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable fun ListWithMapLayout(map: @Composable () -> Unit, list: @Composable () -> Unit) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val body = Modifier.fillMaxSize().imePadding().padding(bottom = 12.dp)
    if (WindowInsets.isImeVisible) Box(body) { list() }
    else if (landscape) Row(body, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.fillMaxHeight().weight(.45f)) { list() }
        Box(Modifier.fillMaxHeight().weight(.55f)) { map() }
    } else Column(body, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.fillMaxWidth().weight(.55f)) { list() }
        Box(Modifier.fillMaxWidth().weight(.45f)) { map() }
    }
}

@Composable fun MapPanel(
    title: String, stores: List<MapPin>, dispatch: DispatchLookup, loading: Boolean,
    selected: String?, select: (String?) -> Unit, setDispatch: (() -> Unit)?,
    retry: () -> Unit, dataError: String? = null, own: Boolean = false, route: Boolean = false
) {
    var expanded by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(16.dp)
    val origin = dispatch.point?.pin()
    val pins = listOfNotNull(origin) + stores
    val locationError = dispatch.failure?.message ?: dataError
    val preview = @Composable { full: Boolean ->
        var fit by remember { mutableIntStateOf(0) }
        Box(Modifier.fillMaxSize()) {
            when {
                locationError != null -> Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Default.LocationOff, null)
                    Text("Couldn't load locations")
                    Text(locationError, style = MaterialTheme.typography.bodySmall)
                    if (dispatch.failure?.status != 403 && dataError != "You don't have access to this.")
                        OutlinedButton(onClick = retry) { Text("Retry") }
                }
                loading || dispatch.loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                else -> {
                    EmbeddedMap(pins, Modifier.fillMaxSize(), interactive = full, route = route,
                        numbered = own && origin != null, selectedId = selected, onSelected = select,
                        fitRequest = fit, onExpand = if (full) null else ({ expanded = true }), previewDescription = title)
                    Column(Modifier.align(Alignment.TopStart).padding(start = 8.dp, top = 8.dp, end = 60.dp)) {
                        if (origin == null) Surface(shape = MaterialTheme.shapes.small) {
                            Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("Dispatch Point not set", style = MaterialTheme.typography.labelMedium)
                                if (setDispatch != null) TextButton(onClick = { expanded = false; setDispatch() }) { Text("Set") }
                            }
                        }
                        if (stores.isEmpty()) Surface(shape = MaterialTheme.shapes.small) {
                            Text("No locations to show", Modifier.padding(6.dp), style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    if (full) Column(Modifier.align(Alignment.BottomEnd).padding(start = 12.dp, end = 12.dp, bottom = 28.dp),
                        horizontalAlignment = Alignment.End) {
                        FilledTonalIconButton(onClick = { fit++ }) { Icon(Icons.Default.CenterFocusStrong, "Fit all locations") }
                        pins.find { it.id == selected }?.let { pin ->
                            val context = LocalContext.current
                            var failed by remember(pin.id) { mutableStateOf(false) }
                            Card { Column(Modifier.padding(12.dp)) {
                                Text(pin.label, style = MaterialTheme.typography.titleMedium)
                                pin.phone?.let { Text(it) }
                                if (origin != null && pin.id != origin.id) Text(distanceLabel(origin, pin))
                                if (own && pin.id != "dispatch") TextButton(onClick = {
                                    failed = !openMapIntent(context, DeliveryRoutes.destinationUrl(pin))
                                }) { Text("Navigate") }
                                if (failed) Text("Couldn't open directions on this phone.")
                            } }
                        }
                    }
                }
            }
            if (!full) FilledTonalIconButton(onClick = { expanded = true },
                modifier = Modifier.align(Alignment.TopEnd).padding(4.dp), shape = CircleShape) {
                Icon(Icons.Default.Fullscreen, "Expand map")
            }
        }
    }
    Surface(Modifier.fillMaxSize(), shape = shape, color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Box(Modifier.clip(shape)) { preview(false) }
    }
    if (expanded) Dialog(onDismissRequest = { expanded = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Screen(title, { expanded = false }) { preview(true) }
    }
}

fun distanceLabel(origin: MapPin, pin: MapPin) =
    "%.1f km from Dispatch Point".format(DeliveryRoutes.distanceKm(origin, pin))

@Composable fun rowBorder(selected: Boolean) = BorderStroke(if (selected) 2.dp else 1.dp,
    if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant)

@Composable fun <T> PageFooter(page: Int, data: Page<T>, change: (Int) -> Unit) {
    if (data.totalCount == 0) return
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        if (page > 1) TextButton(onClick = { change(page - 1) }) { Text("Previous") }
        Text("Showing ${(page - 1) * data.pageSize + 1}–${(page - 1) * data.pageSize + data.items.size} of ${data.totalCount}")
        if (page * data.pageSize < data.totalCount) TextButton(onClick = { change(page + 1) }) { Text("Next") }
    }
}

suspend fun Api.readDispatchPoint(): DispatchPoint? {
    val response = dispatchPoint()
    response.requireSuccess()
    return if (response.code() == 204) null else response.body() ?: throw InvalidServerResponse()
}

fun regionMessage(failure: AppFailure, detail: Boolean = false): String = when {
    failure.status == 403 -> "You don't have access to this."
    failure.status in listOf(404, 410) && detail -> "This item is no longer available."
    failure.status in listOf(404, 410) -> "Couldn't load data. Try again."
    (failure.status ?: 0) in 500..599 -> "Something went wrong on our side. Try again."
    failure.code in setOf("offline", "dns", "unreachable", "timeout", "network_error") -> "Can't reach the server. Check your connection."
    else -> failure.message
}

fun regionError(error: Exception, operation: Operation, detail: Boolean = false): String {
    val failure = Diagnostics.failure(error, operation)
    if (!detail && failure.status in listOf(404, 410))
        android.util.Log.w("DistributionMap", "Collection unavailable for ${operation.wireName}, HTTP ${failure.status}")
    return regionMessage(failure, detail)
}

@Composable fun RegionNotice(message: String?, retry: () -> Unit) {
    if (message == null) return
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(Icons.Default.Info, null)
            Text(message)
            if (message != "You don't have access to this.") OutlinedButton(onClick = retry) { Text("Retry") }
        }
    }
}

@Composable fun EmptyRegion(title: String, subtitle: String? = null) {
    Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Default.Place, null)
        Text(title, style = MaterialTheme.typography.titleMedium)
        subtitle?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    }
}
