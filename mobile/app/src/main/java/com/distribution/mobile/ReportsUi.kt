package com.distribution.mobile

import android.content.Intent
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
    var type by remember { mutableStateOf("quantity") }; var days by remember { mutableIntStateOf(30) }; var quantities by remember { mutableStateOf<List<QuantityEvent>?>(null) }; var prices by remember { mutableStateOf<List<PriceEvent>?>(null) }; var error by remember { mutableStateOf<String?>(null) }; var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(id, type, days, reload) { val from = LocalDate.now().minusDays(days.toLong()).toString(); val to = LocalDate.now().plusDays(1).toString(); quantities = null; prices = null; try { if (type == "quantity") quantities = api.quantityHistory(id, from, to) else prices = api.priceHistory(id, from, to); error = null } catch (e: Exception) { error = readable(e) } }
    Screen("Product history", { nav.popBackStack() }) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf("quantity", "price").forEach { FilterChip(type == it, onClick = { type = it }, label = { Text(it.replaceFirstChar(Char::uppercase)) }) } }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf(7, 30, 90).forEach { FilterChip(days == it, onClick = { days = it }, label = { Text("${it}d") }) } }
        ErrorNotice(error) { reload++ }; if ((type == "quantity" && quantities == null || type == "price" && prices == null) && error == null) CircularProgressIndicator()
        val values = if (type == "quantity") quantities?.map { it.quantityAfter.toFloat() } else prices?.mapNotNull { it.newPrice.toFloatOrNull() }
        if (values?.isEmpty() == true) Text("No history in this period")
        if (!values.isNullOrEmpty()) HistoryChart(values, type == "price")
        if (type == "quantity") quantities?.let { list -> LazyColumn(Modifier.weight(1f)) { items(list) { event -> ListItem(headlineContent = { Text("${event.quantityAfter} (${if (event.delta >= 0) "+" else ""}${event.delta})") }, supportingContent = { Text("${event.timestamp} · ${event.changeType} · ${event.reason.orEmpty()}") }) } } }
        else prices?.let { list -> LazyColumn(Modifier.weight(1f)) { items(list) { event -> ListItem(headlineContent = { Text("₹${event.oldPrice ?: "—"} → ₹${event.newPrice}") }, supportingContent = { Text("${event.changedAt} · ${event.changedBy.orEmpty()}") }) } } }
        Button(onClick = { scope.launch { try { val csv = api.export(id, type).string(); context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/csv").putExtra(Intent.EXTRA_TEXT, csv), "Share CSV")) } catch (e: Exception) { error = readable(e) } } }) { Text("Export CSV") }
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
