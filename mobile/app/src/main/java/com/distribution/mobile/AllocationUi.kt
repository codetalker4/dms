package com.distribution.mobile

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
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.distribution.mobile.core.*
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import retrofit2.HttpException
import java.time.LocalDate
import androidx.compose.ui.platform.LocalContext

@Composable fun AllocationList(api: Api, own: Boolean, nav: NavHostController) {
    var list by remember { mutableStateOf<Page<Allocation>?>(null) }; var error by remember { mutableStateOf<String?>(null) }; var reload by remember { mutableIntStateOf(0) }; var page by rememberSaveable { mutableIntStateOf(1) }
    var dispatch by remember { mutableStateOf<DispatchPoint?>(null) }
    LaunchedEffect(Unit) { try { dispatch = api.dispatchPoint() } catch (_: Exception) {} }
    LaunchedEffect(own, reload, page) { list = null; try { list = if (own) api.myAllocations(page) else api.allocations(page); error = null } catch (e: Exception) { error = readable(e) } }
    Screen(if (own) "My Deliveries" else "Allocations", { nav.popBackStack() }) {
        if (!own) Button(onClick = { nav.navigate("allocation/new") }) { Text("Create allocation") }
        ErrorNotice(error) { reload++ }; if (list == null && error == null) CircularProgressIndicator(); if (list?.items?.isEmpty() == true) Text("No allocations")
        list?.let { result -> LazyColumn(Modifier.weight(1f)) { items(result.items) { a -> ListItem(headlineContent = { Text(a.deliveryDate) }, supportingContent = { Text(a.status) }, modifier = Modifier.clickable { nav.navigate("allocation/${a.id}") }) } }; Row { if (page > 1) TextButton(onClick = { page-- }) { Text("Previous") }; if (page * result.pageSize < result.totalCount) TextButton(onClick = { page++ }) { Text("Next") } }; MapPanel(listOfNotNull(dispatch?.pin()) + result.items.flatMap { a -> a.stops.mapNotNull { it.pin() } }.distinctBy { it.id }, nav, if (own) "My Deliveries map" else "Allocations map") }
    }
}

@Composable fun AllocationDetail(api: Api, user: User, nav: NavHostController, id: String) {
    val scope = rememberCoroutineScope(); val own = !user.can("allocations.read")
    val context = LocalContext.current
    var dispatch by remember { mutableStateOf<DispatchPoint?>(null) }
    var legIndex by rememberSaveable(id) { mutableIntStateOf(0) }
    LaunchedEffect(id) { try { dispatch = api.dispatchPoint() } catch (_: Exception) {} }
    var allocation by remember { mutableStateOf<Allocation?>(null) }; var error by remember { mutableStateOf<String?>(null) }; var reload by remember { mutableIntStateOf(0) }; var action by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(id, reload) { try { allocation = if (own) api.myAllocation(id) else api.allocation(id); error = null } catch (e: Exception) { error = readable(e) } }
    Screen("Allocation", { nav.popBackStack() }) {
        ErrorNotice(error) { reload++ }; if (allocation == null && error == null) CircularProgressIndicator()
        allocation?.let { a ->
            Text("${a.deliveryDate} · ${a.status}", style = MaterialTheme.typography.headlineSmall)
            a.notes?.let { Text(it) }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                a.stops.sortedBy { it.sequence }.forEach { stop ->
                    Text("${stop.sequence}. ${stop.storeName ?: stop.storeId}", style = MaterialTheme.typography.titleMedium)
                    stop.items.forEach { line -> Text("${line.sku ?: line.productId} × ${line.quantity} · ₹${line.unitPrice}") }
                }
                val pins = a.stops.mapNotNull { it.pin() }
                val origin = dispatch?.pin()
                val mapPins = if (own && origin != null) DeliveryRoutes.ordered(origin, pins) else pins
                MapPanel(listOfNotNull(origin) + mapPins, nav, if (own) "Delivery route" else "Allocation map", route = own && origin != null)
                if (own) {
                    if (origin == null) Text("Dispatch Point has not been set")
                    else {
                        val ordered = DeliveryRoutes.ordered(origin, pins)
                        Text("Suggested order by distance from Dispatch Point")
                        ordered.forEachIndexed { index, pin ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("${index + 1}. ${pin.label} · ${"%.1f".format(DeliveryRoutes.distanceKm(origin, pin))} km", modifier = Modifier.weight(1f))
                                TextButton(onClick = { openMaps(context, DeliveryRoutes.url(listOf(origin, pin))) }) { Text("Navigate") }
                            }
                        }
                        val appLegs = DeliveryRoutes.legs(origin, ordered, 10)
                        val browserLegs = DeliveryRoutes.legs(origin, ordered, 4)
                        val hasMaps = remember { try { context.packageManager.getPackageInfo("com.google.android.apps.maps", 0); true } catch (_: Exception) { false } }
                        val legs = if (hasMaps) appLegs else browserLegs
                        if (legs.isNotEmpty()) Text("Google Maps leg ${legIndex.coerceAtMost(legs.lastIndex) + 1} of ${legs.size}")
                        if (appLegs.isNotEmpty()) Button(onClick = {
                            val index = legIndex.coerceAtMost(legs.lastIndex)
                            openMaps(context, DeliveryRoutes.url(legs[index]), hasMaps)
                            legIndex = (index + 1).coerceAtMost(legs.lastIndex)
                        }) { Text(if (legIndex == 0) "Open route in Google Maps" else "Open next leg in Google Maps") }
                    }
                }
            }
            if (user.can("allocations.update")) { if (a.status == "Draft") { Button(onClick = { nav.navigate("allocation/$id/edit") }) { Text("Edit draft") }; Button(onClick = { action = "assign" }) { Text("Assign") } }; if (a.status != "Cancelled") OutlinedButton(onClick = { action = "cancel" }) { Text("Cancel allocation") } }
        }
    }
    action?.let { selected -> AlertDialog(onDismissRequest = { action = null }, title = { Text(if (selected == "assign") "Assign allocation?" else "Cancel allocation?") }, text = { Text(if (selected == "assign") "Stock will be deducted." else "Assigned stock will be restored.") }, confirmButton = { TextButton(onClick = { scope.launch { try { val response = if (selected == "assign") api.assign(id) else api.cancel(id); if (response.isSuccessful) reload++ else error = "Could not $selected allocation (${response.code()})" } catch (e: Exception) { error = readable(e) }; action = null } }) { Text("Confirm") } }, dismissButton = { TextButton(onClick = { action = null }) { Text("Back") } }) }
}

private data class DraftLine(val product: Product, val quantity: String = "1", val price: String = "", val remember: Boolean = false)
private data class DraftStop(val store: Store, val lines: List<DraftLine> = emptyList())

@Composable fun AllocationWizard(api: Api, nav: NavHostController, id: String? = null) {
    val scope = rememberCoroutineScope()
    var step by rememberSaveable { mutableIntStateOf(0) }; var date by rememberSaveable { mutableStateOf(LocalDate.now().toString()) }; var notes by rememberSaveable { mutableStateOf("") }; var executive by rememberSaveable { mutableStateOf("") }
    var users by remember { mutableStateOf<List<User>?>(null) }; var stores by remember { mutableStateOf<List<Store>?>(null) }; var products by remember { mutableStateOf<List<Product>?>(null) }; var stops by remember { mutableStateOf<List<DraftStop>>(emptyList()) }; var error by remember { mutableStateOf<String?>(null) }; var busy by remember { mutableStateOf(false) }; var saved by remember { mutableStateOf<Allocation?>(null) }; var serverShortfalls by remember { mutableStateOf<List<StockShortfall>>(emptyList()) }
    LaunchedEffect(Unit) { try { users = api.users("DeliveryExecutive").items; val storeRows = mutableListOf<Store>(); var p = 1; var total = 0; do { val batch = api.stores(active = true, page = p++); storeRows += batch.items; total = batch.totalCount } while (storeRows.size < total); stores = storeRows; val productRows = mutableListOf<Product>(); p = 1; do { val batch = api.products(active = true, page = p++); productRows += batch.items; total = batch.totalCount } while (productRows.size < total); products = productRows } catch (e: Exception) { error = readable(e) } }
    LaunchedEffect(id, stores, products) { if (id != null && stores != null && products != null && saved == null) try { val allocation = api.allocation(id); saved = allocation; executive = allocation.deliveryExecutiveId; date = allocation.deliveryDate; notes = allocation.notes.orEmpty(); stops = allocation.stops.sortedBy { it.sequence }.mapNotNull { stop -> stores!!.firstOrNull { it.id == stop.storeId }?.let { store -> DraftStop(store, stop.items.mapNotNull { item -> products!!.firstOrNull { it.id == item.productId }?.let { product -> DraftLine(product, item.quantity.toString(), item.unitPrice ?: product.defaultPrice, item.saveAsStorePrice) } }) } } } catch (e: Exception) { error = readable(e) } }
    val stockTotals = AllocationPlanning.totals(stops.flatMap { stop -> stop.lines.map { PlannedQuantity(it.product.id, it.quantity.toIntOrNull() ?: 0) } })
    val shortfalls = stops.flatMap { it.lines }.map { it.product }.distinctBy { it.id }.filter { stockTotals.getOrDefault(it.id, 0) > it.quantityOnHand }
    fun body() = AllocationInput(executive, date, notes.ifBlank { null }, stops.mapIndexed { index, stop -> AllocationStop(storeId = stop.store.id, sequence = index + 1, items = stop.lines.map { line -> AllocationItem(productId = line.product.id, quantity = line.quantity.toInt(), unitPrice = line.price, saveAsStorePrice = line.remember) }) })
    Screen("${if (id == null) "New" else "Edit"} allocation · ${step + 1}/4", { if (step > 0) step-- else nav.popBackStack() }) {
        ErrorNotice(error); if (users == null || stores == null || products == null) CircularProgressIndicator()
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
                    products.orEmpty().forEach { product -> val line = stop.lines.firstOrNull { it.product.id == product.id }; Row { Checkbox(line != null, onCheckedChange = { checked -> stops = stops.map { s -> if (s.store.id != stop.store.id) s else s.copy(lines = if (checked) s.lines + DraftLine(product, price = product.defaultPrice) else s.lines.filterNot { it.product.id == product.id }) }; if (checked) scope.launch { try { val preview = api.pricePreview(stop.store.id, product.id); stops = stops.map { s -> if (s.store.id != stop.store.id) s else s.copy(lines = s.lines.map { l -> if (l.product.id == product.id) l.copy(price = preview.effectivePrice ?: preview.storePrice ?: preview.defaultPrice) else l }) } } catch (_: Exception) {} } }); Text("${product.sku} · ${product.name} (${product.quantityOnHand} available)") }
                        if (line != null) { Text("Default ₹${product.defaultPrice} · Remaining ${product.quantityOnHand - stockTotals.getOrDefault(product.id, 0)}")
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
                Button(enabled = !busy, onClick = { scope.launch { busy = true; try { saved = if (id == null) api.createAllocation(body()) else api.updateAllocation(id, body()); nav.popBackStack() } catch (e: Exception) { error = readable(e) }; busy = false } }) { Text("Save as Draft") }
                Button(enabled = !busy && shortfalls.isEmpty(), onClick = { scope.launch { busy = true; try { val allocation = if (id != null) api.updateAllocation(id, body()) else saved ?: api.createAllocation(body()).also { saved = it }; val result = api.assign(allocation.id); if (result.isSuccessful) nav.popBackStack() else { serverShortfalls = try { Json { ignoreUnknownKeys = true }.decodeFromString<StockProblem>(result.errorBody()?.string().orEmpty()).shortfalls } catch (_: Exception) { emptyList() }; error = "Assignment failed (${result.code()}). Check stock and retry." } } catch (e: Exception) { error = readable(e) }; busy = false } }) { Text("Assign") }
            }
        }
        if (step < 3) Button(enabled = when (step) { 0 -> executive.isNotBlank() && runCatching { !LocalDate.parse(date).isBefore(LocalDate.now()) }.getOrDefault(false); 1 -> stops.isNotEmpty(); else -> stops.all { it.lines.isNotEmpty() && it.lines.all { line -> (line.quantity.toIntOrNull() ?: 0) > 0 && line.price.toBigDecimalOrNull()?.signum() == 1 } } }, onClick = { step++ }) { Text("Next") }
    }
}
