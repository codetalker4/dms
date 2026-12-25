package com.distribution.mobile

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.distribution.mobile.core.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable fun ClusterPicker(
    api: Api, close: () -> Unit, multiple: Boolean = false,
    shortcuts: List<String> = emptyList(), onShortcut: (String) -> Unit = {},
    dispatchPointId: Int? = null, excludePointId: Int? = null,
    title: String = if (multiple) "Load from clusters" else "Choose cluster",
    selectionVerb: String = "Load", showDispatch: Boolean = false,
    onSelect: (List<ClusterOption>) -> Unit
) {
    var search by rememberSaveable { mutableStateOf("") }
    var page by rememberSaveable { mutableIntStateOf(1) }
    var retry by remember { mutableIntStateOf(0) }
    val result = clusterPage(search, page, retry, dispatchPointId, initial = { api.clusterOptions(it, page, dispatchPointId) })
    val selected = remember { mutableStateMapOf<String, ClusterOption>() }
    AlertDialog(
        onDismissRequest = close, title = { Text(title) },
        text = {
            Column {
                shortcuts.forEach { label -> TextButton(onClick = { onShortcut(label) }) { Text(label) } }
                ClusterSearch(search, "Search clusters") { search = it; page = 1 }
                ClusterPageNotice(result, "No clusters found") { retry++ }
                result.data?.let { data ->
                    LazyColumn(Modifier.heightIn(max = 260.dp)) {
                        items(data.items, key = { it.id }) { cluster ->
                            if (multiple) {
                                val checked = cluster.id in selected
                                fun toggle() {
                                    if (checked) selected.remove(cluster.id) else selected[cluster.id] = cluster
                                }
                                val enabled = excludePointId == null || cluster.dispatchPointId != excludePointId
                                Row(Modifier.fillMaxWidth().clickable(enabled = enabled) { toggle() }, verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(checked, { toggle() }, enabled = enabled)
                                    Column {
                                        Text(cluster.name)
                                        if (showDispatch) Text(cluster.dispatchPointName ?: "Unassigned",
                                            style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            } else TextButton(onClick = { onSelect(listOf(cluster)) }) { Text(cluster.name) }
                        }
                    }
                    PageFooter(page, data) { page = it }
                }
            }
        },
        confirmButton = {
            if (multiple) Button(enabled = selected.isNotEmpty(),
                onClick = { onSelect(selected.values.sortedBy { it.name }) }) { Text("$selectionVerb ${selected.size} selected") }
            else TextButton(onClick = close) { Text("Close") }
        },
        dismissButton = if (multiple) ({ TextButton(onClick = close) { Text("Cancel") } }) else null
    )
}

@Composable fun StoreClustersScreen(api: Api, nav: NavHostController) {
    var search by rememberSaveable { mutableStateOf("") }
    var page by rememberSaveable { mutableIntStateOf(1) }
    var retry by remember { mutableIntStateOf(0) }
    val result = clusterPage(search, page, retry, initial = { api.storeClusters(it, page) })
    Screen("Store Clusters", { nav.popBackStack() }, actions = {
        AddAction("Add cluster") { nav.navigate("store-cluster/new") }
    }) {
        ClusterSearch(search, "Search clusters") { search = it; page = 1 }
        ClusterPageNotice(result, "No store clusters yet") { retry++ }
        result.data?.let { data ->
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(data.items, key = { it.id }) { cluster ->
                    SummaryCard(false, { nav.navigate("store-cluster/${cluster.id}") }, cluster.name,
                        if (cluster.storeCount == 1) "1 store" else "${cluster.storeCount} stores") {
                        Text(cluster.defaultExecutiveName ?: "No default assignee")
                        Text(cluster.dispatchOrigin?.name ?: "Dispatch point unassigned")
                    }
                }
                item { PageFooter(page, data) { page = it } }
            }
        }
    }
}

@Composable fun StoreClusterForm(api: Api, nav: NavHostController, id: String? = null) {
    var name by rememberSaveable { mutableStateOf("") }
    var preferred by rememberSaveable { mutableStateOf<String?>(null) }
    var initialized by rememberSaveable { mutableStateOf(id == null) }
    var assignees by remember { mutableStateOf<List<User>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(id, retry) {
        try {
            if (id != null && !initialized) {
                val cluster = api.storeCluster(id)
                name = cluster.name
                preferred = cluster.defaultExecutiveId
                initialized = true
            }
            assignees = loadPages { api.users(page = it, deliveryEligible = true) }.filter { it.isActive }
            error = null
        } catch (failure: Exception) { error = regionError(failure, Operation.STORES) }
    }
    Screen(if (id == null) "New cluster" else "Edit cluster", { nav.popBackStack() }) {
        if (assignees == null || !initialized) {
            if (error == null) CircularProgressIndicator() else RegionNotice(error) { retry++ }
        } else {
            LazyColumn(Modifier.weight(1f).imePadding(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    OutlinedTextField(name, { name = it }, label = { Text("Cluster name") },
                        enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
                item { Text("Default assignee", style = MaterialTheme.typography.titleMedium) }
                item { AssigneeChoice("No default assignee", preferred == null, !busy) { preferred = null } }
                if (preferred != null && assignees.orEmpty().none { it.id == preferred })
                    item { Text("The saved assignee is unavailable. Select a new default or clear it.") }
                items(assignees.orEmpty(), key = { it.id }) { assignee ->
                    AssigneeChoice(assignee.fullName, preferred == assignee.id, !busy) { preferred = assignee.id }
                }
                item {
                    if (error != null) Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
                    Button(enabled = name.trim().length in 2..150 && !busy &&
                        (preferred == null || assignees.orEmpty().any { it.id == preferred }), onClick = {
                        busy = true
                        error = null
                        scope.launch {
                            try {
                                val input = ClusterInput(name.trim(), preferred)
                                if (id == null) {
                                    val cluster = api.createCluster(input)
                                    nav.popBackStack()
                                    nav.navigate("store-cluster/${cluster.id}")
                                } else {
                                    api.updateCluster(id, input).requireSuccess()
                                    nav.popBackStack()
                                }
                            } catch (failure: Exception) { error = regionError(failure, Operation.STORES) }
                            finally { busy = false }
                        }
                    }) { Text("Save cluster") }
                }
            }
        }
    }
}

@Composable private fun AssigneeChoice(name: String, selected: Boolean, enabled: Boolean, choose: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = choose), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected, choose, enabled = enabled)
        Text(name)
    }
}

@Composable fun StoreClusterDetail(api: Api, nav: NavHostController, id: String) {
    var page by rememberSaveable { mutableIntStateOf(1) }
    var retry by remember { mutableIntStateOf(0) }
    var archive by rememberSaveable { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var cluster by remember(id) { mutableStateOf<StoreCluster?>(null) }
    var clusterError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val result = clusterPage("", page, retry, initial = { api.stores(page = page, clusterId = id) })
    var selectedPin by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(id, retry) {
        try { cluster = api.storeCluster(id); clusterError = null }
        catch (failure: Exception) { clusterError = regionError(failure, Operation.STORES, true) }
    }
    Screen(cluster?.name ?: "Store cluster", { nav.popBackStack() }) {
        val details = cluster
        if (details == null) {
            if (clusterError == null) CircularProgressIndicator() else RegionNotice(clusterError) { retry++ }
        } else {
            ListWithMapLayout(map = {
                MapPanel("Cluster map", result.data?.items.orEmpty().map { it.pin() }, details.dispatchOrigin?.pin(),
                    result.data == null, selectedPin, { selectedPin = it }, null, { retry++ }, dataError = result.error)
            }) {
                LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        Text("Default assignee · ${details.defaultExecutiveName ?: "None"}")
                        Text("Dispatch point · ${details.dispatchOrigin?.name ?: "Unassigned"}")
                    }
                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { nav.navigate("store-cluster/$id/edit") }) { Text("Edit") }
                            Button(onClick = { nav.navigate("store-cluster/$id/members/add") }) { Text("Add stores") }
                        }
                    }
                    item {
                        if (details.storeCount > 0) TextButton(onClick = { nav.navigate("store-cluster/$id/members/remove") }) {
                            Text("Remove stores")
                        } else TextButton(onClick = { archive = true }) { Text("Archive empty cluster") }
                        if (error != null) RegionNotice(error) { error = null; retry++ }
                        ClusterPageNotice(result, "No stores in this cluster") { retry++ }
                    }
                    result.data?.let { data ->
                        items(data.items, key = { it.id }) { store ->
                            StoreSummary(store, details.dispatchOrigin?.pin(), selectedPin == store.id) {
                                selectedPin = store.id
                                nav.navigate("store/${store.id}")
                            }
                        }
                        item { PageFooter(page, data) { page = it } }
                    }
                }
            }
        }
    }
    if (archive) AlertDialog(onDismissRequest = { if (!busy) archive = false }, title = { Text("Archive this empty cluster?") },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    try { api.archiveCluster(id).requireSuccess(); nav.popBackStack() }
                    catch (failure: Exception) { error = regionError(failure, Operation.STORES) }
                    finally { busy = false; archive = false }
                }
            }) { Text("Archive") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = { archive = false }) { Text("Cancel") } })
}

@Composable fun StoreClusterMembers(api: Api, nav: NavHostController, id: String, remove: Boolean) {
    var search by rememberSaveable { mutableStateOf("") }
    var page by rememberSaveable { mutableIntStateOf(1) }
    var retry by remember { mutableIntStateOf(0) }
    var nearby by rememberSaveable { mutableStateOf(false) }
    var latitude by rememberSaveable { mutableStateOf<Double?>(null) }
    var longitude by rememberSaveable { mutableStateOf<Double?>(null) }
    var radius by rememberSaveable { mutableStateOf("5") }
    var range by rememberSaveable { mutableStateOf(5.0) }
    var queryLat by rememberSaveable { mutableStateOf<Double?>(null) }
    var queryLon by rememberSaveable { mutableStateOf<Double?>(null) }
    val selected = remember { mutableStateMapOf<String, Store>() }
    var confirm by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val results = clusterPage(search, page, retry, nearby, queryLat, queryLon, range, initial = { term ->
        if (nearby) {
            val anchorLat = queryLat
            val anchorLon = queryLon
            if (anchorLat == null || anchorLon == null) null
            else {
                val response = api.nearbyClusterStores(anchorLat, anchorLon, range, page)
                Page(response.items.map { StoreCandidate(it.store, it.distanceKm) }, response.page, response.pageSize, response.totalCount)
            }
        } else {
            val response = api.stores(search = term, page = page, clusterId = id.takeIf { remove })
            Page(response.items.map { StoreCandidate(it) }, response.page, response.pageSize, response.totalCount)
        }
    })
    fun reference(lat: Double, lon: Double) { latitude = lat; longitude = lon }
    fun searchNearby() {
        range = radius.toDouble()
        queryLat = latitude
        queryLon = longitude
        page = 1
        retry++
    }
    Screen(if (remove) "Remove cluster stores" else "Add stores to cluster", { nav.popBackStack() }) {
        if (!remove) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(false, true).forEach { option ->
                FilterChip(nearby == option, onClick = { nearby = option; page = 1 },
                    label = { Text(if (option) "Nearby" else "Search stores") })
            }
        }
        if (!nearby) ClusterSearch(search, "Search stores") { search = it; page = 1 }
        val candidates = results.data?.items.orEmpty()
        if (error != null) Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
        LazyColumn(Modifier.weight(1f).imePadding(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (nearby) item {
                Text("Tap the map or use a store as the reference point.")
                val anchor = latitude?.let { lat -> longitude?.let { lon -> MapPin("reference", "Reference point", lat, lon) } }
                EmbeddedMap(listOfNotNull(anchor) + candidates.map { it.store.pin() },
                    Modifier.fillMaxWidth().height(220.dp), onTap = ::reference,
                    onSelected = { chosen -> candidates.find { it.store.id == chosen }?.let { reference(it.store.latitude, it.store.longitude) } })
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(radius, { radius = it }, label = { Text("Radius in km") }, singleLine = true,
                        modifier = Modifier.weight(1f), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                    Button(enabled = anchor != null && (radius.toDoubleOrNull()?.let { it > 0 && it <= 1000 } == true),
                        onClick = ::searchNearby) { Text("Find nearby") }
                }
            }
            if (!nearby || queryLat != null) item { ClusterPageNotice(results, "No matching stores") { retry++ } }
            items(candidates, key = { it.store.id }) { candidate ->
                val store = candidate.store
                val checked = store.id in selected
                val canSelect = remove || store.clusterId != id
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(horizontal = 8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked, {
                                if (it) selected[store.id] = store else selected.remove(store.id)
                            }, enabled = canSelect && !busy)
                            Column {
                                Text(store.name)
                                Text(store.clusterName ?: "Unclustered", style = MaterialTheme.typography.bodySmall)
                                if (!store.isActive) Text("Inactive store", style = MaterialTheme.typography.bodySmall)
                                candidate.distanceKm?.let { Text("%.1f km from reference".format(it)) }
                            }
                        }
                        if (!remove && !nearby) TextButton(onClick = {
                            reference(store.latitude, store.longitude)
                            nearby = true
                            if (radius.toDoubleOrNull()?.let { it > 0 && it <= 1000 } == true) searchNearby()
                        }) { Text("Use as reference") }
                    }
                }
            }
            results.data?.let { data -> item { PageFooter(page, data) { page = it } } }
        }
        Button(enabled = selected.isNotEmpty() && !busy, onClick = { confirm = true }) {
            Text(if (remove) "Remove ${selected.size} selected" else "Add ${selected.size} selected")
        }
    }
    if (confirm) {
        val moving = selected.values.count { it.clusterId != null && it.clusterId != id }
        AlertDialog(onDismissRequest = { if (!busy) confirm = false },
            title = { Text(if (remove) "Remove selected stores?" else "Add selected stores?") },
            text = {
                if (remove) Text("Selected stores will become Unclustered.")
                else if (moving > 0) Text("$moving selected stores will move from their current clusters.")
            }, confirmButton = {
                TextButton(enabled = !busy && selected.isNotEmpty(), onClick = {
                    busy = true
                    error = null
                    val body = ClusterMembers(selected.values.map { ClusterMember(it.id, it.clusterId) })
                    scope.launch {
                        try {
                            (if (remove) api.removeClusterMembers(id, body) else api.addClusterMembers(id, body)).requireSuccess()
                            nav.popBackStack()
                        } catch (failure: Exception) {
                            val mapped = Diagnostics.failure(failure, Operation.STORES)
                            error = mapped.message
                            if (mapped.status == 409) { selected.clear(); retry++ }
                        } finally { busy = false; confirm = false }
                    }
                }) { Text(if (busy) "Saving…" else "Confirm") }
            }, dismissButton = { TextButton(enabled = !busy, onClick = { confirm = false }) { Text("Cancel") } })
    }
}

private data class StoreCandidate(val store: Store, val distanceKm: Double? = null)
private data class ClusterPage<T>(val data: Page<T>? = null, val error: String? = null)

@Composable private fun <T> clusterPage(
    search: String, page: Int, retry: Int, vararg keys: Any?, initial: suspend (String?) -> Page<T>?
): ClusterPage<T> {
    var result by remember(search, page, retry, *keys) { mutableStateOf(ClusterPage<T>()) }
    LaunchedEffect(search, page, retry, *keys) {
        try {
            if (search.isNotBlank()) delay(250)
            result = ClusterPage(initial(search.trim().takeIf { it.isNotEmpty() }))
        } catch (failure: Exception) { result = ClusterPage(error = regionError(failure, Operation.STORES)) }
    }
    return result
}

@Composable private fun <T> ClusterPageNotice(result: ClusterPage<T>, empty: String, retry: () -> Unit) {
    when {
        result.error != null -> RegionNotice(result.error, retry)
        result.data == null -> CircularProgressIndicator(Modifier.size(24.dp))
        result.data.items.isEmpty() -> Text(empty)
    }
}

@Composable private fun ClusterSearch(value: String, label: String, change: (String) -> Unit) {
    OutlinedTextField(value, change, label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth())
}
