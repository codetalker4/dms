package com.distribution.mobile

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.IntentSenderRequest
import androidx.compose.foundation.clickable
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
import kotlinx.serialization.json.Json
import retrofit2.HttpException
import java.util.Locale

@Composable fun StoresScreen(api: Api, user: User, nav: NavHostController) {
    var search by rememberSaveable { mutableStateOf("") }; var size by rememberSaveable { mutableStateOf("All") }
    var page by rememberSaveable { mutableIntStateOf(1) }; var data by remember { mutableStateOf<Page<Store>?>(null) }; var error by remember { mutableStateOf<String?>(null) }; var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(search, size, page, reload) { data = null; error = null; try { data = api.stores(search.takeIf { it.isNotBlank() }, size.takeUnless { it == "All" }, page = page) } catch (e: Exception) { error = readable(e) } }
    Screen("Stores", { nav.popBackStack() }) {
        OutlinedTextField(search, { search = it; page = 1 }, label = { Text("Search stores") }, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) { listOf("All", "Small", "Medium", "Large").forEach { FilterChip(size == it, onClick = { size = it; page = 1 }, label = { Text(it) }) } }
        if (user.can("stores.create")) Button(onClick = { nav.navigate("store/new") }) { Text("Add store") }
        ErrorNotice(error) { reload++ }
        if (data == null && error == null) CircularProgressIndicator()
        if (data?.items?.isEmpty() == true) Text("No stores found")
        data?.let { result ->
            LazyColumn(modifier = Modifier.weight(1f)) { items(result.items) { store -> ListItem(headlineContent = { Text(store.name) }, supportingContent = { Text("${store.sizeCategory} · ${store.phoneNumber}") }, modifier = Modifier.clickable { nav.navigate("store/${store.id}") }) } }
            Row { if (page > 1) TextButton(onClick = { page-- }) { Text("Previous") }; Text("Page $page"); if (page * result.pageSize < result.totalCount) TextButton(onClick = { page++ }) { Text("Next") } }
            MapPanel(result.items.map { it.pin() }, nav, "Stores map")
        }
    }
}

@Composable fun StoreDetail(api: Api, user: User, nav: NavHostController, id: String) {
    var store by remember { mutableStateOf<Store?>(null) }; var error by remember { mutableStateOf<String?>(null) }; var reload by remember { mutableIntStateOf(0) }; var confirm by remember { mutableStateOf(false) }; val scope = rememberCoroutineScope(); val context = LocalContext.current
    LaunchedEffect(id, reload) { try { store = api.store(id); error = null } catch (e: Exception) { error = readable(e) } }
    Screen("Store", { nav.popBackStack() }) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ErrorNotice(error) { reload++ }; if (store == null && error == null) CircularProgressIndicator()
        store?.let { s ->
            Text(s.name, style = MaterialTheme.typography.headlineSmall); Text(s.sizeCategory); Text(s.phoneNumber); s.address?.let { Text(it) }
            Text(String.format(Locale.US, "%.6f, %.6f", s.latitude, s.longitude)); Text("GPS accuracy: ±${s.gpsAccuracyMeters ?: "?"} m")
            OutlinedButton(onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:${s.latitude},${s.longitude}?q=${s.latitude},${s.longitude}"))) }) { Text("Open in Maps") }
            MapPanel(listOf(s.pin()), nav, "Store location")
            if (user.can("stores.update")) {
                Button(onClick = { nav.navigate("store/$id/edit") }) { Text("Edit") }
                OutlinedButton(onClick = { confirm = true }) { Text(if (s.isActive) "Deactivate" else "Activate") }
            }
        }
        }
    }
    if (confirm && store != null) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("Change store status?") }, confirmButton = { TextButton(onClick = { scope.launch { try { api.storeStatus(id, StatusInput(!store!!.isActive)); reload++ } catch (e: Exception) { error = readable(e) }; confirm = false } }) { Text("Confirm") } }, dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } })
}

@Composable fun StoreForm(api: Api, nav: NavHostController, id: String?, vm: StoreGpsViewModel = hiltViewModel()) {
    val context = LocalContext.current; val scope = rememberCoroutineScope()
    val gpsState by vm.state.collectAsStateWithLifecycle()
    var name by rememberSaveable { mutableStateOf("") }; var size by rememberSaveable { mutableStateOf("Small") }; var address by rememberSaveable { mutableStateOf("") }; var phone by rememberSaveable { mutableStateOf("") }
    var lat by rememberSaveable { mutableStateOf<Double?>(null) }; var lng by rememberSaveable { mutableStateOf<Double?>(null) }; var accuracy by rememberSaveable { mutableStateOf<Float?>(null) }
    var busy by remember { mutableStateOf(false) }; var error by remember { mutableStateOf<String?>(null) }; var duplicate by remember { mutableStateOf<List<DuplicateStore>>(emptyList()) }; var acceptedAccuracy by remember { mutableStateOf(false) }; var rationale by remember { mutableStateOf(false) }; var denied by remember { mutableStateOf(false) }
    LaunchedEffect(id) { if (id != null) try { val s = api.store(id); name = s.name; size = s.sizeCategory; address = s.address.orEmpty(); phone = s.phoneNumber; lat = s.latitude; lng = s.longitude; accuracy = s.gpsAccuracyMeters; acceptedAccuracy = true } catch (e: Exception) { error = readable(e) } }
    LaunchedEffect(gpsState.fix) { gpsState.fix?.let { lat = it.latitude; lng = it.longitude; accuracy = it.accuracy; acceptedAccuracy = it.accuracy <= 25f } }
    val settingsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) vm.checkSettings() else error = "Enable precise location to capture the store GPS fix"
    }
    LaunchedEffect(vm) { vm.settingsEvents.collect { status -> when (status) { is LocationSettingsState.ResolutionRequired -> settingsLauncher.launch(IntentSenderRequest.Builder(status.resolution).build()); LocationSettingsState.Unavailable -> { context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)); error = "Enable location services, then tap Capture GPS again" }; LocationSettingsState.Ready -> Unit } } }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants -> if (grants[Manifest.permission.ACCESS_FINE_LOCATION] == true) vm.checkSettings() else denied = true }
    val valid = name.trim().length in 2..150 && phone.trim().length >= 10 && lat != null && lng != null && accuracy != null && (accuracy!! <= 25 || acceptedAccuracy || gpsState.accepted)
    Screen(if (id == null) "Add Store" else "Edit Store", { nav.popBackStack() }) {
        OutlinedTextField(name, { name = it }, label = { Text("Name *") }, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { listOf("Small", "Medium", "Large").forEach { FilterChip(size == it, onClick = { size = it }, label = { Text(it) }) } }
        OutlinedTextField(address, { address = it }, label = { Text("Address") }, minLines = 2, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(phone, { phone = it }, label = { Text("Phone number *") }, modifier = Modifier.fillMaxWidth())
        Button(enabled = !gpsState.capturing, onClick = { if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED) vm.checkSettings() else rationale = true }) { Text(if (lat == null) "Capture GPS location" else "Re-capture GPS") }
        if (gpsState.capturing) { CircularProgressIndicator(); Text("Capturing high accuracy GPS… ${gpsState.accuracy?.let { "±${it.toInt()} m" } ?: ""}") }
        if (lat != null && lng != null) Text(String.format(Locale.US, "%.6f, %.6f · ±%.1f m", lat, lng, accuracy ?: 0f))
        ErrorNotice(error ?: gpsState.error)
        Button(enabled = valid && !busy, onClick = { scope.launch { busy = true; error = null; try { val body = StoreInput(name.trim(), size, address.trim().ifBlank { null }, phone.trim(), lat!!, lng!!, accuracy); if (id == null) api.createStore(false, body) else api.updateStore(id, body); nav.popBackStack() } catch (e: HttpException) { if (e.code() == 409) { duplicate = try { Json { ignoreUnknownKeys = true }.decodeFromString<Problem>(e.response()?.errorBody()?.string().orEmpty()).duplicates } catch (_: Exception) { emptyList() }; error = "Possible duplicate store" } else error = readable(e) } catch (e: Exception) { error = readable(e) }; busy = false } }, modifier = Modifier.fillMaxWidth()) { Text("Save") }
    }
    if (rationale) AlertDialog(onDismissRequest = { rationale = false }, title = { Text("Location needed") }, text = { Text("Capture the store's precise GPS coordinates for delivery planning.") }, confirmButton = { TextButton(onClick = { rationale = false; launcher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) }) { Text("Continue") } }, dismissButton = { TextButton(onClick = { rationale = false }) { Text("Cancel") } })
    if (denied) AlertDialog(onDismissRequest = { denied = false }, title = { Text("Location permission denied") }, text = { Text("Allow precise location in app settings to add a store.") }, confirmButton = { TextButton(onClick = { denied = false; context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))) }) { Text("Settings") } }, dismissButton = { TextButton(onClick = { denied = false }) { Text("Close") } })
    if (gpsState.fix != null && gpsState.fix!!.accuracy > 25f && !gpsState.accepted) AlertDialog(onDismissRequest = {}, title = { Text("Low GPS accuracy") }, text = { Text("Current accuracy is ±${accuracy?.toInt()} m. Retry outdoors or use this fix.") }, confirmButton = { TextButton(onClick = { vm.useAnyway() }) { Text("Use anyway") } }, dismissButton = { TextButton(onClick = vm::checkSettings) { Text("Retry") } })
    if (duplicate.isNotEmpty() || (error == "Possible duplicate store" && id == null)) AlertDialog(onDismissRequest = { duplicate = emptyList(); error = null }, title = { Text("Possible duplicate") }, text = { Text(duplicate.joinToString { it.name + " · " + it.phoneNumber }.ifBlank { "A similar store already exists" }) }, confirmButton = { TextButton(onClick = { scope.launch { try { api.createStore(true, StoreInput(name.trim(), size, address.trim().ifBlank { null }, phone.trim(), lat!!, lng!!, accuracy)); nav.popBackStack() } catch (e: Exception) { error = readable(e) }; duplicate = emptyList() } }) { Text("Save anyway") } }, dismissButton = { TextButton(onClick = { duplicate = emptyList(); error = null }) { Text("Cancel") } })
}
