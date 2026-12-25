package com.distribution.mobile

import android.os.Bundle
import android.content.Intent
import android.content.ActivityNotFoundException
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.distribution.mobile.core.*
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect
import javax.inject.Inject

@AndroidEntryPoint class MainActivity : ComponentActivity() {
    @Inject lateinit var api: Api
    @Inject lateinit var tokens: TokenStore
    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); setContent { DistributionUi(api, tokens) } }
}

private val scheme = lightColorScheme(primary = androidx.compose.ui.graphics.Color(0xFF265D3E))
private val darkScheme = darkColorScheme(primary = androidx.compose.ui.graphics.Color(0xFF99D4AD))
@Composable fun DistributionUi(api: Api, tokens: TokenStore) {
    val scope = rememberCoroutineScope()
    var user by remember { mutableStateOf<User?>(null) }
    var starting by remember { mutableStateOf(true) }
    var sessionMessage by remember { mutableStateOf<String?>(null) }
    var restoreAttempt by remember { mutableIntStateOf(0) }
    var canRetrySession by remember { mutableStateOf(false) }
    var signingOut by remember { mutableStateOf(false) }
    var signOutError by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(tokens) { tokens.invalidations.collect { count -> if (count > 0) { user = null; sessionMessage = "Session expired. Please sign in again." } } }
    LaunchedEffect(restoreAttempt) {
        starting = true
        canRetrySession = false
        try {
            if (tokens.access() != null) user = api.me()
        } catch (error: Exception) {
            val failure = Diagnostics.failure(error, Operation.SESSION)
            if (failure.status == 401) {
                try { tokens.clear() } catch (storage: Exception) {
                    sessionMessage = readable(storage, Operation.SESSION)
                    return@LaunchedEffect
                }
            } else canRetrySession = true
            sessionMessage = Diagnostics.message(failure)
        } finally {
            starting = false
        }
    }
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkScheme else scheme) {
        if (starting) Box(Modifier.fillMaxSize()) { CircularProgressIndicator() }
        else if (user == null) LoginScreen(
            message = sessionMessage,
            retrySession = if (canRetrySession) ({ restoreAttempt++ }) else null,
            onLogin = { user = it; sessionMessage = null; canRetrySession = false }
        )
        else {
            val nav = rememberNavController()
            SignedInNavigation(api, user!!, nav, signingOut, signOutError) {
                if (!signingOut) scope.launch {
                    signingOut = true
                    signOutError = null
                    try {
                        var remoteFailure: String? = null
                        try {
                            tokens.refresh()?.let { api.logout(RefreshRequest(it)).requireSuccess() }
                        } catch (error: Exception) {
                            remoteFailure = readable(error, Operation.SIGN_OUT)
                        }
                        tokens.clear()
                        user = null
                        sessionMessage = remoteFailure?.let {
                            "Signed out on this phone. The server couldn’t confirm sign-out.\n$it"
                        }
                    } catch (error: Exception) {
                        signOutError = readable(error, Operation.SIGN_OUT)
                    } finally {
                        signingOut = false
                    }
                }
            }
        }
    }
}

@Composable fun SignedInNavigation(api: Api, user: User, nav: NavHostController, signingOut: Boolean,
    signOutError: String?, logout: () -> Unit) {
    val photoSession = rememberSaveable(user.id) { java.util.UUID.randomUUID().toString() }
    var profileImage by rememberSaveable(user.id, user.imageId) { mutableStateOf(user.imageId) }
    CompositionLocalProvider(LocalPhotoCacheKey provides photoSession) {
    NavHost(nav, startDestination = "home") {
        composable("home") { HomeScreen(api, user.copy(imageId = profileImage), nav, signingOut, signOutError, logout) }
        composable("profile") { entry ->
            val changed by entry.savedStateHandle.getStateFlow<String?>("photo-result", null).collectAsStateWithLifecycle()
            LaunchedEffect(changed) { changed?.let { profileImage = it.ifEmpty { null } } }
            Screen("Profile", { nav.popBackStack() }) {
                EntityPhoto(profileImage, PhotoKind.Profile, 96.dp)
                Text(user.fullName, style = MaterialTheme.typography.headlineSmall)
                if (user.can("profile.image.update_own")) OutlinedButton(onClick = {
                    nav.navigate("photo/profile/self/${profileImage ?: "none"}")
                }) { Text("Edit photo") }
                OutlinedButton(onClick = { nav.navigate("support") }) { Text("Support") }
            }
        }
        composable("photo/{kind}/{id}/{image}") { entry ->
            val kind = entry.arguments?.getString("kind")?.let { name -> PhotoKind.entries.find { it.name.equals(name, true) } }
            val id = entry.arguments?.getString("id")
            val current = entry.arguments?.getString("image")?.takeUnless { it == "none" }
            if (kind != null && id != null) PhotoEditor(api, nav, kind, id, current)
        }
        composable("support") { Screen("Support", { nav.popBackStack() }) { DiagnosticsActions() } }
        composable("stores") { StoresScreen(api, user, nav) }
        composable("store-clusters") { StoreClustersScreen(api, nav) }
        composable("store-cluster/new") { StoreClusterForm(api, nav) }
        composable("store-cluster/{id}") { entry ->
            StoreClusterDetail(api, nav, entry.arguments?.getString("id").orEmpty())
        }
        composable("store-cluster/{id}/edit") { entry ->
            StoreClusterForm(api, nav, entry.arguments?.getString("id").orEmpty())
        }
        composable("store-cluster/{id}/members/{action}") { entry ->
            StoreClusterMembers(api, nav, entry.arguments?.getString("id").orEmpty(),
                remove = entry.arguments?.getString("action") == "remove")
        }
        composable("dispatch-point") { DispatchNetworkScreen(api, nav) }
        composable("dispatch-point/{id}") { entry ->
            DispatchNetworkScreen(api, nav, entry.arguments?.getString("id")?.toIntOrNull())
        }
        composable("dispatch-editor/{mode}") { entry ->
            FacilityEditor(api, nav, entry.arguments?.getString("mode").orEmpty())
        }
        composable("dispatch-legacy") { DispatchPointEditor(api, nav) }
        composable("store/new") { StoreForm(api, nav, null, user = user) }
        composable("store/{id}") { entry -> StoreDetail(api, user, nav, entry.arguments?.getString("id") ?: "") }
        composable("store/{id}/edit") { entry -> StoreForm(api, nav, entry.arguments?.getString("id"), user = user) }
        composable("products") { ProductsScreen(api, user, nav) }
        composable("product/new") { ProductForm(api, nav, null, canEditPhoto = user.can("products.image.update")) }
        composable("product/{id}") { entry -> ProductDetail(api, user, nav, entry.arguments?.getString("id") ?: "") }
        composable("product/{id}/edit") { entry -> ProductForm(api, nav, entry.arguments?.getString("id"), canEditPhoto = user.can("products.image.update")) }
        composable("reports") { ReportsScreen(api, nav) }
        composable("report/inventory") { InventoryReports(api, nav) }
        composable("report/products") { InventoryReports(api, nav, choose = true) }
        composable("report/deliveries") { DeliveriesReportScreen(api, nav) }
        composable("report/{id}") { entry -> ReportDetail(api, entry.arguments?.getString("id") ?: "", nav) }
        composable("allocations") { AllocationList(api, user, false, nav) }
        composable("my-allocations") { AllocationList(api, user, true, nav) }
        composable("direct/stores") { DirectStorePicker(api, nav) }
        composable("direct/new/{storeId}") { entry ->
            RecordDirectDelivery(api, user, nav, entry.arguments?.getString("storeId").orEmpty())
        }
        composable("direct/detail/{id}") { entry ->
            DirectDeliveryDetail(api, user, nav, entry.arguments?.getString("id").orEmpty())
        }
        composable("direct/saved/{id}") { entry ->
            DirectDeliveryDetail(api, user, nav, entry.arguments?.getString("id").orEmpty(), saved = true)
        }
        composable("allocation/new") { AllocationWizard(api, nav, manageDispatch = user.can("allocations.update")) }
        composable("allocation/{id}/edit") { entry -> AllocationWizard(api, nav, entry.arguments?.getString("id")) }
        for (own in listOf(false, true)) {
            val detail = allocationDetailRoute("{id}", own)
            composable(detail) { entry ->
                AllocationDetail(api, user, nav, entry.arguments?.getString("id").orEmpty(), own)
            }
            composable("$detail/fulfillment") { entry ->
                FulfillmentScreen(api, user, nav, entry.arguments?.getString("id").orEmpty(), own)
            }
            composable("$detail/fulfillment/{stopId}/delivery") { entry ->
                FulfillmentScreen(api, user, nav, entry.arguments?.getString("id").orEmpty(), own,
                    FulfillmentPage.Delivery, entry.arguments?.getString("stopId"))
            }
        }
        composable("allocation/{id}/fulfillment/receipt") { entry ->
            FulfillmentScreen(api, user, nav, entry.arguments?.getString("id").orEmpty(),
                own = false, page = FulfillmentPage.Receipt)
        }
        composable("my-allocations/{id}/fulfillment/{stopId}/returns") { entry ->
            FulfillmentScreen(api, user, nav, entry.arguments?.getString("id").orEmpty(),
                own = true, page = FulfillmentPage.Returns, stopId = entry.arguments?.getString("stopId"))
        }
        composable("users") { UsersScreen(api, nav, user) }
        composable("user/new") { UserForm(api, nav, user) }
    }
    }
}


@Composable private fun LoginScreen(message: String?, retrySession: (() -> Unit)?, onLogin: (User) -> Unit, vm: LoginViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(state.user) { state.user?.let { onLogin(it); vm.consumed() } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.Center) {
        Text("Distribution", style = MaterialTheme.typography.headlineLarge)
        Spacer(Modifier.height(24.dp))
        OutlinedTextField(state.name, vm::setName, label = { Text("Username") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        OutlinedTextField(state.password, vm::setPassword, label = { Text("Password") }, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth(), singleLine = true)
        ErrorNotice(state.error?.let(Diagnostics::message) ?: message)
        Button(enabled = !state.busy && state.cooldownUntil == 0L && state.name.isNotBlank() && state.password.isNotBlank(), onClick = vm::login, modifier = Modifier.fillMaxWidth()) { Text(if (state.busy) "Signing in…" else "Sign in") }
        if (retrySession != null) TextButton(onClick = retrySession) { Text("Retry saved session") }
        TextButton(onClick = vm::checkConnection, enabled = !state.checking) {
            Text(if (state.checking) "Checking connection…" else "Check connection")
        }
        state.connectionMessage?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
        if (BuildConfig.DEBUG) Text(BuildConfig.API_BASE_URL, style = MaterialTheme.typography.bodySmall)
        DiagnosticsActions()
    }
}

private data class HomeTile(val permission: String, val label: String, val route: String,
    val icon: androidx.compose.ui.graphics.vector.ImageVector)

@Composable private fun HomeScreen(api: Api, user: User, nav: NavHostController, signingOut: Boolean,
    signOutError: String?, logout: () -> Unit) {
    val tiles = listOf(
        HomeTile("stores.read", "Stores", "stores", Icons.Default.Store),
        HomeTile("stores.update", "Store Clusters", "store-clusters", Icons.Default.Place),
        HomeTile("products.read", "Products", "products", Icons.Default.Inventory2),
        HomeTile("reports.read", "Reports", "reports", Icons.Default.Assessment),
        HomeTile("allocations.read", "Allocations", "allocations", Icons.Default.Assignment),
        HomeTile("allocations.read_own", "My Deliveries", "my-allocations", Icons.Default.LocalShipping),
        HomeTile("deliveries.create", "New delivery", "direct/stores", Icons.Default.Add),
        HomeTile("allocations.update", "Factory and Dispatch Points", "dispatch-point", Icons.Default.Warehouse),
        HomeTile("users.read", "Users", "users", Icons.Default.Group)
    ).filter { user.can(it.permission) && (it.route != "direct/stores" || !user.can("allocations.read")) }
    Screen("Home", actions = {
        IconButton(onClick = { nav.navigate("profile") }) { Icon(Icons.Default.AccountCircle, "Profile") }
    }) {
        LazyVerticalGrid(GridCells.Fixed(2), verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
            item(span = { GridItemSpan(maxLineSpan) }) { Column {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    EntityPhoto(user.imageId, PhotoKind.User)
                    Text("Hello, ${user.fullName}", style = MaterialTheme.typography.headlineSmall)
                }
                user.roles.filterNot { it.equals(user.fullName, ignoreCase = true) }.takeIf { it.isNotEmpty() }?.let {
                    Text(it.joinToString(), style = MaterialTheme.typography.labelMedium)
                }
            } }
            items(tiles, key = { it.route }) { tile ->
                OutlinedCard(onClick = { nav.navigate(tile.route) { launchSingleTop = true } },
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp), border = rowBorder(false)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(tile.icon, null)
                        Text(tile.label, style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }) { Column {
                ErrorNotice(signOutError)
                OutlinedButton(onClick = logout, enabled = !signingOut) {
                    Text(if (signingOut) "Signing out…" else "Log out")
                }
            } }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun Screen(title: String, back: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}, backLabel: String = "Back", content: @Composable ColumnScope.() -> Unit) {
    Scaffold(topBar = { TopAppBar(title = { Text(title) }, actions = actions, navigationIcon = { if (back != null) IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, backLabel) } }) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable fun ErrorNotice(error: String?, retry: (() -> Unit)? = null) {
    if (error != null) Column {
        Text(error, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
        if (retry != null) TextButton(onClick = retry) { Text("Retry") }
    }
}

fun readable(error: Exception, operation: Operation = Operation.APPLICATION): String =
    Diagnostics.message(Diagnostics.failure(error, operation))

@Composable fun ValidatedField(
    value: String, onChange: (String) -> Unit, label: String, error: String? = null,
    enabled: Boolean = true, secret: Boolean = false, minLines: Int = 1
) {
    OutlinedTextField(value, onChange, label = { Text(label) }, isError = error != null,
        supportingText = error?.let { message -> { Text(message) } },
        visualTransformation = if (secret) PasswordVisualTransformation()
            else androidx.compose.ui.text.input.VisualTransformation.None,
        enabled = enabled, minLines = minLines, modifier = Modifier.fillMaxWidth())
}

@Composable private fun DiagnosticsActions() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf<String?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    Row {
        TextButton(onClick = {
            scope.launch {
                try {
                    val details = Diagnostics.snapshot()
                    if (details == "[]") message = "There are no saved diagnostics on this phone."
                    else {
                        val intent = Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_TEXT, details)
                        context.startActivity(Intent.createChooser(intent, "Share diagnostics"))
                    }
                } catch (_: ActivityNotFoundException) {
                    message = "This phone has no app that can share diagnostics."
                } catch (error: java.io.IOException) {
                    message = "The app couldn’t read the saved diagnostics."
                }
            }
        }) { Text("Share diagnostics") }
        TextButton(onClick = { confirmClear = true }) { Text("Clear diagnostics") }
    }
    ErrorNotice(message)
    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false },
        title = { Text("Clear diagnostics from this phone?") },
        confirmButton = {
            TextButton(onClick = {
                confirmClear = false
                scope.launch {
                    try { Diagnostics.clear(); message = null }
                    catch (_: java.io.IOException) { message = "The app couldn’t clear the saved diagnostics." }
                }
            }) { Text("Clear") }
        },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } }
    )
}
