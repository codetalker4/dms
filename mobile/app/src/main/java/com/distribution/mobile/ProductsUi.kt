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

@Composable fun ProductsScreen(api: Api, user: User, nav: NavHostController) {
    var search by rememberSaveable { mutableStateOf("") }; var page by rememberSaveable { mutableIntStateOf(1) }; var data by remember { mutableStateOf<Page<Product>?>(null) }; var error by remember { mutableStateOf<String?>(null) }; var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(search, page, reload) { data = null; try { data = api.products(search.takeIf { it.isNotBlank() }, page = page); error = null } catch (e: Exception) { error = readable(e) } }
    Screen("Products", { nav.popBackStack() }) {
        OutlinedTextField(search, { search = it; page = 1 }, label = { Text("Search SKU or name") }, modifier = Modifier.fillMaxWidth())
        if (user.can("products.create")) Button(onClick = { nav.navigate("product/new") }) { Text("Add product") }
        ErrorNotice(error) { reload++ }; if (data == null && error == null) CircularProgressIndicator()
        if (data?.items?.isEmpty() == true) Text("No products found")
        data?.let { result -> LazyColumn(Modifier.weight(1f)) { items(result.items) { p -> ListItem(headlineContent = { Text("${p.sku} · ${p.name}") }, supportingContent = { Text("${p.quantityOnHand} ${p.unitOfMeasure} · ₹${p.defaultPrice}") }, modifier = Modifier.clickable { nav.navigate("product/${p.id}") }) } }; Row { if (page > 1) TextButton(onClick = { page-- }) { Text("Previous") }; if (page * result.pageSize < result.totalCount) TextButton(onClick = { page++ }) { Text("Next") } } }
    }
}

@Composable fun ProductDetail(api: Api, user: User, nav: NavHostController, id: String) {
    val scope = rememberCoroutineScope(); var product by remember { mutableStateOf<Product?>(null) }; var error by remember { mutableStateOf<String?>(null) }; var reload by remember { mutableIntStateOf(0) }; var adjust by remember { mutableStateOf(false) }; var confirm by remember { mutableStateOf(false) }
    LaunchedEffect(id, reload) { try { product = api.product(id); error = null } catch (e: Exception) { error = readable(e) } }
    Screen("Product", { nav.popBackStack() }) {
        ErrorNotice(error) { reload++ }; if (product == null && error == null) CircularProgressIndicator()
        product?.let { p -> Text(p.sku, style = MaterialTheme.typography.titleLarge); Text(p.name); Text("Stock: ${p.quantityOnHand} ${p.unitOfMeasure}"); Text("Default price: ₹${p.defaultPrice}"); p.description?.let { Text(it) }
            if (user.can("products.update")) { Button(onClick = { nav.navigate("product/$id/edit") }) { Text("Edit product") }; OutlinedButton(onClick = { adjust = true }) { Text("Adjust stock") }; TextButton(onClick = { confirm = true }) { Text(if (p.isActive) "Deactivate" else "Activate") } }
        }
    }
    if (adjust) StockDialog(onDismiss = { adjust = false }, onSave = { delta, reason -> scope.launch { try { api.adjustStock(id, StockAdjustment(delta, reason)); reload++; adjust = false } catch (e: Exception) { error = readable(e) } } })
    if (confirm && product != null) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("Change product status?") }, confirmButton = { TextButton(onClick = { scope.launch { try { api.productStatus(id, StatusInput(!product!!.isActive)); reload++ } catch (e: Exception) { error = readable(e) }; confirm = false } }) { Text("Confirm") } }, dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } })
}

@Composable private fun StockDialog(onDismiss: () -> Unit, onSave: (Int, String) -> Unit) {
    var delta by rememberSaveable { mutableStateOf("") }; var reason by rememberSaveable { mutableStateOf("") }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Adjust stock") }, text = { Column { OutlinedTextField(delta, { delta = it }, label = { Text("Change (+ or −)") }); OutlinedTextField(reason, { reason = it }, label = { Text("Reason") }) } }, confirmButton = { TextButton(enabled = delta.toIntOrNull() != null && reason.isNotBlank(), onClick = { onSave(delta.toInt(), reason.trim()) }) { Text("Save") } }, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@Composable fun ProductForm(api: Api, nav: NavHostController, id: String?) {
    val scope = rememberCoroutineScope(); var sku by rememberSaveable { mutableStateOf("") }; var name by rememberSaveable { mutableStateOf("") }; var description by rememberSaveable { mutableStateOf("") }; var unit by rememberSaveable { mutableStateOf("pcs") }; var quantity by rememberSaveable { mutableStateOf("0") }; var price by rememberSaveable { mutableStateOf("") }; var busy by remember { mutableStateOf(false) }; var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(id) { if (id != null) try { val p = api.product(id); sku = p.sku; name = p.name; description = p.description.orEmpty(); unit = p.unitOfMeasure; quantity = p.quantityOnHand.toString(); price = p.defaultPrice } catch (e: Exception) { error = readable(e) } }
    val priceValid = price.toBigDecimalOrNull()?.let { it.signum() > 0 && it.scale() <= 2 } == true
    Screen(if (id == null) "Add Product" else "Edit Product", { nav.popBackStack() }) {
        OutlinedTextField(sku, { if (id == null) sku = it.uppercase() }, label = { Text("SKU") }, enabled = id == null, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(name, { name = it }, label = { Text("Name") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(description, { description = it }, label = { Text("Description") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(unit, { unit = it }, label = { Text("Unit of measure") }, modifier = Modifier.fillMaxWidth())
        if (id == null) OutlinedTextField(quantity, { quantity = it }, label = { Text("Initial quantity") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(price, { price = it }, label = { Text("Default price (₹)") }, modifier = Modifier.fillMaxWidth())
        ErrorNotice(error)
        Button(enabled = !busy && (id != null || Regex("[A-Z0-9_-]{3,50}").matches(sku)) && name.isNotBlank() && unit.isNotBlank() && priceValid && (id != null || quantity.toIntOrNull()?.let { it >= 0 } == true), onClick = { scope.launch { busy = true; try { if (id == null) api.createProduct(ProductInput(sku, name.trim(), description.ifBlank { null }, unit.trim(), quantity.toInt(), price)) else api.updateProduct(id, ProductUpdate(name.trim(), description.ifBlank { null }, unit.trim(), price)); nav.popBackStack() } catch (e: Exception) { error = readable(e) }; busy = false } }) { Text("Save") }
    }
}
