package com.distribution.mobile

import android.content.ClipData
import android.content.Intent
import android.text.format.DateFormat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Assessment
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.LocalShipping
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.navigation.NavHostController
import com.distribution.mobile.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.ResponseBody
import java.io.File
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable fun ReportsScreen(api: Api, nav: NavHostController) {
    Screen("Reports", { nav.popBackStack() }) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Review inventory, product changes, and deliveries.")
        ReportZone()
        val links = listOf(
            Triple("Inventory summary", "Current stock and price for every active product", "report/inventory"),
            Triple("Stock and price history", "How a product’s stock and price changed over time", "report/products"),
            Triple("Deliveries report", "What was delivered to which store, by whom", "report/deliveries")
        )
        val icons = listOf(Icons.Default.Inventory2, Icons.Default.Assessment, Icons.Default.LocalShipping)
        links.forEachIndexed { index, (label, description, route) ->
            OutlinedCard(onClick = { nav.navigate(route) }, modifier = Modifier.fillMaxWidth()) {
                ListItem(headlineContent = { Text(label) }, supportingContent = { Text(description) },
                    leadingContent = { Icon(icons[index], null) })
            }
        }
        }
    }
}

private data class ColumnInfo(val key: String, val title: String, val help: String, val number: Boolean = false)
private data class ReportRow(val id: String, val cells: List<String>, val photo: String? = null)

@Composable private fun ReportZone() {
    val zone = ZoneId.systemDefault()
    val now = Instant.now().atZone(zone)
    val name = now.format(DateTimeFormatter.ofPattern("z", Locale.ENGLISH))
    val offset = if (now.offset == ZoneOffset.UTC) "UTC" else "UTC" + now.offset.id.replaceFirst(Regex("^([+-])0"), "$1")
    val zoneLabel = when {
        name == "UTC" || name == "GMT" || name.startsWith("GMT+") || name.startsWith("GMT-") ||
            name.startsWith("UTC+") || name.startsWith("UTC-") -> offset
        else -> "$name ($offset)"
    }
    var details by remember { mutableStateOf(false) }
    TextButton(onClick = { details = true }) { Text("All times shown in $zoneLabel") }
    if (details) AlertDialog(onDismissRequest = { details = false }, title = { Text("Report timezone") },
        text = { Text("${zone.getDisplayName(java.time.format.TextStyle.FULL, Locale.getDefault())} (${zone.id})") },
        confirmButton = { TextButton(onClick = { details = false }) { Text("Done") } })
}

@Composable private fun TableSort(
    columns: List<ColumnInfo>, sort: String, descending: Boolean, onSort: (String) -> Unit
) {
    ReportFilter("Sort: ${columns.firstOrNull { it.key == sort }?.title ?: columns.first().title} ${if (descending) "↓" else "↑"}",
        columns.map { ReportOption(it.key, it.title) }, onSort)
}

@Composable private fun ReportTable(
    columns: List<ColumnInfo>, rows: List<ReportRow>, sort: String, descending: Boolean, onSort: (String) -> Unit,
    photoKind: PhotoKind? = null, selected: String? = null, open: ((String) -> Unit)? = null,
    page: Int, pageSize: Int, total: Int, loadMore: () -> Unit, footer: ReportRow? = null
) {
    val scroll = rememberScrollState()
    var help by remember { mutableStateOf<ColumnInfo?>(null) }
    val listState = rememberLazyListState()
    LaunchedEffect(selected, rows) {
        val index = rows.indexOfFirst { it.id == selected }
        if (index >= 0) listState.animateScrollToItem(index)
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val narrow = maxWidth <= 360.dp
        Column {
            if (narrow) {
                Row {
                    TableSort(columns, sort, descending, onSort)
                    ReportFilter("Column help", columns.map { ReportOption(it.key, it.title) }) { key ->
                        help = columns.first { it.key == key }
                    }
                }
            } else Row(Modifier.background(MaterialTheme.colorScheme.surfaceVariant)) {
                ReportColumnHeader(columns.first(), sort, descending, onSort) { help = it }
                Row(Modifier.horizontalScroll(scroll)) {
                    columns.drop(1).forEach { ReportColumnHeader(it, sort, descending, onSort) { selectedColumn -> help = selectedColumn } }
                }
            }
            LazyColumn(Modifier.heightIn(max = 360.dp), state = listState) {
                items(rows + listOfNotNull(footer), key = { it.id }) { row ->
                    val index = rows.indexOf(row)
                    val color = when {
                        selected == row.id -> MaterialTheme.colorScheme.primaryContainer
                        index % 2 == 0 -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .35f)
                        else -> MaterialTheme.colorScheme.surface
                    }
                    val tap = if (open != null && row != footer) Modifier.clickable { open(row.id) } else Modifier
                    if (narrow) Column(Modifier.fillMaxWidth().background(color).then(tap).padding(8.dp)) {
                        if (photoKind != null) EntityPhoto(row.photo, photoKind, 32.dp)
                        columns.zip(row.cells).forEach { (column, value) ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(column.title, Modifier.weight(1f), fontWeight = FontWeight.Medium)
                                Text(value, Modifier.weight(1f), textAlign = if (column.number) TextAlign.End else TextAlign.Start)
                            }
                        }
                    } else Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).background(color).then(tap),
                        verticalAlignment = Alignment.CenterVertically) {
                        Row(Modifier.width(152.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (photoKind != null) EntityPhoto(row.photo, photoKind, 32.dp)
                            Text(row.cells.first(), maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(4.dp))
                        }
                        Row(Modifier.horizontalScroll(scroll)) {
                            columns.drop(1).zip(row.cells.drop(1)).forEach { (column, value) ->
                                Text(value, Modifier.width(152.dp).padding(8.dp), maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    textAlign = if (column.number) TextAlign.End else TextAlign.Start,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = if (column.number) "tnum" else null))
                            }
                        }
                    }
                    HorizontalDivider()
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Showing ${minOf(total, rows.size)} of $total", style = MaterialTheme.typography.bodySmall)
                if (page * pageSize < total) TextButton(onClick = loadMore) { Text("Load more") }
            }
        }
    }
    help?.let { column ->
        AlertDialog(onDismissRequest = { help = null }, title = { Text(column.title) }, text = { Text(column.help) },
            confirmButton = { TextButton(onClick = { help = null }) { Text("Done") } })
    }
}

@Composable private fun ReportColumnHeader(column: ColumnInfo, sort: String, descending: Boolean,
    onSort: (String) -> Unit, help: (ColumnInfo) -> Unit) {
    Row(Modifier.width(152.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(column.title + if (sort == column.key) if (descending) " ↓" else " ↑" else "",
            Modifier.weight(1f).clickable { onSort(column.key) }.padding(start = 8.dp), fontWeight = FontWeight.Bold)
        IconButton(onClick = { help(column) }, modifier = Modifier.size(40.dp).semantics { contentDescription = "${column.title} help" }) { Text("ⓘ") }
    }
}

private val inventoryColumns = listOf(
    ColumnInfo("name", "Product", "Current product name and SKU"),
    ColumnInfo("stock", "In stock", "Central inventory available now", true),
    ColumnInfo("price", "Price (₹)", "Default price per unit", true),
    ColumnInfo("stockChange", "Last stock change", "Most recent stock movement"),
    ColumnInfo("priceChange", "Last price change", "Most recent default price change"),
    ColumnInfo("status", "Status", "Availability relative to the low-stock threshold")
)

@Composable fun InventoryReports(api: Api, nav: NavHostController, choose: Boolean = false) {
    val use24 = DateFormat.is24HourFormat(LocalContext.current)
    var search by rememberSaveable { mutableStateOf("") }
    var status by rememberSaveable { mutableStateOf<String?>(null) }
    var sort by rememberSaveable { mutableStateOf("name") }
    var desc by rememberSaveable { mutableStateOf(false) }
    var page by rememberSaveable { mutableIntStateOf(1) }
    var reload by remember { mutableIntStateOf(0) }
    var rows by remember(search, status, sort, desc) { mutableStateOf<List<InventoryReportRow>>(emptyList()) }
    var data by remember(search, status, sort, desc) { mutableStateOf<InventoryReport?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(search, status, sort, desc, page, reload) {
        try {
            val reply = api.inventoryReport(search.ifBlank { null }, status, sort, desc, page)
            rows = if (page == 1) reply.items else (rows + reply.items).distinctBy { it.id }
            data = reply
            error = null
        } catch (failure: CancellationException) { throw failure }
        catch (failure: Exception) { error = readable(failure, Operation.REPORTS) }
    }
    Screen(if (choose) "Stock and price history" else "Inventory summary", { nav.popBackStack() }) {
        Text(if (choose) "Choose a product to see its changes over time." else "Current stock and default price for all active products")
        ReportZone()
        OutlinedTextField(search, { search = it; page = 1 }, label = { Text("Search SKU or name") }, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(null to "All", "LowStock" to "Low stock", "OutOfStock" to "Out of stock").forEach { (id, label) ->
                FilterChip(status == id, { status = id; page = 1 }, { Text(label) })
            }
        }
        RegionNotice(error) { reload++ }
        if (data == null && error == null) ReportSkeleton()
        data?.let { report ->
            Text("Low stock means ${report.lowStockThreshold} or fewer units")
            if (rows.isEmpty()) EmptyRegion("No products match these filters")
            else ReportTable(inventoryColumns, rows.map { row ->
                ReportRow(row.id, listOf("${row.name}\n${row.sku}", "${row.quantityOnHand} ${row.unitOfMeasure}", reportMoney(row.defaultPrice),
                    row.lastStockChangeAt?.let { shortTime(it, use24) } ?: "—", row.lastPriceChangeAt?.let { shortTime(it, use24) } ?: "—",
                    when (row.status) { "OutOfStock" -> "● Out of stock"; "LowStock" -> "▼ Low stock"; else -> "✓ In stock" }), row.imageId)
            }, sort, desc, { if (it == sort) desc = !desc else { sort = it; desc = false }; page = 1 }, PhotoKind.Product,
                open = { nav.navigate("report/$it") }, page = page, pageSize = report.pageSize, total = report.totalCount, loadMore = { page++ })
        }
    }
}

private class ReportRange(val first: LocalDate, val last: LocalDate, val zone: ZoneId) {
    val from = first.atStartOfDay(zone).toInstant().toString()
    val to = last.plusDays(1).atStartOfDay(zone).toInstant().toString()
    val label = first.format(DateTimeFormatter.ofPattern(if (first.year == last.year) "d MMM" else "d MMM yyyy", Locale.ENGLISH)) +
        " – " + last.format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun PeriodChips(range: ReportRange, chosen: Int, select: (Int, LocalDate, LocalDate) -> Unit) {
    var custom by remember { mutableStateOf(false) }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
        listOf(7, 30, 90).forEach { days ->
            FilterChip(chosen == days, {
                val now = LocalDate.now(range.zone)
                select(days, now.minusDays(days.toLong() - 1), now)
            }, { Text("$days days") })
        }
        FilterChip(chosen == 0, { custom = true }, { Text("Custom") })
    }
    Text(range.label, style = MaterialTheme.typography.bodySmall)
    if (custom) {
        fun LocalDate.utcMillis() = atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val picker = rememberDateRangePickerState(range.first.utcMillis(), range.last.utcMillis())
        DatePickerDialog(onDismissRequest = { custom = false }, confirmButton = {
            TextButton(enabled = picker.selectedStartDateMillis != null && picker.selectedEndDateMillis != null, onClick = {
                val first = Instant.ofEpochMilli(picker.selectedStartDateMillis!!).atZone(ZoneOffset.UTC).toLocalDate()
                val last = Instant.ofEpochMilli(picker.selectedEndDateMillis!!).atZone(ZoneOffset.UTC).toLocalDate()
                select(0, first, last)
                custom = false
            }) { Text("Apply") }
        }, dismissButton = { TextButton(onClick = { custom = false }) { Text("Cancel") } }) {
            DateRangePicker(state = picker, modifier = Modifier.heightIn(max = 520.dp))
        }
    }
}

private val stockColumns = listOf(
    ColumnInfo("time", "Time", "When the stock change happened, in the report timezone"),
    ColumnInfo("type", "What happened", "Type of stock movement"),
    ColumnInfo("change", "Change (units)", "Units added or removed", true),
    ColumnInfo("value", "Stock after", "Units in central stock after the change", true),
    ColumnInfo("reason", "Reason / reference", "Entered reason or the delivery or allocation reference"),
    ColumnInfo("actor", "By", "Who made the change")
)
private val priceColumns = listOf(
    ColumnInfo("time", "Time", "When the price changed, in the report timezone"),
    ColumnInfo("previous", "Old price (₹)", "Default price before the change", true),
    ColumnInfo("value", "New price (₹)", "Default price after the change", true),
    ColumnInfo("change", "Change (₹ and %)", "Signed difference from the previous price", true),
    ColumnInfo("actor", "By", "Who changed the price"),
    ColumnInfo("reason", "Reason", "Reason entered for the change")
)

@Composable fun ReportDetail(api: Api, id: String, nav: NavHostController) {
    val zone = ZoneId.systemDefault()
    val use24 = DateFormat.is24HourFormat(LocalContext.current)
    var first by rememberSaveable { mutableStateOf(LocalDate.now(zone).minusDays(29).toString()) }
    var last by rememberSaveable { mutableStateOf(LocalDate.now(zone).toString()) }
    var period by rememberSaveable { mutableIntStateOf(30) }
    val range = remember(first, last, zone) { ReportRange(LocalDate.parse(first), LocalDate.parse(last), zone) }
    var price by rememberSaveable { mutableStateOf(false) }
    var granularity by rememberSaveable { mutableStateOf("raw") }
    var page by rememberSaveable { mutableIntStateOf(1) }
    var sort by rememberSaveable { mutableStateOf("time") }
    var desc by rememberSaveable { mutableStateOf(true) }
    var reload by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var selected by remember(id, price, range, granularity) { mutableStateOf<String?>(null) }
    var data by remember(id, price, range, granularity, sort, desc) { mutableStateOf<ProductHistoryReport?>(null) }
    var rows by remember(id, price, range, granularity, sort, desc) { mutableStateOf(emptyList<ReportEvent>()) }
    val type = if (price) "price" else "quantity"
    val export = rememberExport("$type-history.csv") { api.exportHistory(id, type, zone.id, range.from, range.to, granularity) }
    LaunchedEffect(id, price, range, granularity, sort, desc, page, reload) {
        try {
            val report = api.historyReport(id, type, range.from, range.to, zone.id, granularity, sort, desc, page)
            data = report
            rows = if (page == 1) report.items else (rows + report.items).distinctBy { it.id }
            error = null
        } catch (failure: CancellationException) { throw failure }
        catch (failure: Exception) { error = readable(failure, Operation.REPORTS) }
    }
    Screen("Product history", { nav.popBackStack() }, actions = {
        ReportExportButton(data != null, export)
    }) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            data?.let { report -> ListItem(headlineContent = { Text(report.productName) },
                supportingContent = { Text("${report.sku} · ${report.unitOfMeasure}") },
                leadingContent = { EntityPhoto(report.imageId, PhotoKind.Product, 56.dp) }) }
            Text("Review stock movements and default price changes.")
            ReportZone()
            PeriodChips(range, period) { p, start, end -> period = p; first = start.toString(); last = end.toString(); page = 1 }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!price, { price = false; page = 1; sort = "time" }, { Text("Stock") })
                FilterChip(price, { price = true; page = 1; sort = "time" }, { Text("Price") })
            }
            if (!price) {
                val options = listOf(ReportOption("raw", "Every change"), ReportOption("daily", "Daily closing"),
                    ReportOption("weekly", "Weekly closing"), ReportOption("monthly", "Monthly closing"))
                ReportFilter("Show as: ${options.first { it.id == granularity }.name}", options) { granularity = it; page = 1 }
                Text("Closing = stock at the end of each day/week/month.")
            }
            RegionNotice(error) { reload++ }
            ErrorNotice(export.error)
            if (data == null && error == null) ReportSkeleton()
            data?.let { report ->
                HistoryMetrics(report, price)
                HistoryPlot(report, price, range, use24, selected) { point ->
                    selected = point
                    if (sort == "time" && rows.none { it.id == point }) {
                        val ids = report.chart.mapNotNull { it.id }.let { if (desc) it.reversed() else it }
                        val index = ids.indexOf(point)
                        if (index >= 0) page = index / report.pageSize + 1
                    }
                }
                Text(if (price) "Price changes" else "Stock changes", style = MaterialTheme.typography.titleMedium)
                Text("Open a column’s help for the meaning of each value.")
                if (rows.isNotEmpty()) ReportTable(if (price) priceColumns else stockColumns,
                    rows.map { row -> historyRow(row, price, use24, report.unitOfMeasure) }, sort, desc,
                    { if (it == sort) desc = !desc else { sort = it; desc = it == "time" }; page = 1 },
                    selected = selected, page = page, pageSize = report.pageSize, total = report.totalCount, loadMore = { page++ })
            }
        }
    }
}

private fun percent(raw: String?) = raw?.toBigDecimal()?.let { signed(it.setScale(1, RoundingMode.HALF_UP)) + "%" } ?: "—"
private fun statusLabel(code: String?) = when (code) {
    "Initial" -> "Initial stock"
    "Adjustment" -> "Manual adjustment"
    "Allocation" -> "Allocated to delivery"
    "AllocationReversal" -> "Allocation cancelled (stock returned)"
    "Return" -> "Customer return credited to stock"
    "Damage" -> "Damaged stock"
    "Receipt" -> "Undelivered stock received at warehouse"
    "FieldDelivery" -> "Direct delivery to store"
    "FieldDeliveryReversal" -> "Direct delivery voided (stock returned)"
    "Aggregate" -> "Closing stock"
    else -> code ?: "—"
}

private fun historyRow(row: ReportEvent, price: Boolean, use24: Boolean, unit: String): ReportRow {
    val time = shortTime(row.timestamp, use24)
    val actor = row.actorName ?: "—"
    val reason = row.reason ?: row.referenceName ?: "—"
    return ReportRow(row.id, if (price) listOf(time, row.previous?.let(::reportMoney) ?: "—", reportMoney(row.value),
        (row.change?.let { signed(it.toBigDecimal(), ::reportMoney) } ?: "—") + " (${percent(row.changePercent)})", actor, reason)
    else listOf(time, statusLabel(row.changeType), row.change?.let { "${signed(it.toBigDecimal())} $unit" } ?: "—",
        "${row.value} $unit", reason, actor))
}

@Composable private fun HistoryMetrics(report: ProductHistoryReport, price: Boolean) {
    val summary = report.summary
    fun value(text: String?) = text?.let { if (price) reportMoney(it) else "$it ${report.unitOfMeasure}" } ?: "—"
    val change = summary.change?.let { signed(it.toBigDecimal()) { amount -> value(amount.toPlainString()) } } ?: "—"
    val cells = listOf((if (price) "Current price" else "Current stock") to value(summary.current),
        "Change in period" to "$change (${percent(summary.changePercent)})",
        "Lowest" to value(summary.lowest), "Highest" to value(summary.highest))
    ReportMetrics(cells, columns = 2)
}

@Composable private fun HistoryPlot(report: ProductHistoryReport, price: Boolean, range: ReportRange, use24: Boolean,
    selected: String?, choose: (String) -> Unit) {
    Text(if (price) "Price over time" else "Stock level over time", style = MaterialTheme.typography.titleMedium)
    Text(if (price) "Default price per unit. The line stays flat between changes." else
        "Units in stock after each change. The line stays flat between changes.")
    if (report.summary.events == 0) {
        EmptyRegion(if (price) "No price changes in this period" else "No stock changes in this period", "Try a wider date range.")
        return
    }
    val points = report.chart
    if (points.isEmpty()) return
    val low = points.minOf { it.value.toDouble() }
    val high = points.maxOf { it.value.toDouble() }
    val padding = ((high-low)*.1).coerceAtLeast(if (price) .01 else 1.0)
    val bottom = if (price) (low-padding).coerceAtLeast(0.0) else 0.0
    val top = if (price) high+padding else maxOf(high+padding, report.lowStockThreshold.toDouble())
    val start = Instant.parse(range.from).toEpochMilli()
    val end = Instant.parse(range.to).toEpochMilli()
    fun x(point: ReportPoint) = ((Instant.parse(point.timestamp).toEpochMilli() - start).toDouble() / (end-start)).toFloat()
    fun y(value: Double) = (1 - (value-bottom)/(top-bottom)).toFloat()
    fun chooseAt(fraction: Float) { points.filter { it.id != null }.minByOrNull { kotlin.math.abs(x(it)-fraction) }?.id?.let(choose) }
    val ink = MaterialTheme.colorScheme.primary
    val grid = MaterialTheme.colorScheme.outlineVariant
    val reference = MaterialTheme.colorScheme.tertiary
    val chosen = points.firstOrNull { it.id != null && it.id == selected }
    val summary = "${if (price) "Price" else "Stock"} changed from ${points.first().value} to ${points.last().value} with ${report.summary.events} changes."
    val shortRange = Duration.between(Instant.parse(range.from), Instant.parse(range.to)).toHours() <= 49
    fun tick(fraction: Double): String {
        val time = Instant.ofEpochMilli(start + ((end - start - 1) * fraction).toLong()).atZone(range.zone)
        return time.format(DateTimeFormatter.ofPattern(if (shortRange) "HH:mm" else "d MMM", Locale.ENGLISH))
    }
    Text(if (price) "Price (₹ per unit)${if (bottom > 0) " · Axis starts above zero" else ""}" else "Stock (${report.unitOfMeasure})")
    Row(verticalAlignment = Alignment.Top) {
        Column(Modifier.height(166.dp).widthIn(min = 48.dp), verticalArrangement = Arrangement.SpaceBetween) {
            listOf(top, (top+bottom)/2, bottom).forEach { value ->
                Text(if (price) reportMoney(BigDecimal.valueOf(value)) else value.toInt().toString(),
                    style = MaterialTheme.typography.labelSmall)
            }
        }
        Box(Modifier.weight(1f).height(166.dp)) {
        Canvas(Modifier.fillMaxSize().semantics { contentDescription = summary }
            .pointerInput(points) { detectTapGestures { chooseAt(it.x / size.width) } }
            .pointerInput(points) { detectDragGestures { change, _ -> chooseAt(change.position.x / size.width); change.consume() } }) {
            (0..4).forEach { i -> val line = size.height*i/4; drawLine(grid, Offset(0f,line), Offset(size.width,line)) }
            if (!price) {
                val level = y(report.lowStockThreshold.toDouble())*size.height
                drawLine(reference, Offset(0f,level), Offset(size.width,level), 2.dp.toPx())
            }
            val path = Path()
            points.forEachIndexed { index, point ->
                val horizontal = x(point)*size.width
                val vertical = y(point.value.toDouble())*size.height
                if (index == 0) path.moveTo(horizontal, vertical)
                else { path.lineTo(horizontal, y(points[index-1].value.toDouble())*size.height); path.lineTo(horizontal, vertical) }
            }
            drawPath(path, ink, style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))
            points.filter { it.id != null }.forEach { point ->
                drawCircle(ink, 3.dp.toPx(), Offset(x(point)*size.width, y(point.value.toDouble())*size.height))
            }
            chosen?.let {
                val pos = x(it)*size.width
                drawLine(ink, Offset(pos,0f), Offset(pos,size.height))
            }
        }
        chosen?.event?.let { event ->
        OutlinedCard(Modifier.align(if (x(chosen) < .5f) Alignment.TopEnd else Alignment.TopStart)
            .widthIn(max = 170.dp).padding(4.dp)) {
            Column(Modifier.padding(10.dp)) {
                Text(shortTime(event.timestamp, use24), fontWeight = FontWeight.Bold)
                if (price) {
                    Text("Price: ${reportMoney(event.value)}")
                    event.previous?.let { Text("Was ${reportMoney(it)} (${percent(event.changePercent)})") }
                    event.actorName?.let { Text("Changed by $it") }
                } else {
                    Text("Stock: ${event.value} ${report.unitOfMeasure}")
                    event.change?.let { Text("Change: ${signed(it.toBigDecimal())} ${report.unitOfMeasure}") }
                    Text(statusLabel(event.changeType))
                }
            }
        }
        }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        listOf(0.0, .5, 1.0).forEach { Text(tick(it), style = MaterialTheme.typography.labelSmall) }
    }
    Text(if (shortRange) "Time" else "Date", Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
    if (!price) Text("Low-stock level (${report.lowStockThreshold} ${report.unitOfMeasure})", color = reference)
}

private val deliveryColumns = listOf(
    ColumnInfo("time", "Time", "When the delivery was recorded"),
    ColumnInfo("store", "Store", "Store receiving the delivery"),
    ColumnInfo("actor", "Executive", "Person who recorded the direct delivery"),
    ColumnInfo("lines", "Items", "Number of product lines", true),
    ColumnInfo("units", "Units", "Total quantity across items", true),
    ColumnInfo("amount", "Amount (₹)", "Total at the applied unit prices", true),
    ColumnInfo("status", "Status", "Completed or voided")
)

@Composable fun DeliveriesReportScreen(api: Api, nav: NavHostController) {
    val zone = ZoneId.systemDefault()
    val use24 = DateFormat.is24HourFormat(LocalContext.current)
    var first by rememberSaveable { mutableStateOf(LocalDate.now(zone).minusDays(29).toString()) }
    var last by rememberSaveable { mutableStateOf(LocalDate.now(zone).toString()) }
    var period by rememberSaveable { mutableIntStateOf(30) }
    val range = remember(first, last, zone) { ReportRange(LocalDate.parse(first), LocalDate.parse(last), zone) }
    var store by rememberSaveable { mutableStateOf<String?>(null) }
    var actor by rememberSaveable { mutableStateOf<String?>(null) }
    var status by rememberSaveable { mutableStateOf<String?>(null) }
    var page by rememberSaveable { mutableIntStateOf(1) }
    var sort by rememberSaveable { mutableStateOf("time") }
    var desc by rememberSaveable { mutableStateOf(true) }
    var retry by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var options by remember { mutableStateOf(DeliveryReportOptions(emptyList(), emptyList())) }
    var data by remember(range, store, actor, status, sort, desc) { mutableStateOf<DeliveryReport?>(null) }
    var rows by remember(range, store, actor, status, sort, desc) { mutableStateOf(emptyList<DirectDelivery>()) }
    val export = rememberExport("deliveries.csv") { api.exportDeliveries(range.from, range.to, zone.id, store, actor, status, sort, desc) }
    LaunchedEffect(retry) {
        try { options = api.deliveryReportOptions() }
        catch (failure: CancellationException) { throw failure }
        catch (failure: Exception) { error = readable(failure, Operation.REPORTS) }
    }
    LaunchedEffect(range, store, actor, status, sort, desc, page, retry) {
        try {
            val reply = api.deliveriesReport(range.from, range.to, store, actor, status, sort, desc, page)
            rows = if (page == 1) reply.items else (rows + reply.items).distinctBy { it.id }
            data = reply
            error = null
        } catch (failure: CancellationException) { throw failure }
        catch (failure: Exception) { error = readable(failure, Operation.REPORTS) }
    }
    Screen("Deliveries report", { nav.popBackStack() }, actions = {
        ReportExportButton(data != null, export)
    }) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Direct deliveries recorded by delivery executives")
            ReportZone()
            PeriodChips(range, period) { p, start, end -> period = p; first = start.toString(); last = end.toString(); page = 1 }
            val any = ReportOption("", "All")
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ReportFilter("Store: ${options.stores.firstOrNull { it.id == store }?.name ?: "All"}", listOf(any) + options.stores) { store = it.ifBlank { null }; page = 1 }
                ReportFilter("Executive: ${options.actors.firstOrNull { it.id == actor }?.name ?: "All"}", listOf(any) + options.actors) { actor = it.ifBlank { null }; page = 1 }
                ReportFilter("Status: ${status ?: "All"}", listOf(any, ReportOption("Completed", "Completed"), ReportOption("Voided", "Voided"))) { status = it.ifBlank { null }; page = 1 }
            }
            RegionNotice(error) { retry++ }
            ErrorNotice(export.error)
            if (data == null && error == null) ReportSkeleton()
            data?.let { result ->
                val totals = result.totals
                ReportMetrics(listOf("Deliveries" to totals.deliveries.toString(), "Units delivered" to totals.units.toString(),
                    "Total amount (₹)" to reportMoney(totals.totalAmount)), columns = 3)
                Text("Delivery records", style = MaterialTheme.typography.titleMedium)
                Text("Select a delivery to review what was handed over.")
                if (rows.isEmpty()) EmptyRegion("No deliveries match these filters")
                else ReportTable(deliveryColumns, rows.map { row ->
                    ReportRow(row.id, listOf(shortTime(row.deliveredAt, use24), row.storeName, row.actorName, row.lineCount.toString(),
                        row.units.toString(), reportMoney(row.totalAmount), row.status))
                }, sort, desc, { if (it == sort) desc = !desc else { sort = it; desc = it == "time" }; page = 1 },
                    open = { nav.navigate("direct/detail/$it") }, page = page, pageSize = result.pageSize, total = result.totalCount,
                    loadMore = { page++ }, footer = ReportRow("totals", listOf("Totals", "—", "—", "—",
                        totals.units.toString(), reportMoney(totals.totalAmount), "—")))
            }
        }
    }
}

@Composable private fun ReportFilter(label: String, options: List<ReportOption>, select: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }) { Text(label) }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option -> DropdownMenuItem(text = { Text(option.name) }, onClick = { expanded = false; select(option.id) }) }
        }
    }
}

@Composable private fun ReportSkeleton() {
    Column(Modifier.fillMaxWidth().semantics { contentDescription = "Loading report" }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        repeat(3) { Box(Modifier.fillMaxWidth().height(28.dp).background(MaterialTheme.colorScheme.surfaceVariant)) }
    }
}

private data class ExportAction(val busy: Boolean, val error: String?, val run: () -> Unit)

@Composable private fun ReportExportButton(ready: Boolean, export: ExportAction) {
    val configuration = LocalConfiguration.current
    if (configuration.screenWidthDp / configuration.fontScale < 350) {
        IconButton(enabled = ready && !export.busy, onClick = export.run) {
            Icon(Icons.Default.FileDownload, "Export CSV")
        }
    } else TextButton(enabled = ready && !export.busy, onClick = export.run) { Text("Export CSV") }
}

@Composable private fun ReportMetrics(values: List<Pair<String, String>>, columns: Int) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val fontScale = LocalConfiguration.current.fontScale
        if (maxWidth.value / fontScale < 350) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                values.forEach { (label, value) ->
                    OutlinedCard(Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(label, Modifier.weight(1f))
                            Text(value, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        } else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            values.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { (label, value) ->
                        OutlinedCard(Modifier.weight(1f).fillMaxHeight()) {
                            Column(Modifier.padding(8.dp)) { Text(label); Text(value, fontWeight = FontWeight.Bold) }
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun rememberExport(name: String, fetch: suspend () -> ResponseBody): ExportAction {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    return ExportAction(busy, error) {
        if (!busy) {
            busy = true
            error = null
            scope.launch {
                try {
                    val file = withContext(Dispatchers.IO) {
                        val directory = File(context.cacheDir, "report-exports").apply { mkdirs() }
                        directory.listFiles()?.filter { it.lastModified() < System.currentTimeMillis() - 86_400_000 }?.forEach { it.delete() }
                        val output = File(directory, "${java.util.UUID.randomUUID()}-$name")
                        fetch().use { response -> output.outputStream().use { response.byteStream().copyTo(it) } }
                        output
                    }
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.reports", file)
                    val send = Intent(Intent.ACTION_SEND).setType("text/csv").putExtra(Intent.EXTRA_STREAM, uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    send.clipData = ClipData.newRawUri(name, uri)
                    context.startActivity(Intent.createChooser(send, "Share CSV"))
                } catch (failure: CancellationException) { throw failure }
                catch (failure: Exception) { error = readable(failure, Operation.EXPORT) }
                finally { busy = false }
            }
        }
    }
}
