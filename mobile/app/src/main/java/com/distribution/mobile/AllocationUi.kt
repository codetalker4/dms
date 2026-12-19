package com.distribution.mobile

import androidx.compose.foundation.clickable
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
import kotlinx.coroutines.launch
import java.time.LocalDate

data class DispatchLookup(val point: DispatchPoint? = null, val failure: AppFailure? = null, val loading: Boolean = false)

@Composable fun dispatchLookup(api: Api, reload: Int): DispatchLookup {
    var state by remember { mutableStateOf(DispatchLookup(loading = true)) }
    LaunchedEffect(api, reload) {
        state = try { DispatchLookup(api.readDispatchPoint()) }
        catch (error: Exception) {
            val failure = Diagnostics.failure(error, Operation.DISPATCH_POINT)
            if (failure.code == "dispatch_point_missing") DispatchLookup()
            else {
                if (failure.status in listOf(404, 410)) android.util.Log.w("DistributionMap",
                    "Dispatch Point endpoint unavailable, HTTP ${failure.status}")
                DispatchLookup(failure = failure.copy(message = regionMessage(failure)))
            }
        }
    }
    return state
}

@Composable fun AllocationList(api: Api, user: User, own: Boolean, nav: NavHostController) {
    var reload by remember { mutableIntStateOf(0) }
    var page by rememberSaveable { mutableIntStateOf(1) }
    var list by remember(own, page) { mutableStateOf<Page<Allocation>?>(null) }
    var error by remember(own, page) { mutableStateOf<String?>(null) }
    var mapReload by remember { mutableIntStateOf(0) }
    val dispatch = dispatchLookup(api, mapReload)
    LaunchedEffect(own, reload, page) {
        try { list = if (own) api.myAllocations(page, includeCompleted = true) else api.allocations(page); error = null }
        catch (failure: Exception) { error = regionError(failure, if (own) Operation.DELIVERIES else Operation.ALLOCATIONS) }
    }
    val title = if (own) "My Deliveries" else "Allocations"
    val pins = list?.items.orEmpty().flatMap { a -> a.stops.mapNotNull { it.pin() } }.distinctBy { it.id }
    val origin = dispatch.point?.pin()
    val mapPins = if (own && origin != null) DeliveryRoutes.ordered(origin, pins) else pins
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val state = androidx.compose.foundation.lazy.rememberLazyListState()
    val scope = rememberCoroutineScope()
    Screen(title, { nav.popBackStack() }, actions = {
        if (!own && user.can("allocations.create")) AddAction("Create allocation") { nav.navigate("allocation/new") }
    }) {
        ListWithMapLayout(map = {
            MapPanel("$title map", mapPins, dispatch, list == null, selected, { id ->
                selected = id
                val index = list?.items?.indexOfFirst { a -> a.stops.any { it.storeId == id } } ?: -1
                if (index >= 0) scope.launch { state.scrollToItem(index + 1) }
            }, if (user.can("allocations.update")) ({ nav.navigate("dispatch-point") }) else null,
                { mapReload++; if (list == null && error != null) reload++ }, dataError = error.takeIf { list == null }, own = own)
        }) {
            LazyColumn(state = state, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    RegionNotice(error) { reload++ }
                    if (list == null && error == null) CircularProgressIndicator()
                    if (list?.items?.isEmpty() == true && error == null) {
                        if (own) EmptyRegion("No deliveries assigned", "Deliveries assigned to you will appear here.")
                        else EmptyRegion("No allocations")
                    }
                }
                list?.let { result ->
                    items(result.items, key = { it.id }) { a ->
                        AllocationSummary(a, origin, own, a.stops.any { it.storeId == selected }) {
                            nav.navigate("allocation/${a.id}")
                        }
                    }
                    item { PageFooter(page, result) { page = it } }
                }
            }
        }
    }
}

@Composable fun AllocationDetail(api: Api, user: User, nav: NavHostController, id: String) {
    val scope = rememberCoroutineScope(); val own = !user.can("allocations.read")
    var allocation by remember { mutableStateOf<Allocation?>(null) }; var error by remember { mutableStateOf<String?>(null) }; var reload by remember { mutableIntStateOf(0) }; var action by remember { mutableStateOf<String?>(null) }
    var mapReload by remember { mutableIntStateOf(0) }
    val dispatch = dispatchLookup(api, mapReload)
    var busy by remember { mutableStateOf(false) }
    var unconfirmed by remember { mutableStateOf(false) }
    var shortfalls by remember { mutableStateOf<List<StockShortfall>>(emptyList()) }
    LaunchedEffect(id, reload) {
        try { allocation = if (own) api.myAllocation(id) else api.allocation(id); error = null; unconfirmed = false }
        catch (failure: Exception) { error = regionError(failure, if (own) Operation.DELIVERIES else Operation.ALLOCATIONS, detail = true) }
    }
    val pins = allocation?.stops.orEmpty().mapNotNull { it.pin() }
    val origin = dispatch.point?.pin()
    val mapPins = if (own && origin != null) DeliveryRoutes.ordered(origin, pins) else pins
    val title = if (own) "Delivery" else "Allocation"
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val state = androidx.compose.foundation.lazy.rememberLazyListState()
    val stops = allocation?.stops.orEmpty().sortedBy { it.sequence }
    Screen(title, { nav.popBackStack() }) {
        ListWithMapLayout(map = {
            MapPanel("$title map", mapPins, dispatch, allocation == null, selected, { store ->
                selected = store
                val index = stops.indexOfFirst { it.storeId == store }
                if (index >= 0) scope.launch { state.scrollToItem(index + 1) }
            }, if (user.can("allocations.update")) ({ nav.navigate("dispatch-point") }) else null,
                { mapReload++; if (allocation == null && error != null) reload++ }, dataError = error.takeIf { allocation == null }, own = own, route = own && origin != null)
        }) {
            LazyColumn(state = state, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    RegionNotice(error) { reload++ }
                    if (allocation == null && error == null) CircularProgressIndicator()
                    allocation?.let {
                        Text("${it.deliveryDate} · ${if (it.status == "Assigned" && it.readyForWarehouseAt != null) "Ready for warehouse" else it.status}",
                            style = MaterialTheme.typography.headlineSmall)
                        if (it.status in setOf("Assigned", "Completed") &&
                            (user.can("allocations.update") || user.can("deliveries.record_own"))) {
                            Button(onClick = { nav.navigate("allocation/$id/fulfillment") }) {
                                Text(if (own) "Delivery and returns" else "Delivery and warehouse")
                            }
                        }
                    }
                    allocation?.notes?.let { Text(it) }
                }
                items(stops, key = { it.storeId }) { stop ->
                    OutlinedCard(onClick = { selected = stop.storeId }, modifier = Modifier.fillMaxWidth(),
                        border = rowBorder(selected == stop.storeId)) { Column(Modifier.padding(12.dp)) {
                        Text("${stop.sequence}. ${stop.storeName ?: stop.storeId}", style = MaterialTheme.typography.titleMedium)
                        stop.items.forEach { Text("${it.sku ?: it.productId} × ${it.quantity} · ₹${it.unitPrice}") }
                    } }
                }
                allocation?.let { a -> item {
                    if (own) {
                        if (origin != null) Text("Suggested order by distance from Dispatch Point")
                        DeliveryNavigation(id, origin?.takeIf { pins.size == a.stops.size }, mapPins)
                        if (pins.size != a.stops.size) Text("Some stores are missing GPS coordinates. Ask your manager to update their locations.")
                    }
                    shortfalls.forEach { Text("${it.sku}: requested ${it.requested}, available ${it.available}") }
                    if (user.can("allocations.update")) {
                        if (a.status == "Draft") {
                            Button(enabled = !busy && !unconfirmed, onClick = { nav.navigate("allocation/$id/edit") }) { Text("Edit draft") }
                            Button(enabled = !busy && !unconfirmed, onClick = { action = "assign" }) { Text("Assign") }
                        }
                        if (a.status == "Draft" || a.status == "Assigned" && !a.hasDeliveryActivity) OutlinedButton(enabled = !busy && !unconfirmed, onClick = { action = "cancel" }) { Text("Cancel allocation") }
                    }
                } }
            }
        }
    }
    action?.let { selected -> AlertDialog(
        onDismissRequest = { if (!busy) action = null },
        title = { Text(if (selected == "assign") "Assign allocation?" else "Cancel allocation?") },
        text = { Text(if (selected == "assign") "Stock will be deducted." else "Assigned stock will be restored.") },
        confirmButton = { TextButton(enabled = !busy, onClick = { scope.launch {
            busy = true
            shortfalls = emptyList()
            try {
                (if (selected == "assign") api.assign(id) else api.cancel(id)).requireSuccess()
                reload++
            } catch (failure: Exception) {
                val mapped = Diagnostics.failure(failure, Operation.ALLOCATIONS)
                error = Diagnostics.message(mapped)
                shortfalls = mapped.problem?.shortfalls.orEmpty()
                unconfirmed = mapped.code == "write_unconfirmed" || mapped.code == "conflict"
            } finally { busy = false; action = null }
        } }) { Text("Confirm") } },
        dismissButton = { TextButton(enabled = !busy, onClick = { action = null }) { Text("Back") } }
    ) }
}

private data class DraftLine(val product: Product, val quantity: String = "1", val price: String = "", val remember: Boolean = false)
private data class DraftStop(val store: Store, val lines: List<DraftLine> = emptyList())

@Composable fun AllocationWizard(api: Api, nav: NavHostController, id: String? = null) {
    val scope = rememberCoroutineScope()
    var step by rememberSaveable { mutableIntStateOf(0) }; var date by rememberSaveable { mutableStateOf(LocalDate.now().toString()) }; var notes by rememberSaveable { mutableStateOf("") }; var executive by rememberSaveable { mutableStateOf("") }
    var users by remember { mutableStateOf<List<User>?>(null) }; var stores by remember { mutableStateOf<List<Store>?>(null) }; var products by remember { mutableStateOf<List<Product>?>(null) }; var stops by remember { mutableStateOf<List<DraftStop>>(emptyList()) }; var error by remember { mutableStateOf<String?>(null) }; var busy by remember { mutableStateOf(false) }; var saved by remember { mutableStateOf<Allocation?>(null) }; var serverShortfalls by remember { mutableStateOf<List<StockShortfall>>(emptyList()) }
    var reload by remember { mutableIntStateOf(0) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var unconfirmed by remember { mutableStateOf(false) }
    var pricingErrors by remember { mutableStateOf<Map<Pair<String, String>, String>>(emptyMap()) }
    var pricingPending by remember { mutableStateOf<Set<Pair<String, String>>>(emptySet()) }
    LaunchedEffect(reload) {
        loadError = null
        try {
            users = loadPages { api.users("DeliveryExecutive", page = it) }
            stores = loadPages { api.stores(active = true, page = it) }
            products = loadPages { api.products(active = true, page = it) }
            if (id != null && saved == null) {
                val allocation = api.allocation(id)
                val storeById = stores.orEmpty().associateBy { it.id }
                val productById = products.orEmpty().associateBy { it.id }
                if (allocation.status != "Draft" || allocation.stops.any { stop ->
                        stop.storeId !in storeById || stop.items.any { it.productId !in productById }
                    }) {
                    loadError = "This draft changed or includes inactive stores or products. Review it in Allocations."
                    return@LaunchedEffect
                }
                executive = allocation.deliveryExecutiveId
                date = allocation.deliveryDate
                notes = allocation.notes.orEmpty()
                stops = allocation.stops.sortedBy { it.sequence }.map { stop ->
                    DraftStop(storeById.getValue(stop.storeId), stop.items.map { item ->
                        val product = productById.getValue(item.productId)
                        DraftLine(product, item.quantity.toString(), item.unitPrice ?: product.defaultPrice, item.saveAsStorePrice)
                    })
                }
                saved = allocation
            }
        } catch (failure: Exception) { loadError = readable(failure, Operation.ALLOCATIONS) }
    }
    fun priceFor(storeId: String, product: Product) {
        val key = storeId to product.id
        if (key in pricingPending) return
        pricingErrors -= key
        pricingPending += key
        scope.launch {
            try {
                val preview = api.pricePreview(storeId, product.id)
                stops = stops.map { stop ->
                    if (stop.store.id != storeId) stop else stop.copy(lines = stop.lines.map { line ->
                        if (line.product.id == product.id && line.price.isBlank())
                            line.copy(price = preview.effectivePrice ?: preview.storePrice ?: product.defaultPrice) else line
                    })
                }
            } catch (failure: Exception) {
                pricingErrors += key to ("Couldn’t load the store price. Retry or enter a price.\n" +
                    readable(failure, Operation.PRICING))
            } finally { pricingPending -= key }
        }
    }
    val stockTotals = AllocationPlanning.totals(stops.flatMap { stop -> stop.lines.map { PlannedQuantity(it.product.id, it.quantity.toIntOrNull() ?: 0) } })
    val shortfalls = stops.flatMap { it.lines }.map { it.product }.distinctBy { it.id }.filter { stockTotals.getOrDefault(it.id, 0) > it.quantityOnHand }
    fun body() = AllocationInput(executive, date, notes.ifBlank { null }, stops.mapIndexed { index, stop -> AllocationStop(storeId = stop.store.id, sequence = index + 1, items = stop.lines.map { line -> AllocationItem(productId = line.product.id, quantity = line.quantity.toInt(), unitPrice = line.price, saveAsStorePrice = line.remember) }) })
    fun submit(assign: Boolean) {
        if (busy || unconfirmed) return
        busy = true
        error = null
        serverShortfalls = emptyList()
        scope.launch {
            var draftSaved = false
            try {
                val request = body()
                val draftId = saved?.id ?: id
                val draft = if (draftId == null) api.createAllocation(request) else api.updateAllocation(draftId, request)
                saved = draft
                draftSaved = true
                if (assign) api.assign(draft.id).requireSuccess()
                nav.popBackStack()
            } catch (failure: Exception) {
                val mapped = Diagnostics.failure(failure, Operation.ALLOCATIONS)
                serverShortfalls = mapped.problem?.shortfalls.orEmpty()
                unconfirmed = mapped.code == "write_unconfirmed" || mapped.code == "conflict"
                error = (if (assign && draftSaved) "Draft saved. Check the assignment before trying again.\n" else "") +
                    Diagnostics.message(mapped)
            } finally { busy = false }
        }
    }
    Screen("${if (id == null) "New" else "Edit"} allocation · ${step + 1}/4", { if (step > 0) step-- else nav.popBackStack() }) {
        ErrorNotice(error)
        if (unconfirmed) TextButton(onClick = { nav.popBackStack() }) { Text("Back to check allocation") }
        ErrorNotice(loadError) { reload++ }
        val ready = loadError == null && users != null && stores != null && products != null && (id == null || saved != null)
        if (!ready) {
            if (loadError == null) CircularProgressIndicator()
            return@Screen
        }
        when (step) {
            0 -> {
                Text("Delivery executive", style = MaterialTheme.typography.titleMedium)
                users?.forEach { user -> Row { RadioButton(selected = executive == user.id, onClick = { executive = user.id }); Text(user.fullName, modifier = Modifier.clickable { executive = user.id }) } }
                OutlinedTextField(date, { date = it }, label = { Text("Delivery date (YYYY-MM-DD)") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(notes, { notes = it }, label = { Text("Notes") }, modifier = Modifier.fillMaxWidth())
            }
            1 -> {
                Text("Choose stores and visit order", style = MaterialTheme.typography.titleMedium)
                LazyColumn(Modifier.weight(1f)) { items(stores.orEmpty()) { store -> val selected = stops.any { it.store.id == store.id }; Row { Checkbox(selected, onCheckedChange = { stops = if (it) stops + DraftStop(store) else stops.filterNot { stop -> stop.store.id == store.id } }); Text("${store.name} · ${store.sizeCategory}") } } }
                stops.forEachIndexed { index, stop -> Row { Text("${index + 1}. ${stop.store.name}"); TextButton(enabled = index > 0, onClick = { val copy = stops.toMutableList(); copy[index] = copy[index - 1].also { copy[index - 1] = copy[index] }; stops = copy }) { Text("↑") }; TextButton(enabled = index < stops.lastIndex, onClick = { val copy = stops.toMutableList(); copy[index] = copy[index + 1].also { copy[index + 1] = copy[index] }; stops = copy }) { Text("↓") } } }
            }
            2 -> {
                LazyColumn(Modifier.weight(1f)) { items(stops) { stop -> Column { Text(stop.store.name, style = MaterialTheme.typography.titleMedium)
                    products.orEmpty().forEach { product -> val line = stop.lines.firstOrNull { it.product.id == product.id }; Row { Checkbox(line != null, onCheckedChange = { checked -> stops = stops.map { s -> if (s.store.id != stop.store.id) s else s.copy(lines = if (checked) s.lines + DraftLine(product) else s.lines.filterNot { it.product.id == product.id }) }; if (checked) priceFor(stop.store.id, product) }); Text("${product.sku} · ${product.name} (${product.quantityOnHand} available)") }
                        if (line != null) { Text("Default ₹${product.defaultPrice} · Remaining ${product.quantityOnHand - stockTotals.getOrDefault(product.id, 0)}")
                            val key = stop.store.id to product.id
                            if (key in pricingPending && line.price.isBlank()) Text("Loading store price…")
                            if (line.price.isBlank()) ErrorNotice(pricingErrors[key]) { priceFor(stop.store.id, product) }
                            OutlinedTextField(line.quantity, { value -> stops = stops.map { s -> if (s.store.id != stop.store.id) s else s.copy(lines = s.lines.map { if (it.product.id == product.id) it.copy(quantity = value) else it }) } }, label = { Text("Quantity") })
                            OutlinedTextField(line.price, { value -> stops = stops.map { s -> if (s.store.id != stop.store.id) s else s.copy(lines = s.lines.map { if (it.product.id == product.id) it.copy(price = value) else it }) } }, label = { Text("Store price ₹") })
                            if (line.price != product.defaultPrice) Text("Custom price")
                            Row { Checkbox(line.remember, onCheckedChange = { value -> stops = stops.map { s -> if (s.store.id != stop.store.id) s else s.copy(lines = s.lines.map { if (it.product.id == product.id) it.copy(remember = value) else it }) } }); Text("Remember for this store"); TextButton(onClick = { stops = stops.map { s -> if (s.store.id != stop.store.id) s else s.copy(lines = s.lines.map { if (it.product.id == product.id) it.copy(price = product.defaultPrice) else it }) } }) { Text("Reset to default") } }
                        }
                    }
                } } }
            }
            3 -> {
                Text("Review", style = MaterialTheme.typography.titleLarge)
                stops.forEach { stop -> Text("${stop.store.name}: ${stop.lines.joinToString { "${it.product.sku} × ${it.quantity} @ ₹${it.price}" }}") }
                if (shortfalls.isNotEmpty()) Text("Short stock: ${shortfalls.joinToString { "${it.sku} requested ${stockTotals[it.id]}, available ${it.quantityOnHand}" }}", color = MaterialTheme.colorScheme.error)
                if (serverShortfalls.isNotEmpty()) Text("Server shortfall: ${serverShortfalls.joinToString { "${it.sku} requested ${it.requested}, available ${it.available}" }}", color = MaterialTheme.colorScheme.error)
                Button(enabled = !busy && !unconfirmed, onClick = { submit(assign = false) }) { Text("Save as Draft") }
                Button(enabled = !busy && !unconfirmed && shortfalls.isEmpty(), onClick = { submit(assign = true) }) { Text("Assign") }
            }
        }
        if (step < 3) Button(enabled = when (step) { 0 -> executive.isNotBlank() && runCatching { !LocalDate.parse(date).isBefore(LocalDate.now()) }.getOrDefault(false); 1 -> stops.isNotEmpty(); else -> stops.all { it.lines.isNotEmpty() && it.lines.all { line -> (line.quantity.toIntOrNull() ?: 0) > 0 && line.price.toBigDecimalOrNull()?.signum() == 1 } } }, onClick = { step++ }) { Text("Next") }
    }
}

private suspend fun <T> loadPages(fetch: suspend (Int) -> Page<T>): List<T> {
    val rows = mutableListOf<T>()
    var page = 1
    do {
        val batch = fetch(page++)
        rows += batch.items
    } while (batch.items.isNotEmpty() && rows.size < batch.totalCount)
    return rows
}
