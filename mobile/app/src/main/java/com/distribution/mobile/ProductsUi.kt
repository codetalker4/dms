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
    var search by rememberSaveable { mutableStateOf("") }; var page by rememberSaveable { mutableIntStateOf(1) }; var data by remember(search, page) { mutableStateOf<Page<Product>?>(null) }; var error by remember(search, page) { mutableStateOf<String?>(null) }; var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(search, page, reload) { try { data = api.products(search.takeIf { it.isNotBlank() }, page = page); error = null } catch (e: Exception) { error = readable(e, Operation.PRODUCTS) } }
    Screen("Products", { nav.popBackStack() }) {
        OutlinedTextField(search, { search = it; page = 1 }, label = { Text("Search SKU or name") }, modifier = Modifier.fillMaxWidth())
        if (user.can("products.create")) Button(onClick = { nav.navigate("product/new") }) { Text("Add product") }
        ErrorNotice(error) { reload++ }; if (data == null && error == null) CircularProgressIndicator()
        if (data?.items?.isEmpty() == true) Text("No products found")
        data?.let { result -> LazyColumn(Modifier.weight(1f)) { items(result.items) { p -> ListItem(leadingContent = { EntityPhoto(p.imageId, PhotoKind.Product) }, headlineContent = { Text("${p.sku} · ${p.name}") }, supportingContent = { Text("${p.quantityOnHand} ${p.unitOfMeasure} · ₹${p.defaultPrice}") }, modifier = Modifier.clickable { nav.navigate("product/${p.id}") }) } }; Row { if (page > 1) TextButton(onClick = { page-- }) { Text("Previous") }; if (page * result.pageSize < result.totalCount) TextButton(onClick = { page++ }) { Text("Next") } } }
    }
}

@Composable fun ProductDetail(api: Api, user: User, nav: NavHostController, id: String) {
    val scope = rememberCoroutineScope(); var product by remember { mutableStateOf<Product?>(null) }; var error by remember { mutableStateOf<String?>(null) }; var reload by remember { mutableIntStateOf(0) }; var adjust by remember { mutableStateOf(false) }; var confirm by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var unconfirmed by remember { mutableStateOf(false) }
    var stockError by remember { mutableStateOf<AppFailure?>(null) }
    LaunchedEffect(id, reload) { try { product = api.product(id); error = null; unconfirmed = false } catch (e: Exception) { error = readable(e, Operation.PRODUCTS) } }
    Screen("Product", { nav.popBackStack() }) {
        ErrorNotice(error) { reload++ }; if (product == null && error == null) CircularProgressIndicator()
        product?.let { p -> EntityPhoto(p.imageId, PhotoKind.Product, 96.dp); Text(p.sku, style = MaterialTheme.typography.titleLarge); Text(p.name); Text("Stock: ${p.quantityOnHand} ${p.unitOfMeasure}"); Text("Default price: ₹${p.defaultPrice}"); p.description?.let { Text(it) }
            if (user.can("products.update")) { Button(onClick = { nav.navigate("product/$id/edit") }) { Text("Edit product") }; OutlinedButton(enabled = !busy && !unconfirmed, onClick = { stockError = null; adjust = true }) { Text("Adjust stock") }; TextButton(enabled = !busy && !unconfirmed, onClick = { confirm = true }) { Text(if (p.isActive) "Deactivate" else "Activate") } }
        }
    }
    if (adjust) StockDialog(busy, stockError, onDismiss = { adjust = false }, onSave = { delta, reason -> scope.launch {
        busy = true
        try { api.adjustStock(id, StockAdjustment(delta, reason)); reload++; adjust = false }
        catch (failure: Exception) {
            val mapped = Diagnostics.failure(failure, Operation.STOCK)
            unconfirmed = mapped.code == "write_unconfirmed" || mapped.code == "conflict"
            if (unconfirmed) { adjust = false; error = Diagnostics.message(mapped) } else stockError = mapped
        } finally { busy = false }
    } })
    if (confirm && product != null) AlertDialog(onDismissRequest = { if (!busy) confirm = false },
        title = { Text("Change product status?") }, confirmButton = {
            TextButton(enabled = !busy, onClick = { scope.launch {
                busy = true
                try { api.productStatus(id, StatusInput(!product!!.isActive)).requireSuccess(); reload++ }
                catch (failure: Exception) {
                    val mapped = Diagnostics.failure(failure, Operation.PRODUCTS)
                    unconfirmed = mapped.code == "write_unconfirmed"
                    error = Diagnostics.message(mapped)
                } finally { busy = false; confirm = false }
            } }) { Text("Confirm") }
        }, dismissButton = { TextButton(enabled = !busy, onClick = { confirm = false }) { Text("Cancel") } })
}

@Composable private fun StockDialog(busy: Boolean, failure: AppFailure?, onDismiss: () -> Unit, onSave: (Int, String) -> Unit) {
    var delta by rememberSaveable { mutableStateOf("") }; var reason by rememberSaveable { mutableStateOf("") }
    val fields = failure?.problem?.errors.orEmpty()
    AlertDialog(onDismissRequest = { if (!busy) onDismiss() }, title = { Text("Adjust stock") },
        text = { Column {
            ValidatedField(delta, { delta = it }, "Change (+ or −)", fields["delta"]?.firstOrNull())
            ValidatedField(reason, { reason = it }, "Reason", fields["reason"]?.firstOrNull())
            ErrorNotice(failure?.let(Diagnostics::message))
        } }, confirmButton = {
            TextButton(enabled = !busy && delta.toIntOrNull() != null && reason.isNotBlank(),
                onClick = { onSave(delta.toInt(), reason.trim()) }) { Text("Save") }
        }, dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancel") } })
}

@Composable fun ProductForm(api: Api, nav: NavHostController, id: String?, canEditPhoto: Boolean = false) {
    var photo by remember { mutableStateOf(PhotoEdit()) }
    var imageId by rememberSaveable { mutableStateOf<String?>(null) }
    var savedId by rememberSaveable { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope(); var sku by rememberSaveable { mutableStateOf("") }; var name by rememberSaveable { mutableStateOf("") }; var description by rememberSaveable { mutableStateOf("") }; var unit by rememberSaveable { mutableStateOf("pcs") }; var quantity by rememberSaveable { mutableStateOf("0") }; var price by rememberSaveable { mutableStateOf("") }; var busy by remember { mutableStateOf(false) }; var error by remember { mutableStateOf<String?>(null) }
    var loaded by remember(id) { mutableStateOf(id == null) }
    var reload by remember { mutableIntStateOf(0) }
    var unconfirmed by remember { mutableStateOf(false) }
    var fields by remember { mutableStateOf<Map<String, List<String>>>(emptyMap()) }
    LaunchedEffect(id, reload) { if (id != null) try { val p = api.product(id); imageId = p.imageId; sku = p.sku; name = p.name; description = p.description.orEmpty(); unit = p.unitOfMeasure; quantity = p.quantityOnHand.toString(); price = p.defaultPrice; loaded = true; error = null } catch (e: Exception) { error = readable(e, Operation.PRODUCTS) } }
    val priceValid = price.toBigDecimalOrNull()?.let { it.signum() > 0 && it.scale() <= 2 } == true
    Screen(if (id == null) "Add Product" else "Edit Product", { nav.popBackStack() }) {
        if (!loaded) {
            ErrorNotice(error) { reload++ }
            if (error == null) CircularProgressIndicator()
            return@Screen
        }
        if (canEditPhoto) ImagePickerField(imageId, PhotoKind.Product, photo, { photo = it }, !busy)
        ValidatedField(sku, { sku = it.uppercase(); fields -= "sku" }, "SKU", fields["sku"]?.firstOrNull(), enabled = id == null)
        ValidatedField(name, { name = it; fields -= "name" }, "Name", fields["name"]?.firstOrNull())
        ValidatedField(description, { description = it; fields -= "description" }, "Description", fields["description"]?.firstOrNull())
        ValidatedField(unit, { unit = it; fields -= "unitOfMeasure" }, "Unit of measure", fields["unitOfMeasure"]?.firstOrNull())
        if (id == null) ValidatedField(quantity, { quantity = it; fields -= "quantity" }, "Initial quantity", fields["quantity"]?.firstOrNull())
        val priceKey = if (id == null) "price" else "defaultPrice"
        ValidatedField(price, { price = it; fields -= priceKey }, "Default price (₹)", fields[priceKey]?.firstOrNull())
        ErrorNotice(error)
        if (unconfirmed) TextButton(onClick = { nav.popBackStack() }) { Text("Back to check products") }
        Button(enabled = !busy && !unconfirmed && (savedId != null || (id != null || Regex("[A-Z0-9_-]{3,50}").matches(sku)) && name.isNotBlank() && unit.isNotBlank() && priceValid && (id != null || quantity.toIntOrNull()?.let { it >= 0 } == true)), onClick = {
            scope.launch {
                busy = true
                try {
                    if (savedId == null) {
                        savedId = if (id == null) api.createProduct(ProductInput(sku, name.trim(), description.ifBlank { null }, unit.trim(), quantity.toInt(), price)).id
                        else api.updateProduct(id, ProductUpdate(name.trim(), description.ifBlank { null }, unit.trim(), price)).id
                    }
                    if (photo.changed) photo.save(api, PhotoKind.Product, savedId)
                    nav.popBackStack()
                } catch (failure: Exception) {
                    val mapped = Diagnostics.failure(failure, Operation.PRODUCTS)
                    fields = mapped.problem?.errors.orEmpty()
                    unconfirmed = mapped.code == "write_unconfirmed"
                    if (savedId != null) { unconfirmed = false; error = "Product saved. Couldn’t update the photo." }
                    else error = Diagnostics.message(mapped)
                } finally { busy = false }
            }
        }) { Text(if (savedId == null) "Save" else "Retry photo") }
    }
}
