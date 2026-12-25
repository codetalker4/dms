package com.distribution.mobile

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.distribution.mobile.core.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import retrofit2.Response
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

enum class FulfillmentPage { Overview, Delivery, Returns, Receipt }

private val fulfillmentJson = Json { ignoreUnknownKeys = true }
private val conditions = listOf("Sellable", "Damaged", "Expired")

@Composable fun FulfillmentScreen(
    api: Api, user: User, nav: NavHostController, id: String, own: Boolean,
    page: FulfillmentPage = FulfillmentPage.Overview, stopId: String? = null
) {
    val manager = !own && user.can("allocations.update")
    val driver = own && user.can("deliveries.record_own")
    var work by remember(id) { mutableStateOf<Fulfillment?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(id, reload) {
        loadError = null
        try {
            work = if (own) api.myFulfillment(id) else api.fulfillment(id)
        } catch (failure: Exception) {
            loadError = regionError(failure, if (own) Operation.DELIVERIES else Operation.ALLOCATIONS, detail = true)
        }
    }
    val title = when (page) {
        FulfillmentPage.Overview -> if (own) "Delivery and returns" else "Delivery and warehouse"
        FulfillmentPage.Delivery -> if (manager) "Correct delivery" else "Record delivery"
        FulfillmentPage.Returns -> "Record customer return"
        FulfillmentPage.Receipt -> "Warehouse reconciliation"
    }
    Screen(title, { nav.popBackStack() }) {
        Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val result = work
            if (loadError != null) RegionNotice(loadError) { reload++ }
            else if (result == null) CircularProgressIndicator()
            else {
                val stop = result.stops.find { it.stopId == stopId }
                val active = result.status == "Assigned" && result.trackingEnabled
                val onVehicle = active && result.readyForWarehouseAt == null
                val done = { nav.popBackStack(); Unit }
                when (page) {
                    FulfillmentPage.Overview ->
                        FulfillmentOverview(api, nav, id, own, result, manager, driver) { reload++ }
                    FulfillmentPage.Delivery -> if (stop != null && (manager || driver)) {
                        DeliveryForm(api, id, result, stop, manager,
                            active && (manager && stop.confirmed || driver && onVehicle && !stop.confirmed),
                            done) { reload++ }
                    } else Text("This store stop is unavailable.")
                    FulfillmentPage.Returns -> if (stop != null && driver) {
                        PickupForm(api, id, result, stop, onVehicle, done) { reload++ }
                    } else Text("This store stop is unavailable.")
                    FulfillmentPage.Receipt -> if (manager) {
                        ReceiptForm(api, id, result, active && result.readyForWarehouseAt != null, done) { reload++ }
                    } else Text("Only a manager can confirm a warehouse receipt.")
                }
            }
        }
    }
}

@Composable private fun FulfillmentOverview(
    api: Api, nav: NavHostController, id: String, own: Boolean, work: Fulfillment, manager: Boolean, driver: Boolean,
    refresh: () -> Unit
) {
    val route = "${allocationDetailRoute(id, own)}/fulfillment"
    val active = work.status == "Assigned" && work.trackingEnabled
    val onVehicle = active && work.readyForWarehouseAt == null
    if (!work.trackingEnabled) {
        Text(if (work.status == "Assigned") "Delivery tracking has not been enabled for this allocation."
            else "Delivery tracking is available after assignment.")
        if (manager && work.status == "Assigned") {
            val command = rememberSubmission<FulfillmentChange>({ api.enableFulfillment(id, it) }, refresh, refresh)
            var verified by rememberSaveable { mutableStateOf(false) }
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Checkbox(checked = verified, onCheckedChange = { verified = it }, enabled = !command.locked)
                Text("I verified the vehicle load and any prior deliveries or stock receipts for this allocation.")
            }
            command.Action("Enable delivery tracking", verified) { FulfillmentChange(requestId(), work.fulfillmentRevision) }
        }
        return
    }
    if (work.completedAt != null) Text("Closed at the warehouse", style = MaterialTheme.typography.titleMedium)
    else if (work.readyForWarehouseAt != null) Text("Ready for warehouse", style = MaterialTheme.typography.titleMedium)

    work.stops.forEach { stop ->
        OutlinedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stop.storeName, style = MaterialTheme.typography.titleMedium)
                Text(if (stop.confirmed) "Delivery confirmed" else "Confirmation pending")
                stop.items.filter { it.planned > 0 || (it.delivered ?: 0) > 0 }.forEach { item ->
                    Text("${item.sku} · ${item.planned} allocated" +
                        (item.delivered?.let { " · $it delivered" } ?: ""))
                }
                if (onVehicle && driver && !stop.confirmed || active && manager && stop.confirmed) {
                    OutlinedButton(onClick = { nav.navigate("$route/${stop.stopId}/delivery") }) {
                        Text(if (manager) "Correct delivery" else "Record delivery")
                    }
                }
                if (onVehicle && driver) {
                    OutlinedButton(onClick = { nav.navigate("$route/${stop.stopId}/returns") }) { Text("Record return") }
                }
            }
        }
    }

    if (driver && onVehicle) {
        val command = rememberSubmission<FulfillmentChange>({ api.readyForWarehouse(id, it) }, refresh, refresh)
        command.Action("Mark ready for warehouse", work.stops.all { it.confirmed }) {
            FulfillmentChange(requestId(), work.fulfillmentRevision)
        }
        if (work.stops.any { !it.confirmed }) Text("Confirm quantities at every store before warehouse handoff.")
    }
    if (manager && (work.readyForWarehouseAt != null || work.completedAt != null)) {
        Button(onClick = { nav.navigate("$route/receipt") }) {
            Text(if (work.completedAt == null) "Reconcile warehouse receipt" else "View warehouse receipt")
        }
    } else if (work.receipt.any { it.source == "CustomerReturn" }) {
        ReceiptSummary(work.receipt.filter { it.source == "CustomerReturn" })
    }
    if (work.activity.isNotEmpty()) {
        Text("Activity", style = MaterialTheme.typography.titleMedium)
        work.activity.asReversed().forEach { entry ->
            val store = work.stops.find { it.stopId == entry.stopId }
            val action = when (entry.kind) {
                "enabled" -> "Delivery tracking enabled"
                "delivery" -> "Delivery confirmed"
                "correction" -> "Delivery corrected"
                "pickup" -> "Customer return recorded"
                "ready" -> "Submitted to warehouse"
                "receipt" -> "Warehouse receipt confirmed"
                else -> entry.kind
            }
            Column {
                Text(listOfNotNull(action, store?.storeName).joinToString(" · "))
                Text(listOfNotNull(entry.actorName, localTime(entry.occurredAt)).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall)
                entry.deliveries?.takeIf { it.isNotEmpty() }?.let { lines ->
                    Text(lines.joinToString { line ->
                        val sku = store?.items?.find { it.productId == line.productId }?.sku ?: "SKU"
                        "$sku × ${line.quantity}"
                    }, style = MaterialTheme.typography.bodySmall)
                }
                entry.note?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}

@Composable private fun DeliveryForm(
    api: Api, id: String, work: Fulfillment, stop: FulfillmentStop, manager: Boolean, enabled: Boolean,
    done: () -> Unit, refresh: () -> Unit
) {
    val command = rememberSubmission<DeliveryChange>(
        { if (manager) api.correctDelivery(id, stop.stopId, it) else api.confirmDelivery(id, stop.stopId, it) },
        done, refresh
    )
    val initial = stop.items.filter { it.planned > 0 || (it.delivered ?: 0) > 0 }
    var quantities by rememberSaveable(stop.stopId) {
        mutableStateOf(fulfillmentJson.encodeToString(initial.associate { item ->
            item.productId to (item.delivered ?: item.planned).toString()
        }))
    }
    val amounts = fulfillmentJson.decodeFromString<Map<String, String>>(quantities)
    var note by rememberSaveable { mutableStateOf("") }
    var picking by rememberSaveable { mutableStateOf(false) }
    var search by rememberSaveable { mutableStateOf("") }

    Text(stop.storeName, style = MaterialTheme.typography.titleLarge)
    if (!enabled) Text("This delivery is locked.")
    stop.items.filter { it.productId in amounts }.forEach { item ->
        val value = amounts[item.productId].orEmpty()
        val count = value.toIntOrNull()
        QuantityField("${item.sku} · ${item.name}", value, enabled && !command.locked,
            count == null || count > item.available,
            "${item.planned} allocated · ${item.available} ${if (manager) "maximum corrected total" else "available on vehicle"} · ₹${item.unitPrice} per unit") {
            quantities = fulfillmentJson.encodeToString(amounts + (item.productId to it))
        }
        if (enabled && !command.locked && item.planned == 0 && item.delivered in listOf(null, 0)) {
            TextButton(onClick = { quantities = fulfillmentJson.encodeToString(amounts - item.productId) }) {
                Text("Remove added SKU")
            }
        }
    }
    val candidates = stop.items.filter { it.available > 0 && it.productId !in amounts }
    if (enabled && candidates.isNotEmpty() && !command.locked) {
        OutlinedButton(onClick = { picking = !picking }) { Text(if (picking) "Hide vehicle stock" else "Add SKU from vehicle") }
        if (picking) {
            OutlinedTextField(search, { search = it }, label = { Text("Search vehicle SKUs") }, singleLine = true,
                modifier = Modifier.fillMaxWidth())
            candidates.filter { it.sku.contains(search, true) || it.name.contains(search, true) }.forEach { item ->
                TextButton(onClick = {
                    quantities = fulfillmentJson.encodeToString(amounts + (item.productId to "1"))
                    picking = false
                }) { Text("${item.sku} · ${item.name} · ${item.available} available") }
            }
        }
    }
    if (manager) NoteField(note, { note = it }, "Correction reason", enabled && !command.locked)
    val valid = amounts.all { (key, text) ->
        val item = stop.items.find { it.productId == key }
        item != null && text.toIntOrNull()?.let { it in 0..item.available } == true
    }
    command.Action(if (manager) "Save correction" else "Confirm delivery",
        enabled && valid && (!manager || note.isNotBlank())) {
        val items = stop.items.mapNotNull { item ->
            amounts[item.productId]?.toIntOrNull()?.takeIf { it > 0 }?.let { DeliveryQuantity(item.productId, it, item.unitPrice) }
        }
        DeliveryChange(requestId(), work.fulfillmentRevision, note.trim().takeIf(String::isNotEmpty), items)
    }
}

@Serializable private data class PickupRow(val product: ReturnCatalogItem, val condition: String = "Sellable", val quantity: String = "1")

@Composable private fun PickupForm(
    api: Api, id: String, work: Fulfillment, stop: FulfillmentStop, enabled: Boolean,
    done: () -> Unit, refresh: () -> Unit
) {
    val command = rememberSubmission<PickupChange>({ api.recordPickup(id, stop.stopId, it) }, done, refresh)
    var draft by rememberSaveable { mutableStateOf("[]") }
    val rows = fulfillmentJson.decodeFromString<List<PickupRow>>(draft)
    var search by rememberSaveable { mutableStateOf("") }
    var showCatalog by rememberSaveable { mutableStateOf(true) }
    var page by rememberSaveable { mutableIntStateOf(1) }
    var retry by remember { mutableIntStateOf(0) }
    var catalog by remember(search, page, retry) { mutableStateOf<Page<ReturnCatalogItem>?>(null) }
    var catalogError by remember(search, page, retry) { mutableStateOf<String?>(null) }
    var note by rememberSaveable { mutableStateOf("") }
    val edit = enabled && !command.locked
    LaunchedEffect(search, page, retry, edit, showCatalog) {
        if (edit && showCatalog) {
            delay(250)
            try {
                catalog = api.returnCatalog(id, search.trim().takeIf(String::isNotEmpty), page)
            } catch (failure: Exception) {
                catalogError = regionError(failure, Operation.DELIVERIES)
            }
        }
    }
    Text(stop.storeName, style = MaterialTheme.typography.titleLarge)
    if (!enabled) Text("The warehouse handoff has been submitted.")
    val alreadyPicked = work.receipt.filter { it.stopId == stop.stopId }
    if (alreadyPicked.isNotEmpty()) ReceiptSummary(alreadyPicked)
    if (edit && !showCatalog) OutlinedButton(onClick = { showCatalog = true }) { Text("Add return SKU") }
    if (edit && showCatalog) {
        OutlinedTextField(search, { search = it; page = 1 }, label = { Text("Search return SKUs") },
            singleLine = true, modifier = Modifier.fillMaxWidth())
        when {
            catalogError != null -> RegionNotice(catalogError) { retry++ }
            catalog == null -> CircularProgressIndicator(Modifier.size(24.dp))
            catalog?.items?.isEmpty() == true -> Text("No matching SKUs")
            else -> catalog?.let { result ->
                result.items.forEach { product ->
                    TextButton(onClick = {
                        val condition = conditions.firstOrNull { kind ->
                            rows.none { it.product.productId == product.productId && it.condition == kind }
                        }
                        if (condition != null) {
                            draft = fulfillmentJson.encodeToString(rows + PickupRow(product, condition))
                            showCatalog = false
                        }
                    }, enabled = rows.count { it.product.productId == product.productId } < conditions.size) {
                        Text("Add ${product.sku} · ${product.name}")
                    }
                }
                PageFooter(page, result) { page = it }
            }
        }
    }
    rows.forEachIndexed { index, row ->
        fun replace(next: PickupRow) {
            draft = fulfillmentJson.encodeToString(rows.toMutableList().apply { set(index, next) })
        }
        QuantityField("${row.product.sku} · ${row.product.name}", row.quantity, edit,
            (row.quantity.toIntOrNull() ?: 0) <= 0) { replace(row.copy(quantity = it)) }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            conditions.forEach { condition ->
                FilterChip(row.condition == condition, onClick = { replace(row.copy(condition = condition)) },
                    enabled = edit && rows.withIndex().none { (other, item) ->
                        other != index && item.product.productId == row.product.productId && item.condition == condition
                    }, label = { Text(condition) })
            }
        }
        if (edit) TextButton(onClick = {
            draft = fulfillmentJson.encodeToString(rows.toMutableList().apply { removeAt(index) })
            if (rows.size == 1) showCatalog = true
        }) { Text("Remove ${row.product.sku}") }
    }
    if (enabled) NoteField(note, { note = it }, "Pickup note (optional)", edit)
    command.Action("Record return pickup", enabled && rows.isNotEmpty() && rows.all { (it.quantity.toIntOrNull() ?: 0) > 0 }) {
        PickupChange(requestId(), work.fulfillmentRevision, note.trim().takeIf(String::isNotEmpty),
            rows.map { ReturnQuantity(it.product.productId, it.quantity.toInt(), it.condition) })
    }
}

@Composable private fun ReceiptSummary(rows: List<ExpectedReceipt>) {
    Text("Customer returns", style = MaterialTheme.typography.titleMedium)
    rows.forEach { row ->
        Text("${row.sku} · ${row.expected} ${row.condition.lowercase()}" +
            (row.storeName?.let { " · $it" } ?: ""))
    }
}

@Composable private fun ReceiptForm(
    api: Api, id: String, work: Fulfillment, enabled: Boolean, done: () -> Unit, refresh: () -> Unit
) {
    val command = rememberSubmission<ReceiptChange>({ api.receiveFulfillment(id, it) }, done, refresh)
    var draft by rememberSaveable { mutableStateOf("{}") }
    val entries = fulfillmentJson.decodeFromString<Map<String, String>>(draft)
    var note by rememberSaveable { mutableStateOf("") }
    var checked by rememberSaveable(work.fulfillmentRevision) { mutableStateOf(false) }
    val edit = enabled && !command.locked
    val actual = work.receipt.associate { row ->
        row.key to ReceiptQuantity(row.key, entries["${row.key}:Sellable"]?.toIntOrNull() ?: 0,
            entries["${row.key}:Damaged"]?.toIntOrNull() ?: 0, entries["${row.key}:Expired"]?.toIntOrNull() ?: 0)
    }
    if (!enabled) Text(if (work.completedAt != null) "Receipt confirmed" else "Awaiting driver handoff")
    for ((source, label) in listOf("Undelivered" to "Undelivered vehicle stock", "CustomerReturn" to "Customer returns")) {
        Text(label, style = MaterialTheme.typography.titleMedium)
        val rows = work.receipt.filter { it.source == source }
        if (rows.isEmpty()) Text("None")
        rows.forEach { row ->
            Text("${row.sku} · ${row.name}", style = MaterialTheme.typography.titleSmall)
            Text(listOfNotNull("${row.expected} expected", row.storeName, row.condition).joinToString(" · "))
            val received = row.received
            if (received != null) Text("Received ${received.total} · ${received.sellable} sellable · ${received.damaged} damaged · ${received.expired} expired")
            else if (enabled) {
                conditions.filter { it != "Sellable" || row.condition == "Sellable" }.forEach { condition ->
                    val key = "${row.key}:$condition"
                    QuantityField("$condition received", entries[key].orEmpty(), edit,
                        actual.getValue(row.key).total > row.expected) {
                        draft = fulfillmentJson.encodeToString(entries + (key to it))
                        checked = false
                    }
                }
            }
        }
    }
    if (enabled) {
        val short = work.receipt.any { actual.getValue(it.key).total < it.expected }
        val valid = entries.values.all { it.isEmpty() || it.toIntOrNull() != null } &&
            work.receipt.all { actual.getValue(it.key).total <= it.expected }
        NoteField(note, { note = it }, if (short) "Explain missing units" else "Receipt note (optional)", edit)
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Checkbox(checked, { checked = it }, enabled = edit)
            Text("I checked these counts against the items received.")
        }
        command.Action("Confirm receipt and close", checked && valid && (!short || note.isNotBlank())) {
            ReceiptChange(requestId(), work.fulfillmentRevision, note.trim().takeIf(String::isNotEmpty), actual.values.toList())
        }
    } else if (command.locked) {
        command.Action("Confirm receipt and close", false) {
            ReceiptChange(requestId(), work.fulfillmentRevision, null, emptyList())
        }
    }
    if (work.completedAt != null) work.activity.lastOrNull { it.kind == "receipt" }?.note
        ?.takeIf(String::isNotBlank)?.let { Text(it) }
}

@Composable private fun QuantityField(
    label: String, value: String, enabled: Boolean, invalid: Boolean,
    detail: String? = null, change: (String) -> Unit
) {
    OutlinedTextField(value, { if (it.length <= 10 && it.all { c -> c in '0'..'9' }) change(it) },
        modifier = Modifier.fillMaxWidth(), enabled = enabled, isError = enabled && invalid, singleLine = true,
        label = { Text(label) }, supportingText = detail?.let { { Text(it) } },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
}

@Composable private fun NoteField(value: String, change: (String) -> Unit, label: String, enabled: Boolean) {
    OutlinedTextField(value, { if (it.length <= 500) change(it) }, label = { Text(label) },
        enabled = enabled, modifier = Modifier.fillMaxWidth())
}

private class Submission<T>(val locked: Boolean, private val action: @Composable (String, Boolean, () -> T) -> Unit) {
    @Composable fun Action(label: String, enabled: Boolean, value: () -> T) = action(label, enabled, value)
}

@Composable private inline fun <reified T> rememberSubmission(
    noinline submit: suspend (RequestBody) -> Response<Unit>, noinline done: () -> Unit, noinline refresh: () -> Unit
): Submission<T> {
    // Retain the exact request through retries and activity recreation after an uncertain response.
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var needsRefresh by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    return Submission(busy || pending != null) { label, enabled, value ->
        error?.let { message ->
            Text(message, color = MaterialTheme.colorScheme.error)
            if (needsRefresh) OutlinedButton(onClick = {
                needsRefresh = false
                error = null
                refresh()
            }) { Text("Reload allocation") }
        }
        if (pending != null && !busy && error == null)
            Text("The last submission is awaiting confirmation. Retry to check it.")
        Button(enabled = !busy && !needsRefresh && (enabled || pending != null), onClick = {
            val body = pending ?: fulfillmentJson.encodeToString(value()).also { pending = it }
            busy = true
            error = null
            scope.launch {
                try {
                    submit(body.toRequestBody("application/json".toMediaType())).requireSuccess()
                    pending = null
                    done()
                } catch (failure: Exception) {
                    val mapped = Diagnostics.failure(failure, Operation.DELIVERIES)
                    if (mapped.status in setOf(400, 401, 403, 404, 409, 413)) pending = null
                    error = mapped.problem?.errors?.values?.flatten()?.firstOrNull() ?: mapped.message
                    needsRefresh = mapped.status == 409
                } finally { busy = false }
            }
        }) { Text(if (busy) "Submitting…" else if (pending != null) "Retry submission" else label) }
    }
}

private fun requestId(): String = UUID.randomUUID().toString()

private fun localTime(value: String): String = runCatching {
    Instant.parse(value).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d MMM, h:mm a"))
}.getOrDefault(value)
