package com.distribution.mobile

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.distribution.mobile.core.*

@Composable fun AddAction(label: String, add: () -> Unit) {
    IconButton(onClick = add) { Icon(Icons.Default.Add, label) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable fun ListWithMapLayout(map: (@Composable () -> Unit)?, list: @Composable () -> Unit) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val ime = WindowInsets.isImeVisible
    // Keep the list in the same composition slot as the keyboard opens, preserving field focus.
    BoxWithConstraints(Modifier.fillMaxSize().imePadding().padding(bottom = 12.dp)) {
        val listModifier = when {
            ime || map == null -> Modifier.fillMaxSize()
            landscape -> Modifier.fillMaxHeight().width((maxWidth - 12.dp) * .45f)
            else -> Modifier.fillMaxWidth().height((maxHeight - 8.dp) * .55f)
        }
        Box(listModifier) { list() }
        if (!ime && map != null) {
            val mapModifier = if (landscape) Modifier.fillMaxHeight().width((maxWidth - 12.dp) * .55f)
                else Modifier.fillMaxWidth().height((maxHeight - 8.dp) * .45f)
            Box(mapModifier.align(Alignment.BottomEnd)) { map() }
        }
    }
}

@Composable fun MapPanel(
    title: String, stores: List<MapPin>, origin: MapPin?, loading: Boolean,
    selected: String?, select: (String?) -> Unit, setDispatch: (() -> Unit)?,
    retry: () -> Unit, dataError: String? = null, own: Boolean = false, route: Boolean = false,
    otherOrigins: List<MapPin> = emptyList()
) {
    var expanded by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(16.dp)
    val facilities = (listOfNotNull(origin) + otherOrigins).distinctBy { it.id }
    val pins = facilities + stores
    val preview = @Composable { full: Boolean ->
        var fit by remember { mutableIntStateOf(0) }
        val dialogBottom = if (full) {
            // The full-screen dialog can extend below the host activity's navigation inset.
            WindowInsets.safeDrawing.asPaddingValues().calculateBottomPadding().coerceAtLeast(48.dp)
        } else 0.dp
        Box(Modifier.fillMaxSize().padding(bottom = dialogBottom)) {
            if (!full && (dataError != null || loading)) {
                Box(Modifier.matchParentSize().clickable(role = Role.Button) { expanded = true }.semantics {
                    contentDescription = "$title. Double tap to expand"
                })
            }
            when {
                dataError != null -> Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Default.LocationOff, null)
                    Text("Couldn't load locations")
                    Text(dataError, style = MaterialTheme.typography.bodySmall)
                    if (dataError != "You don't have access to this.")
                        OutlinedButton(onClick = retry) { Text("Retry") }
                }
                loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                else -> {
                    EmbeddedMap(pins, Modifier.fillMaxSize(), interactive = full, route = route,
                        numbered = own && origin != null, selectedId = selected, onSelected = select,
                        fitRequest = fit, onExpand = if (full) null else ({ expanded = true }), previewDescription = title)
                    Column(Modifier.align(Alignment.TopStart).padding(start = 8.dp, top = 8.dp, end = 60.dp)) {
                        if (facilities.isEmpty()) Surface(shape = MaterialTheme.shapes.small) {
                            Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("Dispatch Point not set", style = MaterialTheme.typography.labelMedium)
                                if (setDispatch != null) TextButton(onClick = { expanded = false; setDispatch() }) { Text("Set") }
                            }
                        }
                        if (stores.isEmpty() && facilities.isEmpty()) Surface(shape = MaterialTheme.shapes.small) {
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
                                if (origin != null && !pin.isFacility()) Text(distanceLabel(origin, pin))
                                if (own) TextButton(onClick = {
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
    Surface(Modifier.fillMaxSize().testTag("map-preview"), shape = shape, color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Box(Modifier.clip(shape)) { if (!expanded) preview(false) }
    }
    if (expanded) Dialog(onDismissRequest = { expanded = false }, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Screen(title, { expanded = false }, backLabel = "Close map") { preview(true) }
    }
}

fun distanceLabel(origin: MapPin, pin: MapPin) =
    "%.1f km from %s".format(DeliveryRoutes.distanceKm(origin, pin), origin.label)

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

@Composable fun SummaryCard(selected: Boolean, open: () -> Unit, title: String, chip: String,
    leading: (@Composable () -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    OutlinedCard(onClick = open, modifier = Modifier.fillMaxWidth(), border = rowBorder(selected),
        shape = RoundedCornerShape(12.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                leading?.invoke()
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.small) {
                    Text(chip, Modifier.padding(horizontal = 8.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium)
                }
                Icon(Icons.Default.ChevronRight, "View details")
            }
            content()
        }
    }
}

@Composable fun StoreSummary(store: Store, origin: MapPin?, selected: Boolean, open: () -> Unit) {
    SummaryCard(selected, open, store.name, store.sizeCategory, leading = { EntityPhoto(store.imageId, PhotoKind.Store) }) {
        Text(store.clusterName ?: "Unclustered", style = MaterialTheme.typography.labelMedium)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Default.Phone, "Phone", Modifier.size(16.dp))
            Text(store.phoneNumber)
        }
        store.address?.takeIf { it.isNotBlank() }?.let {
            Text(it, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        if (origin != null) Text(distanceLabel(origin, store.pin()), style = MaterialTheme.typography.labelMedium)
    }
}

@Composable fun AllocationSummary(a: Allocation, origin: MapPin?, own: Boolean, selected: Boolean, open: () -> Unit) {
    val date = remember(a.deliveryDate) {
        runCatching { java.time.LocalDate.parse(a.deliveryDate).format(
            java.time.format.DateTimeFormatter.ofPattern("EEE, d MMM uuuu")) }.getOrDefault(a.deliveryDate)
    }
    SummaryCard(selected, open, date, if (a.status == "Assigned" && a.readyForWarehouseAt != null) "Ready for warehouse" else a.status) {
        if (!own) Text(a.executiveName ?: "Assignee name unavailable")
        Text(origin?.let { "Pickup: ${it.label}" } ?: "No pickup location recorded")
        val clusters = a.stops.mapNotNull { it.sourceClusterName }.distinct()
        if (clusters.isNotEmpty()) Text(clusters.joinToString(), style = MaterialTheme.typography.labelMedium)
        val count = if (a.stops.size == 1) "1 store" else "${a.stops.size} stores"
        Text(a.totalQuantity?.let { "$count · $it units" } ?: count)
        if (own && origin != null) DeliveryRoutes.ordered(origin, a.stops.mapNotNull { it.pin() }).firstOrNull()?.let {
            Text("First stop · ${it.label} · ${distanceLabel(origin, it)}", style = MaterialTheme.typography.labelMedium)
        }
    }
}
