package com.distribution.mobile

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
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
import retrofit2.HttpException
import kotlinx.serialization.json.Json
import javax.inject.Inject

@AndroidEntryPoint class MainActivity : ComponentActivity() {
    @Inject lateinit var api: Api
    @Inject lateinit var tokens: TokenStore
    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); setContent { DistributionUi(api, tokens) } }
}

private val scheme = lightColorScheme(primary = androidx.compose.ui.graphics.Color(0xFF265D3E))
private val darkScheme = darkColorScheme(primary = androidx.compose.ui.graphics.Color(0xFF99D4AD))
private val errorJson = Json { ignoreUnknownKeys = true }

@Composable fun DistributionUi(api: Api, tokens: TokenStore) {
    val scope = rememberCoroutineScope()
    var user by remember { mutableStateOf<User?>(null) }
    var starting by remember { mutableStateOf(true) }
    var sessionMessage by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(tokens) { tokens.invalidations.collect { count -> if (count > 0) { user = null; sessionMessage = "Session expired. Sign in again." } } }
    LaunchedEffect(Unit) {
        if (tokens.access() != null) try { user = api.me() } catch (_: Exception) { tokens.clear(); sessionMessage = "Session expired. Sign in again." }
        starting = false
    }
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkScheme else scheme) {
        if (starting) Box(Modifier.fillMaxSize()) { CircularProgressIndicator() }
        else if (user == null) LoginScreen(message = sessionMessage, onLogin = { user = it; sessionMessage = null })
        else {
            val nav = rememberNavController()
            NavHost(nav, startDestination = "home") {
                composable("home") { HomeScreen(user!!, nav) { scope.launch { val refresh = tokens.refresh(); try { if (refresh != null) api.logout(RefreshRequest(refresh)) } catch (_: Exception) {}; tokens.clear(); user = null } } }
                composable("stores") { StoresScreen(api, user!!, nav) }
                composable("dispatch-point") { DispatchPointEditor(api, nav) }
                composable("full-map") { FullMap(nav) }
                composable("store/new") { StoreForm(api, nav, null) }
                composable("store/{id}") { entry -> StoreDetail(api, user!!, nav, entry.arguments?.getString("id") ?: "") }
                composable("store/{id}/edit") { entry -> StoreForm(api, nav, entry.arguments?.getString("id")) }
                composable("products") { ProductsScreen(api, user!!, nav) }
                composable("product/new") { ProductForm(api, nav, null) }
                composable("product/{id}") { entry -> ProductDetail(api, user!!, nav, entry.arguments?.getString("id") ?: "") }
                composable("product/{id}/edit") { entry -> ProductForm(api, nav, entry.arguments?.getString("id")) }
                composable("reports") { ReportsScreen(api, nav) }
                composable("report/{id}") { entry -> ReportDetail(api, entry.arguments?.getString("id") ?: "", nav) }
                composable("allocations") { AllocationList(api, false, nav) }
                composable("my-allocations") { AllocationList(api, true, nav) }
                composable("allocation/new") { AllocationWizard(api, nav) }
                composable("allocation/{id}/edit") { entry -> AllocationWizard(api, nav, entry.arguments?.getString("id")) }
                composable("allocation/{id}") { entry -> AllocationDetail(api, user!!, nav, entry.arguments?.getString("id") ?: "") }
                composable("users") { UsersScreen(api, nav) }
                composable("user/new") { UserForm(api, nav) }
            }
        }
    }
}

@Composable private fun LoginScreen(message: String?, onLogin: (User) -> Unit, vm: LoginViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(state.user) { state.user?.let { onLogin(it); vm.consumed() } }
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center) {
        Text("Distribution", style = MaterialTheme.typography.headlineLarge)
        Spacer(Modifier.height(24.dp))
        OutlinedTextField(state.name, vm::setName, label = { Text("Username") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        OutlinedTextField(state.password, vm::setPassword, label = { Text("Password") }, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth(), singleLine = true)
        (state.error ?: message)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button(enabled = !state.busy && state.name.isNotBlank() && state.password.isNotBlank(), onClick = vm::login, modifier = Modifier.fillMaxWidth()) { Text(if (state.busy) "Signing in…" else "Sign in") }
    }
}

@Composable private fun HomeScreen(user: User, nav: NavHostController, logout: () -> Unit) {
    val destinations = listOf("stores.read" to ("Stores" to "stores"), "products.read" to ("Products" to "products"), "reports.read" to ("Reports" to "reports"), "allocations.read" to ("Allocations" to "allocations"), "allocations.read_own" to ("My Deliveries" to "my-allocations"), "users.read" to ("Users" to "users"))
    Screen("Home") {
        Text("Hello, ${user.fullName}", style = MaterialTheme.typography.headlineSmall)
        Text(user.roles.joinToString())
        destinations.filter { user.can(it.first) }.forEach { (_, item) -> Button(onClick = { nav.navigate(item.second) }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text(item.first) } }
        if (user.can("allocations.update")) OutlinedButton(onClick = { nav.navigate("dispatch-point") }) { Text("Set Dispatch Point") }
        OutlinedButton(onClick = logout, modifier = Modifier.fillMaxWidth()) { Text("Log out") }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun Screen(title: String, back: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    Scaffold(topBar = { TopAppBar(title = { Text(title) }, navigationIcon = { if (back != null) IconButton(onClick = back) { Icon(Icons.Default.ArrowBack, "Back") } }) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable fun ErrorNotice(error: String?, retry: (() -> Unit)? = null) { if (error != null) Column { Text(error, color = MaterialTheme.colorScheme.error); if (retry != null) TextButton(onClick = retry) { Text("Retry") } } }
fun readable(e: Exception): String = when (e) {
    is HttpException -> when (e.code()) {
        400, 409 -> try {
            errorJson.decodeFromString<Problem>(e.response()?.errorBody()?.string().orEmpty()).title
                ?: "Request failed (${e.code()})"
        } catch (_: Exception) { "Request failed (${e.code()})" }
        401 -> "Sign in required"
        403 -> "You do not have permission"
        else -> "Server error ${e.code()}"
    }
    else -> "Could not connect. Check the server and try again."
}
