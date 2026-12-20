package com.distribution.mobile

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.IntentSenderRequest
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.navigation.NavHostController
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.distribution.mobile.core.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect
import java.util.Locale

@Composable fun StoresScreen(api: Api, user: User, nav: NavHostController) {
    var search by rememberSaveable { mutableStateOf("") }; var size by rememberSaveable { mutableStateOf("All") }
    var clusterId by rememberSaveable { mutableStateOf<String?>(null) }
    var clusterLabel by rememberSaveable { mutableStateOf("All") }
    var pickCluster by rememberSaveable { mutableStateOf(false) }
    var page by rememberSaveable { mutableIntStateOf(1) }; var data by remember(search, size, page, clusterId) { mutableStateOf<Page<Store>?>(null) }; var error by remember(search, size, page, clusterId) { mutableStateOf<String?>(null) }; var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(search, size, page, reload, clusterId) {
        try { data = api.stores(search.takeIf { it.isNotBlank() }, size.takeUnless { it == "All" }, page = page,
            clusterId = clusterId?.takeIf { it.isNotEmpty() }, unclustered = true.takeIf { clusterId == "" }); error = null }
        catch (failure: Exception) { error = regionError(failure, Operation.STORES) }
    }
    var mapReload by remember { mutableIntStateOf(0) }
    val dispatch = dispatchLookup(api, mapReload)
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val scope = rememberCoroutineScope()
    val select: (String?) -> Unit = { id ->
        selected = id
        val index = data?.items?.indexOfFirst { it.id == id } ?: -1
        if (index >= 0) scope.launch { listState.scrollToItem(index + 1) }
    }
    Screen("Stores", { nav.popBackStack() }, actions = {
        if (user.can("stores.create")) AddAction("Add store") { nav.navigate("store/new") }
    }) {
        ListWithMapLayout(map = {
            MapPanel("Stores map", data?.items.orEmpty().map { it.pin() }, dispatch, data == null,
                selected, select, if (user.can("allocations.update")) ({ nav.navigate("dispatch-point") }) else null,
                { mapReload++; if (data == null && error != null) reload++ }, dataError = error.takeIf { data == null })
        }) {
            LazyColumn(Modifier.fillMaxSize(), state = listState, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    OutlinedTextField(search, { search = it; page = 1 }, label = { Text("Search stores") },
                        singleLine = true, modifier = Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf("All", "Small", "Medium", "Large").forEach {
                            FilterChip(size == it, onClick = { size = it; page = 1 }, label = { Text(it) })
                        }
                    }
                    OutlinedButton(onClick = { pickCluster = true }) { Text("Cluster · $clusterLabel") }
                    RegionNotice(error) { reload++ }
                    if (data == null && error == null) CircularProgressIndicator()
                    if (data?.items?.isEmpty() == true) EmptyRegion("No stores found")
                }
                data?.let { result ->
                    items(result.items, key = { it.id }) { store ->
                        StoreSummary(store, dispatch.point?.pin(), selected == store.id) {
                            selected = store.id
                            nav.navigate("store/${store.id}")
                        }
                    }
                    item { PageFooter(page, result) { page = it } }
                }
            }
        }
    }
    if (pickCluster) ClusterPicker(api, { pickCluster = false }, shortcuts = listOf("All", "Unclustered"),
        onShortcut = {
            clusterId = if (it == "Unclustered") "" else null
            clusterLabel = it
            page = 1
            pickCluster = false
        }, onSelect = {
            clusterId = it.single().id
            clusterLabel = it.single().name
            page = 1
            pickCluster = false
        })

}

@Composable fun StoreDetail(api: Api, user: User, nav: NavHostController, id: String) {
    var store by remember { mutableStateOf<Store?>(null) }; var error by remember { mutableStateOf<String?>(null) }; var reload by remember { mutableIntStateOf(0) }; var confirm by remember { mutableStateOf(false) }; val scope = rememberCoroutineScope(); val context = LocalContext.current
    var busy by remember { mutableStateOf(false) }
    var unconfirmed by remember { mutableStateOf(false) }
    LaunchedEffect(id, reload) { try { store = api.store(id); error = null; unconfirmed = false } catch (e: Exception) { error = regionError(e, Operation.STORES, detail = true) } }
    var mapReload by remember { mutableIntStateOf(0) }
    val dispatch = dispatchLookup(api, mapReload)
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    Screen("Store", { nav.popBackStack() }) {
        ListWithMapLayout(map = {
            MapPanel("Store map", listOfNotNull(store?.pin()), dispatch, store == null, selected, { selected = it },
                if (user.can("allocations.update")) ({ nav.navigate("dispatch-point") }) else null,
                { mapReload++; if (store == null && error != null) reload++ }, dataError = error.takeIf { store == null })
        }) {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item { RegionNotice(error) { reload++ } }
                if (store == null && error == null) item { CircularProgressIndicator() }
                store?.let { s -> item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(s.name, style = MaterialTheme.typography.headlineSmall)
                        Text(s.sizeCategory)
                        Text(s.clusterName ?: "Unclustered")
                        s.representativeName?.let { Text("Representative · $it") }
                        Text(s.phoneNumber)
                        s.address?.let { Text(it) }
                        Text(String.format(Locale.US, "%.6f, %.6f", s.latitude, s.longitude))
                        Text("GPS accuracy: ±${s.gpsAccuracyMeters ?: "?"} m")
                        OutlinedButton(onClick = {
                            if (!openMapIntent(context, DeliveryRoutes.destinationUrl(s.pin())))
                                error = Diagnostics.message(Diagnostics.deviceFailure("navigation_unavailable", Operation.NAVIGATION))
                        }) { Text("Open in Maps") }
                        if (user.can("stores.update")) {
                            Button(onClick = { nav.navigate("store/$id/edit") }) { Text("Edit") }
                            OutlinedButton(enabled = !busy && !unconfirmed, onClick = { confirm = true }) {
                                Text(if (s.isActive) "Deactivate" else "Activate")
                            }
                        }
                    }
                } }
            }
        }
    }
    if (confirm && store != null) AlertDialog(onDismissRequest = { if (!busy) confirm = false },
        title = { Text("Change store status?") }, confirmButton = {
            TextButton(enabled = !busy, onClick = { scope.launch {
                busy = true
                try { api.storeStatus(id, StatusInput(!store!!.isActive)).requireSuccess(); reload++ }
                catch (failure: Exception) {
                    val mapped = Diagnostics.failure(failure, Operation.STORES)
                    unconfirmed = mapped.code == "write_unconfirmed"
                    error = Diagnostics.message(mapped)
                } finally { busy = false; confirm = false }
            } }) { Text("Confirm") }
        }, dismissButton = { TextButton(enabled = !busy, onClick = { confirm = false }) { Text("Cancel") } })
}

@Composable fun StoreForm(api: Api, nav: NavHostController, id: String?, vm: StoreGpsViewModel = hiltViewModel()) {
    val context = LocalContext.current; val scope = rememberCoroutineScope()
    val gpsState by vm.state.collectAsStateWithLifecycle()
    var name by rememberSaveable { mutableStateOf("") }; var size by rememberSaveable { mutableStateOf("Small") }; var address by rememberSaveable { mutableStateOf("") }; var phone by rememberSaveable { mutableStateOf("") }
    var representativeName by rememberSaveable { mutableStateOf("") }
    var originalClusterId by rememberSaveable { mutableStateOf<String?>(null) }
    var chosenClusterId by rememberSaveable { mutableStateOf<String?>(null) }
    var chosenClusterName by rememberSaveable { mutableStateOf<String?>(null) }
    var pickCluster by rememberSaveable { mutableStateOf(false) }
    var lat by rememberSaveable { mutableStateOf<Double?>(null) }; var lng by rememberSaveable { mutableStateOf<Double?>(null) }; var accuracy by rememberSaveable { mutableStateOf<Float?>(null) }
    var busy by remember { mutableStateOf(false) }; var error by remember { mutableStateOf<String?>(null) }; var duplicate by remember { mutableStateOf<List<DuplicateStore>>(emptyList()) }; var acceptedAccuracy by remember { mutableStateOf(false) }; var rationale by remember { mutableStateOf(false) }; var denied by remember { mutableStateOf(false) }
    var loaded by remember(id) { mutableStateOf(id == null) }
    var reload by remember { mutableIntStateOf(0) }
    var fields by remember { mutableStateOf<Map<String, List<String>>>(emptyMap()) }
    var unconfirmed by remember { mutableStateOf(false) }
    LaunchedEffect(id, reload) { if (id != null) try { val s = api.store(id); name = s.name; size = s.sizeCategory; address = s.address.orEmpty(); phone = s.phoneNumber; representativeName = s.representativeName.orEmpty(); lat = s.latitude; lng = s.longitude; accuracy = s.gpsAccuracyMeters; originalClusterId = s.clusterId; chosenClusterId = s.clusterId; chosenClusterName = s.clusterName; acceptedAccuracy = true; loaded = true; error = null } catch (e: Exception) { error = readable(e, Operation.STORES) } }
    LaunchedEffect(gpsState.fix) { gpsState.fix?.let { lat = it.latitude; lng = it.longitude; accuracy = it.accuracy; acceptedAccuracy = it.accuracy <= 25f } }
    val settingsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) vm.checkSettings() else error = "Enable precise location to capture the store GPS fix"
    }
    LaunchedEffect(vm) { vm.settingsEvents.collect { status -> when (status) { is LocationSettingsState.ResolutionRequired -> settingsLauncher.launch(IntentSenderRequest.Builder(status.resolution).build()); LocationSettingsState.Unavailable -> { context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)); error = "Enable location services, then tap Capture GPS again" }; LocationSettingsState.Ready -> Unit } } }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants -> if (grants[Manifest.permission.ACCESS_FINE_LOCATION] == true) vm.checkSettings() else denied = true }
    val valid = name.trim().length in 2..150 && representativeName.trim().length <= 150 && phone.trim().length >= 10 && lat != null && lng != null && accuracy != null && (accuracy!! <= 25 || acceptedAccuracy || gpsState.accepted)
    fun save(confirmDuplicate: Boolean = false) {
        if (!valid || busy || unconfirmed) return
        busy = true
        fields = emptyMap()
        error = null
        duplicate = emptyList()
        scope.launch {
            try {
                val body = StoreInput(name.trim(), size, address.trim().ifBlank { null }, phone.trim(), lat!!, lng!!, accuracy,
                    if (chosenClusterId != originalClusterId) ClusterSelection(chosenClusterId, originalClusterId) else null,
                    representativeName = representativeName.trim())
                if (id == null) api.createStore(confirmDuplicate, body) else api.updateStore(id, body)
                nav.popBackStack()
            } catch (failure: Exception) {
                val mapped = Diagnostics.failure(failure, Operation.STORES)
                fields = mapped.problem?.errors.orEmpty()
                if (id == null && !confirmDuplicate) duplicate = mapped.problem?.duplicates.orEmpty()
                unconfirmed = mapped.code == "write_unconfirmed"
                error = Diagnostics.message(mapped)
            } finally { busy = false }
        }
    }
    Screen(if (id == null) "Add Store" else "Edit Store", { nav.popBackStack() }) {
        if (!loaded) {
            ErrorNotice(error) { reload++ }
            if (error == null) CircularProgressIndicator()
            return@Screen
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ValidatedField(name, { name = it; fields -= "name" }, "Name *", fields["name"]?.firstOrNull())
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { listOf("Small", "Medium", "Large").forEach { FilterChip(size == it, onClick = { size = it }, label = { Text(it) }) } }
        ValidatedField(address, { address = it; fields -= "address" }, "Address", fields["address"]?.firstOrNull(), minLines = 2)
        ValidatedField(representativeName, { representativeName = it; fields -= "representativeName" },
            "Store representative (optional)", fields["representativeName"]?.firstOrNull()
                ?: "Use 150 characters or fewer.".takeIf { representativeName.trim().length > 150 }, enabled = !busy)
        ValidatedField(phone, { phone = it; fields -= "phoneNumber" }, "Phone number *", fields["phoneNumber"]?.firstOrNull())
        OutlinedButton(onClick = { pickCluster = true }, enabled = !busy && !unconfirmed) {
            Text("Cluster · ${chosenClusterName ?: "Unclustered"}")
        }
        Button(enabled = !gpsState.capturing, onClick = { if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED) vm.checkSettings() else rationale = true }) { Text(if (lat == null) "Capture GPS location" else "Re-capture GPS") }
        if (gpsState.capturing) { CircularProgressIndicator(); Text("Capturing high accuracy GPS… ${gpsState.accuracy?.let { "±${it.toInt()} m" } ?: ""}") }
        if (lat != null && lng != null) Text(String.format(Locale.US, "%.6f, %.6f · ±%.1f m", lat, lng, accuracy ?: 0f))
        ErrorNotice(fields["location"]?.firstOrNull())
        ErrorNotice(error ?: gpsState.error)
        if (unconfirmed) TextButton(onClick = { nav.popBackStack() }) { Text("Back to check stores") }
        Button(enabled = valid && !busy && !unconfirmed, onClick = { save() }, modifier = Modifier.fillMaxWidth()) { Text("Save") }
        }
    }
    if (pickCluster) ClusterPicker(api, { pickCluster = false }, shortcuts = listOf("Unclustered"),
        onShortcut = {
            chosenClusterId = null
            chosenClusterName = null
            pickCluster = false
        }, onSelect = {
            chosenClusterId = it.single().id
            chosenClusterName = it.single().name
            pickCluster = false
        })
    if (rationale) AlertDialog(onDismissRequest = { rationale = false }, title = { Text("Location needed") }, text = { Text("Capture the store's precise GPS coordinates for delivery planning.") }, confirmButton = { TextButton(onClick = { rationale = false; launcher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) }) { Text("Continue") } }, dismissButton = { TextButton(onClick = { rationale = false }) { Text("Cancel") } })
    if (denied) AlertDialog(onDismissRequest = { denied = false }, title = { Text("Location permission denied") }, text = { Text("Allow precise location in app settings to add a store.") }, confirmButton = { TextButton(onClick = { denied = false; context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))) }) { Text("Settings") } }, dismissButton = { TextButton(onClick = { denied = false }) { Text("Close") } })
    if (gpsState.fix != null && gpsState.fix!!.accuracy > 25f && !gpsState.accepted) AlertDialog(onDismissRequest = {}, title = { Text("Low GPS accuracy") }, text = { Text("Current accuracy is ±${accuracy?.toInt()} m. Retry outdoors or use this fix.") }, confirmButton = { TextButton(onClick = { vm.useAnyway() }) { Text("Use anyway") } }, dismissButton = { TextButton(onClick = vm::checkSettings) { Text("Retry") } })
    if (duplicate.isNotEmpty()) AlertDialog(onDismissRequest = { duplicate = emptyList(); error = null },
        title = { Text("Possible duplicate") }, text = { Text(duplicate.joinToString { it.name + " · " + it.phoneNumber }) },
        confirmButton = { TextButton(enabled = !busy, onClick = { save(confirmDuplicate = true) }) { Text("Save anyway") } },
        dismissButton = { TextButton(onClick = { duplicate = emptyList(); error = null }) { Text("Cancel") } })
}
