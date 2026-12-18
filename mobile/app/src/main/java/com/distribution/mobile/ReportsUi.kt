package com.distribution.mobile

import android.content.Intent
import android.content.ActivityNotFoundException
import android.os.TransactionTooLargeException
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.distribution.mobile.core.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate

@Composable fun ReportsScreen(api: Api, nav: NavHostController) {
    var items by remember { mutableStateOf<List<InventoryItem>?>(null) }; var error by remember { mutableStateOf<String?>(null) }; var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(reload) { try { items = api.inventory(); error = null } catch (e: Exception) { error = readable(e) } }
    Screen("Reports", { nav.popBackStack() }) {
        ErrorNotice(error) { reload++ }; if (items == null && error == null) CircularProgressIndicator(); if (items?.isEmpty() == true) Text("No inventory data")
        items?.let { list -> LazyColumn { items(list) { p -> ListItem(headlineContent = { Text("${p.sku} · ${p.name}") }, supportingContent = { Text("${p.quantityOnHand} units · ₹${p.defaultPrice}${if (p.lowStock) " · Low stock" else ""}") }, modifier = Modifier.clickable { nav.navigate("report/${p.productId}") }) } } }
    }
}

@Composable fun ReportDetail(api: Api, id: String, nav: NavHostController) {
    val scope = rememberCoroutineScope(); val context = LocalContext.current
    var type by remember { mutableStateOf("quantity") }
    var days by remember { mutableIntStateOf(30) }
    var quantities by remember(id, type, days) { mutableStateOf<List<QuantityEvent>?>(null) }
    var prices by remember(id, type, days) { mutableStateOf<List<PriceEvent>?>(null) }
    var error by remember(id, type, days) { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var exportError by remember { mutableStateOf<String?>(null) }
    var exporting by remember { mutableStateOf(false) }
    LaunchedEffect(id, type, days, reload) { val from = LocalDate.now().minusDays(days.toLong()).toString(); val to = LocalDate.now().plusDays(1).toString(); try { if (type == "quantity") quantities = api.quantityHistory(id, from, to) else prices = api.priceHistory(id, from, to); error = null } catch (e: Exception) { error = readable(e, Operation.REPORTS) } }
    Screen("Product history", { nav.popBackStack() }) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf("quantity", "price").forEach { FilterChip(type == it, onClick = { type = it }, label = { Text(it.replaceFirstChar(Char::uppercase)) }) } }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf(7, 30, 90).forEach { FilterChip(days == it, onClick = { days = it }, label = { Text("${it}d") }) } }
        ErrorNotice(error) { reload++ }; if ((type == "quantity" && quantities == null || type == "price" && prices == null) && error == null) CircularProgressIndicator()
        val values = if (type == "quantity") quantities?.map { it.quantityAfter.toFloat() } else prices?.mapNotNull { it.newPrice.toFloatOrNull() }
        if (values?.isEmpty() == true) Text("No history in this period")
        if (!values.isNullOrEmpty()) HistoryChart(values, type == "price")
        if (type == "quantity") quantities?.let { list -> LazyColumn(Modifier.weight(1f)) { items(list) { event -> ListItem(headlineContent = { Text("${event.quantityAfter} (${if (event.delta >= 0) "+" else ""}${event.delta})") }, supportingContent = { Text("${event.timestamp} · ${event.changeType} · ${event.reason.orEmpty()}") }) } } }
        else prices?.let { list -> LazyColumn(Modifier.weight(1f)) { items(list) { event -> ListItem(headlineContent = { Text("₹${event.oldPrice ?: "—"} → ₹${event.newPrice}") }, supportingContent = { Text("${event.changedAt} · ${event.changedBy.orEmpty()}") }) } } }
        ErrorNotice(exportError)
        Button(enabled = !exporting, onClick = {
            val selectedType = type
            exporting = true
            exportError = null
            scope.launch {
                try {
                    val csv = withContext(Dispatchers.IO) { api.export(id, selectedType).use { it.string() } }
                    val share = Intent(Intent.ACTION_SEND).setType("text/csv").putExtra(Intent.EXTRA_TEXT, csv)
                    context.startActivity(Intent.createChooser(share, "Share CSV"))
                } catch (_: ActivityNotFoundException) {
                    exportError = Diagnostics.message(Diagnostics.deviceFailure("export_unavailable", Operation.EXPORT))
                } catch (_: SecurityException) {
                    exportError = Diagnostics.message(Diagnostics.deviceFailure("export_unavailable", Operation.EXPORT))
                } catch (_: TransactionTooLargeException) {
                    exportError = "The report is too large for the Android share screen."
                } catch (failure: Exception) {
                    exportError = "Couldn’t download the report.\n" + readable(failure, Operation.EXPORT)
                } finally { exporting = false }
            }
        }) { Text(if (exporting) "Downloading…" else "Export CSV") }
    }
}

@Composable private fun HistoryChart(values: List<Float>, step: Boolean) {
    val color = MaterialTheme.colorScheme.primary
    Canvas(Modifier.fillMaxWidth().height(180.dp)) {
        val min = values.minOrNull() ?: 0f; val max = values.maxOrNull() ?: 1f; val span = (max - min).coerceAtLeast(1f)
        fun x(i: Int) = if (values.size == 1) 0f else i * size.width / (values.size - 1)
        fun y(v: Float) = size.height - (v - min) / span * size.height
        val path = Path().apply { moveTo(x(0), y(values[0])); values.drop(1).forEachIndexed { index, v -> if (step) lineTo(x(index + 1), y(values[index])); lineTo(x(index + 1), y(v)) } }
        drawPath(path, color, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 3.dp.toPx()))
    }
}
