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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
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
            MapPanel("Stores map", data?.items.orEmpty().map { it.pin() }, null, data == null,
                selected, select, if (user.can("allocations.update")) ({ nav.navigate("dispatch-point") }) else null,
                { reload++ }, dataError = error.takeIf { data == null },
                otherOrigins = data?.items.orEmpty().mapNotNull { it.dispatchOrigin?.pin() })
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
                        StoreSummary(store, store.dispatchOrigin?.pin(), selected == store.id) {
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
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    Screen("Store", { nav.popBackStack() }) {
        ListWithMapLayout(map = {
            MapPanel("Store map", listOfNotNull(store?.pin()), store?.dispatchOrigin?.pin(), store == null, selected, { selected = it },
                if (user.can("allocations.update")) ({ nav.navigate("dispatch-point") }) else null,
                { reload++ }, dataError = error.takeIf { store == null })
        }) {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item { RegionNotice(error) { reload++ } }
                if (store == null && error == null) item { CircularProgressIndicator() }
                store?.let { s -> item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        EntityPhoto(s.imageId, PhotoKind.Store, 96.dp)
                        Text(s.name, style = MaterialTheme.typography.headlineSmall)
                        if (user.can("stores.image.update") || user.can("stores.image.update_own") && s.createdBy == user.id)
                            TextButton(onClick = { nav.navigate("photo/store/$id/${s.imageId ?: "none"}") }) { Text("Edit photo") }
                        if (s.isActive && user.can("deliveries.create"))
                            Button(onClick = { nav.navigate("direct/new/$id") }) { Text("Record delivery") }
                        Text(s.sizeCategory)
                        Text(s.clusterName ?: "Unclustered")
                        Text(s.dispatchOrigin?.name ?: "No dispatch point assigned")
                        s.representativeName?.let { Text("Representative · $it") }
                        Text(s.phoneNumber)
                        s.address?.let { Text(it) }
                        if (user.can("deliveries.read") || user.can("deliveries.read_own")) RecentStoreDeliveries(api, nav, id)
                        Text(String.format(Locale.US, "%.6f, %.6f", s.latitude, s.longitude))
                        s.gpsAccuracyMeters?.let { Text("Captured GPS accuracy: ±$it m") }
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

@Composable fun StoreForm(api: Api, nav: NavHostController, id: String?, vm: StoreGpsViewModel = hiltViewModel(), user: User? = null) {
    var photo by remember { mutableStateOf(PhotoEdit()) }
    var imageId by rememberSaveable { mutableStateOf<String?>(null) }
    var creator by rememberSaveable { mutableStateOf<String?>(null) }
    var savedStoreId by rememberSaveable { mutableStateOf<String?>(null) }
    var showSaved by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current; val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val gpsState by vm.state.collectAsStateWithLifecycle()
    var name by rememberSaveable { mutableStateOf("") }; var size by rememberSaveable { mutableStateOf("Small") }; var address by rememberSaveable { mutableStateOf("") }; var phone by rememberSaveable { mutableStateOf("") }
    var representativeName by rememberSaveable { mutableStateOf("") }
    var originalClusterId by rememberSaveable { mutableStateOf<String?>(null) }
    var chosenClusterId by rememberSaveable { mutableStateOf<String?>(null) }
    var chosenClusterName by rememberSaveable { mutableStateOf<String?>(null) }
    var pickCluster by rememberSaveable { mutableStateOf(false) }
    var lat by rememberSaveable { mutableStateOf<Double?>(null) }; var lng by rememberSaveable { mutableStateOf<Double?>(null) }; var accuracy by rememberSaveable { mutableStateOf<Float?>(null) }
    var busy by remember { mutableStateOf(false) }; var error by remember { mutableStateOf<String?>(null) }; var duplicate by remember { mutableStateOf<List<DuplicateStore>>(emptyList()) }; var rationale by remember { mutableStateOf(false) }; var denied by remember { mutableStateOf(false) }
    var acceptedAccuracy by rememberSaveable { mutableStateOf(false) }
    var adjusted by rememberSaveable { mutableStateOf(false) }
    var fitRequest by rememberSaveable { mutableIntStateOf(0) }
    var loaded by rememberSaveable(id) { mutableStateOf(id == null) }
    var reload by remember { mutableIntStateOf(0) }
    var fields by remember { mutableStateOf<Map<String, List<String>>>(emptyMap()) }
    var unconfirmed by remember { mutableStateOf(false) }
    LaunchedEffect(id, reload) { if (id != null && !loaded) try { val s = api.store(id); imageId = s.imageId; creator = s.createdBy; name = s.name; size = s.sizeCategory; address = s.address.orEmpty(); phone = s.phoneNumber; representativeName = s.representativeName.orEmpty(); lat = s.latitude; lng = s.longitude; accuracy = s.gpsAccuracyMeters; originalClusterId = s.clusterId; chosenClusterId = s.clusterId; chosenClusterName = s.clusterName; acceptedAccuracy = true; loaded = true; error = null } catch (e: Exception) { error = readable(e, Operation.STORES) } }
    LaunchedEffect(gpsState.fix) {
        gpsState.fix?.let {
            lat = it.latitude
            lng = it.longitude
            accuracy = it.accuracy
            acceptedAccuracy = it.accuracy <= 25f
            adjusted = false
            fields -= "location"
            fitRequest++
            vm.consumeFix(it)
        }
    }
    val settingsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) vm.checkSettings() else error = "Enable precise location to capture the store GPS fix"
    }
    LaunchedEffect(vm) { vm.settingsEvents.collect { status -> when (status) { is LocationSettingsState.ResolutionRequired -> settingsLauncher.launch(IntentSenderRequest.Builder(status.resolution).build()); LocationSettingsState.Unavailable -> { context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)); error = "Enable location services, then tap Capture GPS again" }; LocationSettingsState.Ready -> Unit } } }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants -> if (grants[Manifest.permission.ACCESS_FINE_LOCATION] == true) vm.checkSettings() else denied = true }
    val pin = lat?.let { latitude -> lng?.let { longitude -> MapPin("store-location", "Store location", latitude, longitude) } }
    val valid = name.trim().length in 2..150 && representativeName.trim().length <= 150 &&
        phone.trim().length >= 10 && pin != null && (pin.latitude != 0.0 || pin.longitude != 0.0) &&
        accuracy != null && (acceptedAccuracy || adjusted) && !gpsState.capturing && gpsState.fix == null
    fun save(confirmDuplicate: Boolean = false) {
        if (busy || unconfirmed || pin == null || !valid && savedStoreId == null) return
        val body = StoreInput(name.trim(), size, address.trim().ifBlank { null }, phone.trim(), pin.latitude, pin.longitude, accuracy,
            if (chosenClusterId != originalClusterId) ClusterSelection(chosenClusterId, originalClusterId) else null,
            representativeName = representativeName.trim())
        busy = true
        fields = emptyMap()
        error = null
        duplicate = emptyList()
        scope.launch {
            try {
                if (savedStoreId == null) savedStoreId = if (id == null) api.createStore(confirmDuplicate, body).id else api.updateStore(id, body).id
                if (photo.changed) photo.save(api, PhotoKind.Store, savedStoreId)
                if (id == null && user?.can("deliveries.create") == true) showSaved = true else nav.popBackStack()
            } catch (failure: Exception) {
                val mapped = Diagnostics.failure(failure, Operation.STORES)
                fields = mapped.problem?.errors.orEmpty()
                if (id == null && !confirmDuplicate) duplicate = mapped.problem?.duplicates.orEmpty()
                unconfirmed = mapped.code == "write_unconfirmed"
                if (savedStoreId != null) {
                    unconfirmed = false
                    error = "Store saved. The photo couldn’t be uploaded. You can add it from store details."
                    showSaved = true
                } else error = Diagnostics.message(mapped)
            } finally { busy = false }
        }
    }
    Screen(if (id == null) "Add Store" else "Edit Store", { nav.popBackStack() }) {
        if (!loaded) {
            ErrorNotice(error) { reload++ }
            if (error == null) CircularProgressIndicator()
            return@Screen
        }
        val canEditLocation = !busy && !unconfirmed && !gpsState.capturing && gpsState.fix == null
        ListWithMapLayout(map = if (pin != null) ({
            Column(Modifier.fillMaxSize().testTag("store-location-map"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Drag the pin to the store entrance.", style = MaterialTheme.typography.labelLarge)
                EmbeddedMap(
                    listOf(pin), Modifier.weight(1f).fillMaxWidth().clip(MaterialTheme.shapes.medium),
                    fitRequest = fitRequest, draggablePinId = pin.id,
                    onPinMoved = if (canEditLocation) ({ latitude, longitude ->
                        lat = latitude
                        lng = longitude
                        adjusted = true
                        fields -= "location"
                    }) else null
                )
            }
        }) else null) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (user?.can("stores.image.update") == true || user?.can("stores.image.update_own") == true && (id == null || creator == user.id))
                    ImagePickerField(imageId, PhotoKind.Store, photo, { photo = it }, !busy)
                ValidatedField(name, { name = it; fields -= "name" }, "Name *", fields["name"]?.firstOrNull())
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("Small", "Medium", "Large").forEach { FilterChip(size == it, onClick = { size = it }, label = { Text(it) }) }
                }
                ValidatedField(address, { address = it; fields -= "address" }, "Address", fields["address"]?.firstOrNull(), minLines = 2)
                ValidatedField(representativeName, { representativeName = it; fields -= "representativeName" },
                    "Store representative (optional)", fields["representativeName"]?.firstOrNull()
                        ?: "Use 150 characters or fewer.".takeIf { representativeName.trim().length > 150 }, enabled = !busy)
                ValidatedField(phone, { phone = it; fields -= "phoneNumber" }, "Phone number *", fields["phoneNumber"]?.firstOrNull())
                OutlinedButton(onClick = { pickCluster = true }, enabled = !busy && !unconfirmed) {
                    Text("Cluster · ${chosenClusterName ?: "Unclustered"}")
                }
                Button(enabled = canEditLocation, onClick = {
                    focus.clearFocus()
                    keyboard?.hide()
                    error = null
                    if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED)
                        vm.checkSettings()
                    else rationale = true
                }) { Text(if (pin == null) "Capture GPS location" else "Re-capture GPS") }
                if (gpsState.capturing) {
                    CircularProgressIndicator()
                    Text("Capturing high accuracy GPS… ${gpsState.accuracy?.let { "±${it.toInt()} m" } ?: ""}")
                }
                if (pin != null) {
                    Text(String.format(Locale.US, "%.6f, %.6f", pin.latitude, pin.longitude), Modifier.testTag("store-coordinates"))
                    accuracy?.let { Text(String.format(Locale.US, "Captured GPS accuracy: ±%.1f m", it)) }
                    if (adjusted) Text("Location adjusted")
                    if (!acceptedAccuracy && !adjusted && !gpsState.capturing && gpsState.fix == null) {
                        Text("Low GPS accuracy. Drag the pin to correct it, or capture again.")
                        OutlinedButton(enabled = canEditLocation, onClick = { acceptedAccuracy = true }) {
                            Text("Use captured location")
                        }
                    }
                }
                ErrorNotice(fields["location"]?.firstOrNull())
                ErrorNotice(error ?: gpsState.error)
                if (unconfirmed) TextButton(onClick = { nav.popBackStack() }) { Text("Back to check stores") }
                Button(enabled = (valid || savedStoreId != null) && !busy && !unconfirmed, onClick = { save() }, modifier = Modifier.fillMaxWidth()) { Text(if (savedStoreId != null) "Retry photo" else "Save") }
            }
        }
    }
    if (showSaved) AlertDialog(onDismissRequest = {}, title = { Text("Store saved") },
        text = { error?.let { Text(it) } }, confirmButton = {
            if (id == null && user?.can("deliveries.create") == true) TextButton(enabled = !busy, onClick = {
                val destination = savedStoreId ?: return@TextButton
                nav.popBackStack()
                nav.navigate("direct/new/$destination")
            }) { Text("Record delivery now") }
            else TextButton(enabled = !busy, onClick = { nav.popBackStack() }) { Text("Done") }
        }, dismissButton = {
            if (error != null && photo.changed) TextButton(enabled = !busy, onClick = { save() }) { Text("Retry") }
            if (id == null && user?.can("deliveries.create") == true) TextButton(enabled = !busy, onClick = { nav.popBackStack() }) { Text("Done") }
        })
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
    if (duplicate.isNotEmpty()) AlertDialog(onDismissRequest = { duplicate = emptyList(); error = null },
        title = { Text("Possible duplicate") }, text = { Text(duplicate.joinToString { it.name + " · " + it.phoneNumber }) },
        confirmButton = { TextButton(enabled = !busy, onClick = { save(confirmDuplicate = true) }) { Text("Save anyway") } },
        dismissButton = { TextButton(onClick = { duplicate = emptyList(); error = null }) { Text("Cancel") } })
}
