package com.distribution.mobile

import android.Manifest
import android.content.pm.PackageManager
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavHostController
import com.distribution.mobile.core.*
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.math.BigDecimal
import java.util.UUID
import javax.inject.Inject

@Serializable
data class DeliveryDraftLine(val product: DeliveryCatalogItem, val quantity: String = "1", val price: String = product.suggestedPrice) {
    fun valid() = quantity.toIntOrNull()?.let { it in 1..product.availableQuantity } == true && priceValid()
    fun priceValid() = price.toBigDecimalOrNull()?.let { value ->
        value.signum() > 0 && value.scale() <= 2 && value <= BigDecimal("9999999999.99") &&
            product.minPrice?.toBigDecimal()?.let { value >= it } != false &&
            product.maxPrice?.toBigDecimal()?.let { value <= it } != false
    } == true
    fun total() = (price.toBigDecimalOrNull() ?: BigDecimal.ZERO) * (quantity.toIntOrNull() ?: 0).toBigDecimal()
}

@HiltViewModel
class DirectDeliveryViewModel @Inject constructor(
    private val api: Api, private val gps: GpsCapture, private val saved: SavedStateHandle
) : ViewModel() {
    private val drafts = MutableStateFlow(saved.get<String>("lines")?.let { Json.decodeFromString<List<DeliveryDraftLine>>(it) }.orEmpty())
    val lines = drafts.asStateFlow()
    val notes = saved.getStateFlow("notes", "")
    val pending = saved.getStateFlow<String?>("pending", null)
    val busy = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)
    val shortfalls = MutableStateFlow<List<StockShortfall>>(emptyList())
    val gpsFix = MutableStateFlow<GpsFix?>(null)
    val locating = MutableStateFlow(false)
    val duplicate = MutableStateFlow<DirectDelivery?>(null)
    val completedId = saved.getStateFlow<String?>("completed", null)

    fun update(entries: List<DeliveryDraftLine>) {
        if (busy.value || pending.value != null || entries.size > 50) return
        drafts.value = entries
        saved["lines"] = Json.encodeToString(entries)
    }

    fun notes(value: String) { if (!busy.value && pending.value == null) saved["notes"] = value.take(500) }

    fun capture() {
        if (locating.value) return
        locating.value = true
        viewModelScope.launch {
            try { gpsFix.value = gps.capture {} }
            catch (failure: CancellationException) { throw failure }
            catch (_: Exception) { error.value = "Couldn’t capture location. You can continue without it." }
            finally { locating.value = false }
        }
    }

    fun submit(storeId: String, confirmedDuplicate: Boolean = false) {
        if (busy.value || completedId.value != null) return
        busy.value = true
        error.value = null
        val retry = pending.value
        viewModelScope.launch {
            try {
                if (retry == null && !confirmedDuplicate) {
                    duplicate.value = api.myStoreDeliveries(storeId, recent = true).items.firstOrNull()
                    if (duplicate.value != null) return@launch
                }
                duplicate.value = null
                val input = if (retry != null) Json.decodeFromString<DirectDeliveryInput>(retry) else {
                    val rows = drafts.value
                    if (rows.isEmpty() || rows.any { !it.valid() }) return@launch
                    val fix = gpsFix.value
                    DirectDeliveryInput(UUID.randomUUID().toString(), rows.map {
                        DirectDeliveryLineInput(it.product.productId, it.quantity.toInt(), it.price.toBigDecimal().toPlainString())
                    }, notes.value.ifBlank { null }, fix?.latitude, fix?.longitude, fix?.accuracy)
                }
                saved["pending"] = Json.encodeToString(input)
                saved["completed"] = api.createDirectDelivery(storeId, input).id
                saved["pending"] = null
            } catch (failure: CancellationException) { throw failure }
            catch (failure: Exception) {
                val mapped = Diagnostics.failure(failure, Operation.DELIVERIES)
                val shortages = mapped.problem?.shortfalls.orEmpty()
                shortfalls.value = shortages
                if (failure is retrofit2.HttpException && failure.code() in listOf(400, 403, 404, 409, 422)) {
                    saved["pending"] = null
                    if (shortages.isNotEmpty()) updateAvailability(shortages)
                }
                error.value = if (mapped.problem?.code == "delivery_price_out_of_range") mapped.problem.title
                    else Diagnostics.message(mapped)
            } finally { busy.value = false }
        }
    }

    private fun updateAvailability(shortages: List<StockShortfall>) {
        val bySku = shortages.associateBy { it.sku }
        val updated = drafts.value.map { entry ->
            val available = bySku[entry.product.sku]?.available ?: return@map entry
            entry.copy(product = entry.product.copy(availableQuantity = available))
        }
        drafts.value = updated
        saved["lines"] = Json.encodeToString(updated)
    }
}

@Composable fun DirectStorePicker(api: Api, nav: NavHostController) {
    val context = LocalContext.current
    var search by rememberSaveable { mutableStateOf("") }
    var result by remember { mutableStateOf<List<Store>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(search, retry) {
        try {
            kotlinx.coroutines.delay(250)
            result = loadPages { api.stores(search = search.takeIf(String::isNotBlank), active = true, page = it) }
            val permitted = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            if (permitted) {
                val last = withContextLocation(context)
                if (last != null) result = result?.sortedBy {
                    val distance = FloatArray(1)
                    android.location.Location.distanceBetween(last.latitude, last.longitude, it.latitude, it.longitude, distance)
                    distance[0]
                }
            }
            error = null
        } catch (failure: CancellationException) { throw failure }
        catch (failure: Exception) { error = readable(failure, Operation.STORES) }
    }
    Screen("Choose a store", { nav.popBackStack() }) {
        OutlinedTextField(search, { search = it }, label = { Text("Search stores") }, modifier = Modifier.fillMaxWidth())
        RegionNotice(error) { retry++ }
        val stores = result
        if (stores == null && error == null) CircularProgressIndicator()
        if (stores?.isEmpty() == true) EmptyRegion("No stores found")
        LazyColumn { items(stores.orEmpty(), key = { it.id }) { store ->
            ListItem(headlineContent = { Text(store.name) }, supportingContent = { Text(store.address ?: store.phoneNumber) },
                leadingContent = { EntityPhoto(store.imageId, PhotoKind.Store) },
                modifier = Modifier.clickable { nav.navigate("direct/new/${store.id}") })
        } }
    }
}

@android.annotation.SuppressLint("MissingPermission")
private suspend fun withContextLocation(context: android.content.Context): android.location.Location? =
    try { com.google.android.gms.location.LocationServices.getFusedLocationProviderClient(context).let { client ->
        kotlinx.coroutines.withTimeoutOrNull(2000) { client.lastLocation.await() }
    } } catch (failure: CancellationException) { throw failure } catch (_: Exception) { null }

@Composable fun RecordDirectDelivery(api: Api, user: User, nav: NavHostController, storeId: String,
    vm: DirectDeliveryViewModel = hiltViewModel()) {
    var store by remember { mutableStateOf<Store?>(null) }
    var search by rememberSaveable { mutableStateOf("") }
    var page by rememberSaveable { mutableIntStateOf(1) }
    var catalog by remember { mutableStateOf<Page<DeliveryCatalogItem>?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var review by remember { mutableStateOf(false) }
    val lines by vm.lines.collectAsStateWithLifecycle()
    val notes by vm.notes.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val pending by vm.pending.collectAsStateWithLifecycle()
    val complete by vm.completedId.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val shortfalls by vm.shortfalls.collectAsStateWithLifecycle()
    val duplicate by vm.duplicate.collectAsStateWithLifecycle()
    val fix by vm.gpsFix.collectAsStateWithLifecycle()
    val locating by vm.locating.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val use24Hour = DateFormat.is24HourFormat(context)
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (it[Manifest.permission.ACCESS_FINE_LOCATION] == true) vm.capture()
    }
    LaunchedEffect(storeId, search, page, reload) {
        try {
            if (store == null) store = api.store(storeId)
            kotlinx.coroutines.delay(250)
            catalog = api.deliveryCatalog(storeId, search.ifBlank { null }, page)
            loadError = null
        } catch (failure: CancellationException) { throw failure }
        catch (failure: Exception) { loadError = readable(failure, Operation.DELIVERIES) }
    }
    LaunchedEffect(complete) {
        complete?.let { deliveryId ->
            nav.navigate("direct/saved/$deliveryId") { popUpTo("direct/new/{storeId}") { inclusive = true } }
        }
    }
    val editable = !busy && pending == null
    val enabled = lines.isNotEmpty() && lines.all { it.valid() }
    val total = lines.fold(BigDecimal.ZERO) { value, row -> value + row.total() }
    Screen("Record delivery", { if (!busy) nav.popBackStack() }) {
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                store?.let { s ->
                    ListItem(headlineContent = { Text(s.name) }, supportingContent = { Text(listOfNotNull(s.phoneNumber, s.address).joinToString(" · ")) },
                        leadingContent = { EntityPhoto(s.imageId, PhotoKind.Store) })
                }
                RegionNotice(loadError) { reload++ }
                if (catalog == null && loadError == null) CircularProgressIndicator()
                OutlinedTextField(search, { search = it; page = 1 }, label = { Text("Search products") }, modifier = Modifier.fillMaxWidth())
            }
            catalog?.let { data ->
                items(data.items, key = { "catalog-${it.productId}" }) { product ->
                    val selected = lines.any { it.product.productId == product.productId }
                    ListItem(headlineContent = { Text("${product.name} · ${product.sku}") },
                        supportingContent = { Text(if (product.availableQuantity == 0) "Out of stock" else
                            "${product.availableQuantity} ${product.unitOfMeasure} available · ${reportMoney(product.suggestedPrice)}") },
                        leadingContent = { EntityPhoto(product.imageId, PhotoKind.Product) },
                        trailingContent = { TextButton(enabled = editable && !selected && product.availableQuantity > 0 && lines.size < 50,
                            onClick = { vm.update(lines + DeliveryDraftLine(product)) }) { Text(if (selected) "Added" else "Add") } })
                }
                item { PageFooter(page, data) { page = it } }
            }
            if (lines.isNotEmpty()) item { Text("Delivery items", style = MaterialTheme.typography.titleMedium) }
            items(lines, key = { it.product.productId }) { line ->
                fun update(row: DeliveryDraftLine) = vm.update(lines.map { if (it.product.productId == row.product.productId) row else it })
                val amount = line.quantity.toIntOrNull()
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("${line.product.name} · ${line.product.sku}")
                        shortfalls.find { it.sku == line.product.sku }?.let { Text("Only ${it.available} available", color = MaterialTheme.colorScheme.error) }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(enabled = editable && (amount ?: 0) > 1, onClick = { update(line.copy(quantity = (amount!! - 1).toString())) }) { Text("−") }
                            OutlinedTextField(line.quantity, { update(line.copy(quantity = it)) }, label = { Text("Quantity") },
                                modifier = Modifier.weight(1f), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                enabled = editable, isError = amount == null || amount !in 1..line.product.availableQuantity)
                            TextButton(enabled = editable && (amount ?: 0) < line.product.availableQuantity,
                                onClick = { update(line.copy(quantity = ((amount ?: 0) + 1).toString())) }) { Text("+") }
                        }
                        OutlinedTextField(line.price, { update(line.copy(price = it)) }, label = { Text("Unit price (₹)") },
                            enabled = editable && user.can("deliveries.override_price"), isError = !line.priceValid(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                        Text("Default ${reportMoney(line.product.defaultPrice)}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (!line.priceValid() && line.product.minPrice != null && line.product.maxPrice != null)
                            Text("Use ${reportMoney(line.product.minPrice)} to ${reportMoney(line.product.maxPrice)}", color = MaterialTheme.colorScheme.error)
                        Row {
                            if (line.price.toBigDecimalOrNull()?.compareTo(line.product.suggestedPrice.toBigDecimal()) != 0) {
                                AssistChip(onClick = { }, label = { Text("Custom price") })
                                TextButton(enabled = editable, onClick = { update(line.copy(price = line.product.suggestedPrice)) }) { Text("Reset") }
                            }
                            TextButton(enabled = editable, onClick = { vm.update(lines - line) }) { Text("Remove") }
                        }
                    }
                }
            }
            item {
                OutlinedTextField(notes, vm::notes, enabled = editable, label = { Text("Notes (optional)") }, modifier = Modifier.fillMaxWidth())
                TextButton(enabled = editable && !locating, onClick = {
                    if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED)
                        vm.capture()
                    else permission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                }) { Text(if (locating) "Capturing location…" else if (fix == null) "Attach location (optional)" else "Location attached") }
            }
        }
        ErrorNotice(error)
        Text("${lines.size} items · ${lines.sumOf { (it.quantity.toIntOrNull() ?: 0).toLong() }} units · ${reportMoney(total)}")
        Button(enabled = !busy && (pending != null || enabled), onClick = {
            if (pending != null) vm.submit(storeId) else review = true
        }, modifier = Modifier.fillMaxWidth()) { Text(if (busy) "Submitting…" else if (pending != null) "Retry submission" else "Submit delivery") }
    }
    if (review) AlertDialog(onDismissRequest = { review = false }, title = { Text("Review delivery") },
        text = {
            Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                lines.forEach { Text("${it.product.sku} × ${it.quantity} · ${reportMoney(it.total())}") }
                Text("Total ${reportMoney(total)}")
            }
        }, confirmButton = { TextButton(onClick = { review = false; vm.submit(storeId) }) { Text("Confirm delivery") } },
        dismissButton = { TextButton(onClick = { review = false }) { Text("Back") } })
    duplicate?.let { earlier ->
        AlertDialog(onDismissRequest = { vm.duplicate.value = null }, title = { Text("Recent delivery") },
            text = { Text("A delivery was recorded here at ${shortTime(earlier.deliveredAt, use24Hour)}. Record another?") },
            confirmButton = { TextButton(onClick = { vm.submit(storeId, true) }) { Text("Record another") } },
            dismissButton = { TextButton(onClick = { vm.duplicate.value = null }) { Text("Cancel") } })
    }
}

@Composable fun DirectDeliveryRow(delivery: DirectDelivery, open: () -> Unit) {
    val use24Hour = DateFormat.is24HourFormat(LocalContext.current)
    ListItem(headlineContent = { Text(delivery.storeName) }, leadingContent = { EntityPhoto(delivery.storeImageId, PhotoKind.Store) },
        supportingContent = { Text("${shortTime(delivery.deliveredAt, use24Hour)} · ${delivery.lineCount} items · ${delivery.units} units · ${reportMoney(delivery.totalAmount)}") },
        trailingContent = { Badge { Text(delivery.status) } }, modifier = Modifier.clickable(onClick = open))
}

@Composable fun RecentStoreDeliveries(api: Api, nav: NavHostController, storeId: String) {
    var deliveries by remember(storeId) { mutableStateOf<List<DirectDelivery>?>(null) }
    var error by remember(storeId) { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(storeId, reload) {
        try { deliveries = api.storeDeliveries(storeId).items.take(5); error = null }
        catch (failure: CancellationException) { throw failure }
        catch (failure: Exception) { error = readable(failure, Operation.DELIVERIES) }
    }
    Text("Recent deliveries", style = MaterialTheme.typography.titleMedium)
    RegionNotice(error) { reload++ }
    if (deliveries == null && error == null) CircularProgressIndicator()
    if (deliveries?.isEmpty() == true) EmptyRegion("No recent deliveries")
    deliveries.orEmpty().forEach { DirectDeliveryRow(it) { nav.navigate("direct/detail/${it.id}") } }
}

@Composable fun DirectHistory(api: Api, nav: NavHostController) {
    var page by rememberSaveable { mutableIntStateOf(1) }
    var retry by remember { mutableIntStateOf(0) }
    var data by remember { mutableStateOf<Page<DirectDelivery>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(page, retry) {
        try { data = api.myStoreDeliveries(page = page); error = null }
        catch (failure: CancellationException) { throw failure }
        catch (failure: Exception) { error = readable(failure, Operation.DELIVERIES) }
    }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            RegionNotice(error) { retry++ }
            if (data == null && error == null) CircularProgressIndicator()
            if (data?.items?.isEmpty() == true) EmptyRegion("No direct deliveries")
        }
        data?.let { result ->
            items(result.items, key = { it.id }) { DirectDeliveryRow(it) { nav.navigate("direct/detail/${it.id}") } }
            item { PageFooter(page, result) { page = it } }
        }
    }
}

@Composable fun DirectDeliveryDetail(api: Api, user: User, nav: NavHostController, id: String, saved: Boolean = false) {
    var data by remember { mutableStateOf<DirectDelivery?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var voiding by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var reason by rememberSaveable { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val use24Hour = DateFormat.is24HourFormat(LocalContext.current)
    LaunchedEffect(id, reload) {
        try { data = api.directDelivery(id); error = null }
        catch (failure: CancellationException) { throw failure }
        catch (failure: Exception) { error = readable(failure, Operation.DELIVERIES) }
    }
    Screen(if (saved) "Delivery recorded" else "Direct delivery", { nav.popBackStack() }) {
        RegionNotice(error) { reload++ }
        if (data == null && error == null) CircularProgressIndicator()
        data?.let { delivery ->
            LazyColumn(Modifier.weight(1f)) {
                item {
                    EntityPhoto(delivery.storeImageId, PhotoKind.Store, 96.dp)
                    Text(delivery.storeName, style = MaterialTheme.typography.titleLarge)
                    Text("${shortTime(delivery.deliveredAt, use24Hour)} · ${delivery.actorName}")
                    Text("${delivery.status} · ${reportMoney(delivery.totalAmount)}")
                    delivery.notes?.let { Text(it) }
                    delivery.voidReason?.let { Text("Void reason: $it") }
                }
                items(delivery.items, key = { it.productId }) { line ->
                    ListItem(headlineContent = { Text("${line.sku} · ${line.name}") }, leadingContent = { EntityPhoto(line.imageId, PhotoKind.Product) },
                        supportingContent = { Text("${line.quantity} units · ${reportMoney(line.unitPrice)} each · default ${reportMoney(line.defaultPriceSnapshot)}" +
                            if (line.isPriceOverridden) " · Custom price" else "") },
                        trailingContent = { Text(reportMoney(line.lineTotal)) })
                }
            }
            if (saved) {
                Button(onClick = { nav.popBackStack() }) { Text("Done") }
                OutlinedButton(onClick = { nav.popBackStack(); nav.navigate("direct/stores") { launchSingleTop = true } }) { Text("Record another for a different store") }
            }
            if (!saved && user.can("deliveries.void") && delivery.status == "Completed")
                OutlinedButton(onClick = { voiding = true }) { Text("Void delivery") }
        }
    }
    if (voiding) AlertDialog(onDismissRequest = { if (!busy) voiding = false }, title = { Text("Void delivery?") },
        text = { OutlinedTextField(reason, { reason = it.take(500) }, label = { Text("Reason") }, enabled = !busy) },
        confirmButton = { TextButton(enabled = !busy && reason.isNotBlank(), onClick = {
            busy = true
            scope.launch {
                try { api.voidDirectDelivery(id, VoidDelivery(reason.trim())).requireSuccess(); reload++ }
                catch (failure: Exception) { error = readable(failure, Operation.DELIVERIES) }
                finally { busy = false; voiding = false }
            }
        }) { Text("Confirm void") } },
        dismissButton = { TextButton(enabled = !busy, onClick = { voiding = false }) { Text("Cancel") } })
}
