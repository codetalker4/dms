package com.distribution.mobile

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.distribution.mobile.core.*
import kotlinx.coroutines.launch
import java.time.LocalDate

internal fun allocationDetailRoute(id: String, own: Boolean) =
    if (own) "my-allocations/$id" else "allocation/$id"

@Composable fun AllocationList(api: Api, user: User, own: Boolean, nav: NavHostController) {
    val showDirect = own && user.can("deliveries.read_own")
    var direct by rememberSaveable { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var page by rememberSaveable { mutableIntStateOf(1) }
    var list by remember(own, page) { mutableStateOf<Page<Allocation>?>(null) }
    var error by remember(own, page) { mutableStateOf<String?>(null) }
    LaunchedEffect(own, reload, page) {
        try { list = if (own) api.myAllocations(page, includeCompleted = true) else api.allocations(page); error = null }
        catch (failure: Exception) { error = regionError(failure, if (own) Operation.DELIVERIES else Operation.ALLOCATIONS) }
    }
    val title = if (own) "My Deliveries" else "Allocations"
    val pins = list?.items.orEmpty().flatMap { a -> a.stops.mapNotNull { it.pin() } }.distinctBy { it.id }
    val origins = list?.items.orEmpty().mapNotNull { it.dispatchOrigin?.pin() }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val state = androidx.compose.foundation.lazy.rememberLazyListState()
    val scope = rememberCoroutineScope()
    Screen(title, { nav.popBackStack() }, actions = {
        if (!own && user.can("allocations.create")) AddAction("Create allocation") { nav.navigate("allocation/new") }
        if (own && user.can("deliveries.create")) AddAction("New delivery") { nav.navigate("direct/stores") }
    }) {
        if (showDirect) {
            TabRow(selectedTabIndex = if (direct) 1 else 0) {
                Tab(selected = !direct, onClick = { direct = false }, text = { Text("Assigned") })
                Tab(selected = direct, onClick = { direct = true }, text = { Text("Direct") })
            }
            if (direct) {
                DirectHistory(api, nav)
                return@Screen
            }
        }
        ListWithMapLayout(map = {
            MapPanel("$title map", pins, null, list == null, selected, { id ->
                selected = id
                val index = list?.items?.indexOfFirst { a -> a.stops.any { it.storeId == id } } ?: -1
                if (index >= 0) scope.launch { state.scrollToItem(index + 1) }
            }, if (!own && user.can("allocations.update")) ({ nav.navigate("dispatch-point") }) else null,
                { reload++ }, dataError = error.takeIf { list == null }, own = own, otherOrigins = origins)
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
                        AllocationSummary(a, a.dispatchOrigin?.pin(), own, a.stops.any { it.storeId == selected }) {
                            nav.navigate(allocationDetailRoute(a.id, own))
                        }
                    }
                    item { PageFooter(page, result) { page = it } }
                }
            }
        }
    }
}

@Composable fun AllocationDetail(api: Api, user: User, nav: NavHostController, id: String, own: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val canManage = !own && user.can("allocations.update")
    var allocation by remember { mutableStateOf<Allocation?>(null) }; var error by remember { mutableStateOf<String?>(null) }; var reload by remember { mutableIntStateOf(0) }; var action by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var unconfirmed by remember { mutableStateOf(false) }
    var shortfalls by remember { mutableStateOf<List<StockShortfall>>(emptyList()) }
    LaunchedEffect(id, reload) {
        try { allocation = if (own) api.myAllocation(id) else api.allocation(id); error = null; unconfirmed = false }
        catch (failure: Exception) { error = regionError(failure, if (own) Operation.DELIVERIES else Operation.ALLOCATIONS, detail = true) }
    }
    val pins = allocation?.stops.orEmpty().mapNotNull { it.pin() }
    val origin = allocation?.dispatchOrigin?.pin()
    val mapPins = if (own && origin != null) DeliveryRoutes.ordered(origin, pins) else pins
    val title = if (own) "Delivery" else "Allocation"
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val state = androidx.compose.foundation.lazy.rememberLazyListState()
    val stops = allocation?.stops.orEmpty().sortedBy { it.sequence }
    Screen(title, { nav.popBackStack() }) {
        ListWithMapLayout(map = {
            MapPanel("$title map", mapPins, origin, allocation == null, selected, { store ->
                selected = store
                val index = stops.indexOfFirst { it.storeId == store }
                if (index >= 0) scope.launch { state.scrollToItem(index + 1) }
            }, if (canManage) ({ nav.navigate("dispatch-point") }) else null,
                { reload++ }, dataError = error.takeIf { allocation == null }, own = own, route = own && origin != null)
        }) {
            LazyColumn(state = state, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    RegionNotice(error) { reload++ }
                    if (allocation == null && error == null) CircularProgressIndicator()
                    allocation?.let {
                        Text("${it.deliveryDate} · ${if (it.status == "Assigned" && it.readyForWarehouseAt != null) "Ready for warehouse" else it.status}",
                            style = MaterialTheme.typography.headlineSmall)
                        Text(origin?.let { "Pickup: ${it.label}" } ?: "No pickup location recorded")
                        if (own && origin != null) TextButton(onClick = {
                            if (!openMapIntent(context, DeliveryRoutes.destinationUrl(origin)))
                                error = Diagnostics.message(Diagnostics.deviceFailure("navigation_unavailable", Operation.NAVIGATION))
                        }) { Text("Navigate to pickup") }
                        if (it.status in setOf("Assigned", "Completed") &&
                            (canManage || own && user.can("deliveries.record_own"))) {
                            Button(onClick = { nav.navigate("${allocationDetailRoute(id, own)}/fulfillment") }) {
                                Text(if (own) "Delivery and returns" else "Delivery and warehouse")
                            }
                        }
                    }
                    allocation?.notes?.let { Text(it) }
                }
                items(stops, key = { it.storeId }) { stop ->
                    OutlinedCard(onClick = { selected = stop.storeId }, modifier = Modifier.fillMaxWidth(),
                        border = rowBorder(selected == stop.storeId)) { Column(Modifier.padding(12.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            EntityPhoto(stop.imageId, PhotoKind.Store)
                            Text("${stop.sequence}. ${stop.storeName ?: stop.storeId}", style = MaterialTheme.typography.titleMedium)
                        }
                        stop.sourceClusterName?.let { Text(it, style = MaterialTheme.typography.labelMedium) }
                        stop.items.forEach {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                EntityPhoto(it.imageId, PhotoKind.Product, 32.dp)
                                Text("${it.sku ?: it.productId} × ${it.quantity} · ₹${it.unitPrice}")
                            }
                        }
                    } }
                }
                allocation?.let { a -> item {
                    if (own) {
                        if (origin != null) Text("Suggested order by distance from ${origin.label}")
                        DeliveryNavigation(id, origin?.takeIf { pins.size == a.stops.size }, mapPins)
                        if (pins.size != a.stops.size) Text("Some stores are missing GPS coordinates. Ask your manager to update their locations.")
                    }
                    shortfalls.forEach { Text("${it.sku}: requested ${it.requested}, available ${it.available}") }
                    if (canManage) {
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
private data class DraftStop(
    val store: Store,
    val lines: List<DraftLine> = emptyList(),
    val sourceCluster: ClusterOption? = null
)

@Composable fun AllocationWizard(api: Api, nav: NavHostController, id: String? = null, manageDispatch: Boolean = true) {
    val scope = rememberCoroutineScope()
    var step by rememberSaveable { mutableIntStateOf(0) }; var date by rememberSaveable { mutableStateOf(LocalDate.now().toString()) }; var notes by rememberSaveable { mutableStateOf("") }; var executive by rememberSaveable { mutableStateOf("") }
    var users by remember { mutableStateOf<List<User>?>(null) }; var stores by remember { mutableStateOf<List<Store>?>(null) }; var products by remember { mutableStateOf<List<Product>?>(null) }; var stops by remember { mutableStateOf<List<DraftStop>>(emptyList()) }; var error by remember { mutableStateOf<String?>(null) }; var busy by remember { mutableStateOf(false) }; var saved by remember { mutableStateOf<Allocation?>(null) }; var serverShortfalls by remember { mutableStateOf<List<StockShortfall>>(emptyList()) }
    var reload by remember { mutableIntStateOf(0) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var unconfirmed by remember { mutableStateOf(false) }
    var pricingErrors by remember { mutableStateOf<Map<Pair<String, String>, String>>(emptyMap()) }
    var pricingPending by remember { mutableStateOf<Set<Pair<String, String>>>(emptySet()) }
    var pickClusters by rememberSaveable { mutableStateOf(false) }
    var executiveOverride by rememberSaveable { mutableStateOf(id != null) }
    var clusterDefaults by remember { mutableStateOf<Map<String, String?>>(emptyMap()) }
    var importing by remember { mutableStateOf(false) }
    var importNotice by remember { mutableStateOf<String?>(null) }
    var storeSearch by rememberSaveable { mutableStateOf("") }
    var network by remember { mutableStateOf<DispatchNetwork?>(null) }
    var pointId by rememberSaveable { mutableStateOf<Int?>(null) }
    var pickPoint by rememberSaveable { mutableStateOf(false) }
    val multi = network?.multiPointEnabled == true
    val point = network?.points?.firstOrNull { it.id == pointId }
    val originReady = !multi || point != null
    fun eligible(store: Store): Boolean = !multi ||
        point != null && (store.clusterId == null || store.dispatchOrigin?.id == point.id)
    val excluded = stops.filterNot { eligible(it.store) }
    val importedClusterIds = stops.mapNotNull { it.sourceCluster?.id }.distinct()
    val activeExecutives = users.orEmpty().filter { it.isActive }
    val suggested = AllocationPlanning.sharedExecutive(importedClusterIds.map { clusterDefaults[it] },
        activeExecutives.map { it.id }.toSet())
    LaunchedEffect(executiveOverride, suggested) {
        if (!executiveOverride) executive = suggested.orEmpty()
    }
    LaunchedEffect(reload) {
        loadError = null
        try {
            val facilities = api.readDispatchAvailability().network
            users = loadPages { api.users(page = it, deliveryEligible = true) }
            stores = loadPages { api.stores(active = true, page = it) }
            products = loadPages { api.products(active = true, page = it) }
            network = facilities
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
                pointId = allocation.dispatchPointId
                stops = allocation.stops.sortedBy { it.sequence }.map { stop ->
                    DraftStop(storeById.getValue(stop.storeId), stop.items.map { item ->
                        val product = productById.getValue(item.productId)
                        DraftLine(product, item.quantity.toString(), item.unitPrice ?: product.defaultPrice, item.saveAsStorePrice)
                    }, stop.sourceClusterId?.takeIf { !facilities.multiPointEnabled || it == storeById[stop.storeId]?.clusterId }
                        ?.let { ClusterOption(it, stop.sourceClusterName.orEmpty()) })
                }
                saved = allocation
            }
        } catch (failure: Exception) { loadError = readable(failure, Operation.ALLOCATIONS) }
    }
    fun importClusters(selection: List<ClusterOption>) {
        if (busy || importing || !originReady) return
        pickClusters = false
        importing = true
        importNotice = null
        error = null
        scope.launch {
            try {
                // Fetch the full selection before changing the draft so an incomplete import can be retried.
                val clusters = selection.map { api.allocationCluster(it.id, point?.id.takeIf { multi }) }
                clusterDefaults = clusterDefaults + clusters.associate { it.id to it.defaultExecutiveId }
                val imports = clusters.flatMap { cluster ->
                    val source = ClusterOption(cluster.id, cluster.name)
                    cluster.stores.map { DraftStop(it, sourceCluster = source) }
                }
                val memberIds = clusters.associate { cluster -> cluster.id to cluster.stores.map { it.id }.toSet() }
                var moved = 0
                val reviewed = stops.map { stop ->
                    val source = stop.sourceCluster?.id
                    if (source != null && memberIds[source]?.let { stop.store.id !in it } == true) {
                        moved++
                        stop.copy(sourceCluster = null)
                    } else stop
                }
                stops = AllocationPlanning.mergeStops(reviewed, imports, { it.store.id }) { existing, incoming ->
                    if (existing.sourceCluster == null) existing.copy(sourceCluster = incoming.sourceCluster) else existing
                }
                val empty = clusters.filter { it.stores.isEmpty() }.map { it.name }
                importNotice = listOfNotNull(
                    if (moved > 0) "$moved moved stores are still selected individually. Review the stop list." else null,
                    if (empty.isNotEmpty()) "${empty.joinToString()} · No active stores" else null
                ).joinToString("\n").ifBlank { null }
            } catch (failure: Exception) {
                error = regionError(failure, Operation.ALLOCATIONS)
            } finally { importing = false }
        }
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
    fun body() = AllocationInput(executive, date, notes.ifBlank { null }, stops.mapIndexed { index, stop -> AllocationStop(storeId = stop.store.id, sequence = index + 1, sourceClusterId = stop.sourceCluster?.id, items = stop.lines.map { line -> AllocationItem(productId = line.product.id, quantity = line.quantity.toInt(), unitPrice = line.price, saveAsStorePrice = line.remember) }) }, point?.id.takeIf { multi })
    fun submit(assign: Boolean) {
        if (busy || unconfirmed || !originReady || excluded.isNotEmpty()) return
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
                val membershipChanged = mapped.problem?.code in setOf("cluster_membership_changed", "cluster_unavailable",
                    "dispatch_cluster_changed", "dispatch_coverage_changed", "dispatch_point_required", "dispatch_point_unavailable")
                unconfirmed = mapped.code == "write_unconfirmed" || mapped.code == "conflict" && !membershipChanged
                if (membershipChanged) {
                    step = if (mapped.problem?.code?.startsWith("dispatch_point_") == true) 0 else 1
                    if (multi) {
                        try {
                            network = api.dispatchNetwork()
                            stores = loadPages { api.stores(active = true, page = it) }
                            val latest = stores.orEmpty().associateBy { it.id }
                            stops = stops.map { stop -> latest[stop.store.id]?.let { store ->
                                stop.copy(store = store, sourceCluster = stop.sourceCluster?.takeIf { it.id == store.clusterId })
                            } ?: stop }
                        } catch (refreshFailure: Exception) {
                            loadError = readable(refreshFailure, Operation.ALLOCATIONS)
                        }
                    }
                }
                error = (if (assign && draftSaved) "Draft saved. Check the assignment before trying again.\n" else "") +
                    Diagnostics.message(mapped)
            } finally { busy = false }
        }
    }
    Screen("${if (id == null) "New" else "Edit"} allocation · ${step + 1}/4", { if (step > 0) step-- else nav.popBackStack() }) {
        ErrorNotice(error)
        if (unconfirmed) TextButton(onClick = { nav.popBackStack() }) { Text("Back to check allocation") }
        ErrorNotice(loadError) { reload++ }
        val ready = loadError == null && network != null && users != null && stores != null && products != null && (id == null || saved != null)
        if (!ready) {
            if (loadError == null) CircularProgressIndicator()
            return@Screen
        }
        when (step) {
            0 -> {
                LazyColumn(Modifier.weight(1f).imePadding(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    item {
                        if (multi) {
                            Text("Dispatch point", style = MaterialTheme.typography.titleMedium)
                            OutlinedButton(enabled = !importing && network?.points.orEmpty().isNotEmpty(), onClick = { pickPoint = true }) {
                                Text(point?.name ?: "Choose dispatch point")
                            }
                            if (network?.points.isNullOrEmpty()) {
                                Text("No active dispatch points. Set up a dispatch point before creating an allocation.")
                                if (manageDispatch) TextButton(onClick = { nav.navigate("dispatch-point") }) { Text("Manage dispatch points") }
                                TextButton(onClick = { reload++ }) { Text("Refresh dispatch points") }
                            }
                        }
                        OutlinedButton(enabled = !importing && originReady, onClick = { pickClusters = true }) { Text("Load from clusters") }
                        if (importing) CircularProgressIndicator(Modifier.size(24.dp))
                        importNotice?.let { Text(it) }
                        Text("Delivery assignee", style = MaterialTheme.typography.titleMedium)
                        if (importedClusterIds.isNotEmpty() && suggested == null && !executiveOverride)
                            Text("Choose the assignee for this allocation.")
                    }
                    items(activeExecutives, key = { it.id }) { user ->
                        val choose = { executive = user.id; executiveOverride = true }
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            RadioButton(selected = executive == user.id, onClick = choose)
                            Text(user.fullName, modifier = Modifier.clickable(onClick = choose))
                        }
                    }
                    item {
                        if (suggested != null && executiveOverride)
                            TextButton(onClick = { executiveOverride = false }) { Text("Use cluster default") }
                        OutlinedTextField(date, { date = it }, label = { Text("Delivery date (YYYY-MM-DD)") },
                            modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(notes, { notes = it }, label = { Text("Notes") }, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
            1 -> {
                Text("Choose stores and visit order", style = MaterialTheme.typography.titleMedium)
                OutlinedButton(enabled = !importing && originReady, onClick = { pickClusters = true }) { Text("Load from clusters") }
                if (excluded.isNotEmpty()) Text("Remove stops outside ${point?.name ?: "the selected dispatch point"} or change the dispatch point.")
                if (importing) CircularProgressIndicator(Modifier.size(24.dp))
                importNotice?.let { Text(it) }
                if (executive.isBlank()) Text("Go back to choose the assignee for these stops.")
                LazyColumn(Modifier.weight(1f).imePadding(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    item { Text("${stops.size} selected", style = MaterialTheme.typography.titleSmall) }
                    items(stops.size, key = { "stop:" + stops[it].store.id }) { index ->
                        val stop = stops[index]
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("${index + 1}. ${stop.store.name}")
                                stop.sourceCluster?.let { Text(it.name, style = MaterialTheme.typography.bodySmall) }
                                if (!eligible(stop.store)) Text("Outside this dispatch point", color = MaterialTheme.colorScheme.error)
                            }
                            TextButton(enabled = index > 0, onClick = {
                                stops = stops.toMutableList().apply { add(index - 1, removeAt(index)) }
                            }) { Text("↑") }
                            TextButton(enabled = index < stops.lastIndex, onClick = {
                                stops = stops.toMutableList().apply { add(index + 1, removeAt(index)) }
                            }) { Text("↓") }
                            TextButton(onClick = { stops = stops.filterNot { it.store.id == stop.store.id } }) { Text("Remove") }
                        }
                    }
                    item {
                        OutlinedTextField(storeSearch, { storeSearch = it }, label = { Text("Search individual stores") },
                            singleLine = true, modifier = Modifier.fillMaxWidth())
                    }
                    val selectedIds = stops.map { it.store.id }.toSet()
                    items(stores.orEmpty().filter {
                        eligible(it) && it.id !in selectedIds && (it.name.contains(storeSearch, true) || it.clusterName.orEmpty().contains(storeSearch, true))
                    }, key = { "available:" + it.id }) { store ->
                        TextButton(onClick = { stops = stops + DraftStop(store) }) {
                            EntityPhoto(store.imageId, PhotoKind.Store, 32.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("Add ${store.name} · ${store.clusterName ?: "Unclustered"}")
                        }
                    }
                }
            }
            2 -> {
                LazyColumn(Modifier.weight(1f)) { items(stops) { stop -> Column { Text(stop.store.name, style = MaterialTheme.typography.titleMedium)
                    products.orEmpty().forEach { product -> val line = stop.lines.firstOrNull { it.product.id == product.id }; Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) { Checkbox(line != null, onCheckedChange = { checked -> stops = stops.map { s -> if (s.store.id != stop.store.id) s else s.copy(lines = if (checked) s.lines + DraftLine(product) else s.lines.filterNot { it.product.id == product.id }) }; if (checked) priceFor(stop.store.id, product) }); EntityPhoto(product.imageId, PhotoKind.Product, 32.dp); Spacer(Modifier.width(8.dp)); Text("${product.sku} · ${product.name} (${product.quantityOnHand} available)") }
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
                point?.let { Text("Pickup: ${it.name}") }
                Text(activeExecutives.find { it.id == executive }?.fullName.orEmpty())
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(stops, key = { it.store.id }) { stop ->
                        Text("${stop.store.name}: ${stop.lines.joinToString { "${it.product.sku} × ${it.quantity} @ ₹${it.price}" }}")
                    }
                    item {
                        if (shortfalls.isNotEmpty()) Text("Short stock: ${shortfalls.joinToString { "${it.sku} requested ${stockTotals[it.id]}, available ${it.quantityOnHand}" }}", color = MaterialTheme.colorScheme.error)
                        if (serverShortfalls.isNotEmpty()) Text("Server shortfall: ${serverShortfalls.joinToString { "${it.sku} requested ${it.requested}, available ${it.available}" }}", color = MaterialTheme.colorScheme.error)
                    }
                }
                Button(enabled = !busy && !unconfirmed && originReady && excluded.isEmpty(), onClick = { submit(assign = false) }) { Text("Save as Draft") }
                Button(enabled = !busy && !unconfirmed && originReady && excluded.isEmpty() && shortfalls.isEmpty(), onClick = { submit(assign = true) }) { Text("Assign") }
            }
        }
        if (step < 3) Button(enabled = !importing && originReady && when (step) {
            0 -> activeExecutives.any { it.id == executive } && runCatching { !LocalDate.parse(date).isBefore(LocalDate.now()) }.getOrDefault(false)
            1 -> activeExecutives.any { it.id == executive } && stops.isNotEmpty() && excluded.isEmpty()
            else -> stops.all { it.lines.isNotEmpty() && it.lines.all { line ->
                (line.quantity.toIntOrNull() ?: 0) > 0 && line.price.toBigDecimalOrNull()?.signum() == 1
            } }
        }, onClick = { step++ }) { Text("Next") }
    }
    if (pickClusters && originReady) ClusterPicker(api, { pickClusters = false }, multiple = true,
        dispatchPointId = point?.id.takeIf { multi }, onSelect = ::importClusters)
    if (pickPoint) AlertDialog(onDismissRequest = { pickPoint = false }, title = { Text("Choose dispatch point") },
        text = {
            LazyColumn(Modifier.heightIn(max = 300.dp)) {
                items(network?.points.orEmpty(), key = { it.id }) { facility ->
                    TextButton(onClick = { pointId = facility.id; pickPoint = false }) { Text(facility.name) }
                }
            }
        }, confirmButton = { TextButton(onClick = { pickPoint = false }) { Text("Cancel") } })
}

internal suspend fun <T> loadPages(fetch: suspend (Int) -> Page<T>): List<T> {
    val rows = mutableListOf<T>()
    var page = 1
    do {
        val batch = fetch(page++)
        rows += batch.items
    } while (batch.items.isNotEmpty() && rows.size < batch.totalCount)
    return rows
}
