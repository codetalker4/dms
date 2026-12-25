package com.distribution.mobile

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.distribution.mobile.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.Locale

internal data class DispatchAvailability(val network: DispatchNetwork, val legacyServer: Boolean = false)

internal suspend fun Api.readDispatchAvailability(): DispatchAvailability = try {
    DispatchAvailability(dispatchNetwork())
} catch (failure: Exception) {
    if (failure is CancellationException) throw failure
    if (Diagnostics.failure(failure, Operation.DISPATCH_POINT).status != 404) throw failure
    // Only use legacy mode if the server actually answers on the old route.
    DispatchAvailability(DispatchNetwork(points = listOfNotNull(readDispatchPoint())), legacyServer = true)
}

@Composable fun DispatchNetworkScreen(api: Api, nav: NavHostController, id: Int? = null) {
    val scope = rememberCoroutineScope()
    var network by remember { mutableStateOf<DispatchNetwork?>(null) }
    var legacyServer by remember { mutableStateOf(false) }
    var clusters by remember { mutableStateOf<Page<ClusterOption>?>(null) }
    var page by rememberSaveable { mutableIntStateOf(1) }
    var reload by remember { mutableIntStateOf(0) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var clustersError by remember { mutableStateOf<String?>(null) }
    var writeError by remember { mutableStateOf<String?>(null) }
    var picker by remember { mutableStateOf<String?>(null) }
    var selection by remember { mutableStateOf<List<ClusterOption>>(emptyList()) }
    var confirmArchive by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var unconfirmed by rememberSaveable { mutableStateOf(false) }
    var selectedPin by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(id, reload) {
        try {
            val capability = api.readDispatchAvailability()
            legacyServer = capability.legacyServer
            network = capability.network
            loadError = null
            unconfirmed = false
        } catch (failure: Exception) { loadError = readable(failure, Operation.DISPATCH_POINT) }
    }
    LaunchedEffect(id, reload, page, network != null, legacyServer) {
        if (id != null && network != null && !legacyServer) {
            try { clusters = api.clusterOptions(null, page, id); clustersError = null }
            catch (failure: Exception) { clustersError = readable(failure, Operation.DISPATCH_POINT) }
        }
    }
    val data = network
    val point = data?.points?.firstOrNull { it.id == id }
    val canChange = data?.multiPointEnabled == true && !busy && !unconfirmed
    val title = point?.name ?: if (id == null) "Factory and Dispatch Points" else "Dispatch point"
    val facilities = if (id == null) listOfNotNull(data?.factory?.factoryPin()) + data?.points.orEmpty().map { it.pin() }
        else listOfNotNull(point?.pin())

    fun write(action: suspend () -> Unit, onSuccess: () -> Unit) {
        busy = true
        writeError = null
        scope.launch {
            try { action(); onSuccess() }
            catch (failure: Exception) {
                val mapped = Diagnostics.failure(failure, Operation.DISPATCH_POINT)
                unconfirmed = mapped.code == "write_unconfirmed"
                writeError = Diagnostics.message(mapped)
            } finally { busy = false }
        }
    }

    Screen(title, { nav.popBackStack() }) {
        ListWithMapLayout(map = {
            MapPanel("$title map", emptyList(), null, data == null, selectedPin, { selectedPin = it }, null,
                { reload++ }, dataError = loadError.takeIf { data == null }, otherOrigins = facilities)
        }) {
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    ErrorNotice(loadError) { reload++ }
                    ErrorNotice(writeError) { writeError = null; reload++ }
                    if (data == null && loadError == null) CircularProgressIndicator()
                }
                if (data != null && id == null) {
                    item {
                        Text("Factory", style = MaterialTheme.typography.titleMedium)
                        data.factory?.let { Text(locationText(it.latitude, it.longitude)) } ?: Text("Location not set")
                        if (legacyServer) {
                            Text("Update the server to set the Factory and manage multiple dispatch points.")
                        } else {
                            OutlinedButton(onClick = { nav.navigate("dispatch-editor/factory") }) {
                                Text(if (data.factory == null) "Set Factory location" else "Edit Factory")
                            }
                        }
                        Text("Dispatch points", style = MaterialTheme.typography.titleMedium)
                        if (data.multiPointEnabled) {
                            Button(enabled = data.factory != null, onClick = { nav.navigate("dispatch-editor/new") }) {
                                Text("Add dispatch point")
                            }
                            if (data.factory == null) Text("Set the Factory location before adding dispatch points.")
                        } else {
                            if (!legacyServer) Text("Multiple dispatch points are not enabled on the server yet.")
                            TextButton(onClick = { nav.navigate("dispatch-legacy") }) { Text("Edit legacy dispatch location") }
                        }
                        if (data.points.isEmpty()) Text("No dispatch points yet.")
                    }
                    items(data.points, key = { it.id }) { facility ->
                        SummaryCard(selectedPin == facility.pin().id,
                            { nav.navigate(if (legacyServer) "dispatch-legacy" else "dispatch-point/${facility.id}") },
                            facility.name, "${facility.clusterCount} clusters") {
                            Text(locationText(facility.latitude, facility.longitude))
                        }
                    }
                } else if (legacyServer) {
                    item {
                        Text("Update the server to manage multiple dispatch points.")
                        TextButton(onClick = { nav.navigate("dispatch-legacy") }) { Text("Edit legacy dispatch location") }
                    }
                } else if (point != null) {
                    item {
                        Text(locationText(point.latitude, point.longitude))
                        OutlinedButton(enabled = canChange, onClick = { nav.navigate("dispatch-editor/${point.id}") }) { Text("Edit dispatch point") }
                        Text("Assigned clusters", style = MaterialTheme.typography.titleMedium)
                        ErrorNotice(clustersError) { reload++ }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Button(enabled = canChange, onClick = { picker = "assign" }) { Text("Assign clusters") }
                            OutlinedButton(enabled = canChange && point.clusterCount > 0, onClick = { picker = "remove" }) { Text("Unassign") }
                        }
                        if (clusters?.items?.isEmpty() == true) Text("No clusters assigned.")
                    }
                    clusters?.let { result ->
                        items(result.items, key = { it.id }) { cluster ->
                            Text(cluster.name, Modifier.padding(vertical = 4.dp))
                        }
                        item { PageFooter(page, result) { page = it } }
                    }
                    item {
                        TextButton(enabled = canChange, onClick = { confirmArchive = true }) { Text("Archive dispatch point") }
                    }
                } else if (data != null) item { Text("This dispatch point is no longer active.") }
            }
        }
    }
    if (point != null && picker != null) {
        val remove = picker == "remove"
        if (selection.isEmpty()) ClusterPicker(api, { picker = null }, multiple = true, dispatchPointId = point.id.takeIf { remove },
            excludePointId = point.id.takeUnless { remove }, title = if (remove) "Unassign clusters" else "Assign clusters",
            selectionVerb = "Review", showDispatch = true, onSelect = { selection = it })
        if (selection.isNotEmpty()) AlertDialog(onDismissRequest = { selection = emptyList() },
            title = { Text(if (remove) "Unassign selected clusters?" else "Assign to ${point.name}?") },
            text = {
                LazyColumn(Modifier.heightIn(max = 240.dp)) {
                    items(selection, key = { it.id }) { cluster ->
                        Text("${cluster.name} · ${cluster.dispatchPointName ?: "Unassigned"} → ${if (remove) "Unassigned" else point.name}",
                            Modifier.padding(vertical = 4.dp))
                    }
                }
            },
            confirmButton = { TextButton(enabled = canChange, onClick = {
                val body = DispatchClusterChanges(selection.map { DispatchClusterChange(it.id, it.dispatchPointId) })
                selection = emptyList()
                picker = null
                write({
                    (if (remove) api.unassignDispatchClusters(point.id, body) else api.assignDispatchClusters(point.id, body)).requireSuccess()
                }, { page = 1; reload++ })
            }) { Text(if (remove) "Unassign" else "Assign") } },
            dismissButton = { TextButton(onClick = { selection = emptyList() }) { Text("Back") } })
    }
    if (point != null && confirmArchive) AlertDialog(onDismissRequest = { confirmArchive = false },
        title = { Text("Archive ${point.name}?") },
        text = { Text("This point will no longer be available for new allocations. Previous routes will keep their saved pickup location.") },
        confirmButton = { TextButton(enabled = canChange, onClick = {
            confirmArchive = false
            write({ api.archiveDispatchPoint(point.id).requireSuccess() }, { nav.popBackStack() })
        }) { Text("Archive") } },
        dismissButton = { TextButton(onClick = { confirmArchive = false }) { Text("Cancel") } })
}

@Composable fun FacilityEditor(api: Api, nav: NavHostController, mode: String) {
    val scope = rememberCoroutineScope()
    val factory = mode == "factory"
    val id = mode.toIntOrNull()
    var name by rememberSaveable { mutableStateOf("") }
    var latitude by rememberSaveable { mutableStateOf<Double?>(null) }
    var longitude by rememberSaveable { mutableStateOf<Double?>(null) }
    var fit by rememberSaveable { mutableIntStateOf(0) }
    var initialized by rememberSaveable { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var errors by remember { mutableStateOf<Map<String,List<String>>>(emptyMap()) }
    var busy by remember { mutableStateOf(false) }
    var unconfirmed by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(reload) {
        try {
            val data = api.dispatchNetwork()
            val point = data.points.firstOrNull { it.id == id }
            if (id != null && point == null) {
                error = "This dispatch point is no longer active."
                return@LaunchedEffect
            }
            if (!initialized || unconfirmed) {
                name = point?.name.orEmpty()
                latitude = if (factory) data.factory?.latitude else point?.latitude ?: data.factory?.latitude
                longitude = if (factory) data.factory?.longitude else point?.longitude ?: data.factory?.longitude
                fit++
            }
            initialized = true
            unconfirmed = false
            error = null
        } catch (failure: Exception) { error = readable(failure, Operation.DISPATCH_POINT) }
    }
    val lat = latitude
    val lon = longitude
    val pin = if (lat != null && lon != null) MapPin(if (factory) "factory" else "dispatch", name.ifBlank {
        if (factory) "Factory" else "Dispatch point"
    }, lat, lon) else null
    val canEdit = initialized && !busy && !unconfirmed
    val position: (Double, Double) -> Unit = { newLat, newLon ->
        latitude = newLat; longitude = newLon; errors -= "location"
    }
    Screen(if (factory) "Factory location" else if (id == null) "New dispatch point" else "Edit dispatch point", { nav.popBackStack() }) {
        if (!factory) ValidatedField(name, { name = it; errors -= "name" }, "Dispatch point name", errors["name"]?.firstOrNull(), enabled = canEdit)
        Text("Tap the map or drag the pin to set the pickup location.")
        ErrorNotice(errors["location"]?.firstOrNull())
        ErrorNotice(error) { if (unconfirmed && id == null && !factory) nav.popBackStack() else reload++ }
        pin?.let { Text(locationText(it.latitude, it.longitude)) }
        EmbeddedMap(listOfNotNull(pin), Modifier.weight(1f).fillMaxWidth(), onTap = position.takeIf { canEdit },
            fitRequest = fit, draggablePinId = pin?.id ?: if (factory) "factory" else "dispatch",
            onPinMoved = position.takeIf { canEdit })
        Button(enabled = canEdit && lat != null && lon != null && (lat != 0.0 || lon != 0.0) &&
            (factory || name.trim().length in 2..150), onClick = {
            if (lat == null || lon == null) return@Button
            busy = true
            error = null
            scope.launch {
                try {
                    val input = NamedDispatchPointInput(name.trim(), lat, lon)
                    if (factory) api.saveFactory(DispatchPointInput(lat, lon))
                    else if (id == null) api.createDispatchPoint(input)
                    else api.updateDispatchPoint(id, input)
                    nav.popBackStack()
                } catch (failure: Exception) {
                    val mapped = Diagnostics.failure(failure, Operation.DISPATCH_POINT)
                    unconfirmed = mapped.code == "write_unconfirmed"
                    errors = mapped.problem?.errors.orEmpty()
                    error = Diagnostics.message(mapped)
                } finally { busy = false }
            }
        }, modifier = Modifier.fillMaxWidth()) { Text("Save location") }
        Spacer(Modifier.height(4.dp))
    }
}

private fun locationText(latitude: Double, longitude: Double) = String.format(Locale.US, "%.6f, %.6f", latitude, longitude)
