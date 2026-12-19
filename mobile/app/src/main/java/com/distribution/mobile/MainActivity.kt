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
import androidx.compose.material.icons.filled.ArrowBack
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
            NavHost(nav, startDestination = "home") {
                composable("home") {
                    HomeScreen(user!!, nav, signingOut, signOutError) {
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
                composable("stores") { StoresScreen(api, user!!, nav) }
                composable("dispatch-point") { DispatchPointEditor(api, nav) }
                composable("store/new") { StoreForm(api, nav, null) }
                composable("store/{id}") { entry -> StoreDetail(api, user!!, nav, entry.arguments?.getString("id") ?: "") }
                composable("store/{id}/edit") { entry -> StoreForm(api, nav, entry.arguments?.getString("id")) }
                composable("products") { ProductsScreen(api, user!!, nav) }
                composable("product/new") { ProductForm(api, nav, null) }
                composable("product/{id}") { entry -> ProductDetail(api, user!!, nav, entry.arguments?.getString("id") ?: "") }
                composable("product/{id}/edit") { entry -> ProductForm(api, nav, entry.arguments?.getString("id")) }
                composable("reports") { ReportsScreen(api, nav) }
                composable("report/{id}") { entry -> ReportDetail(api, entry.arguments?.getString("id") ?: "", nav) }
                composable("allocations") { AllocationList(api, user!!, false, nav) }
                composable("my-allocations") { AllocationList(api, user!!, true, nav) }
                composable("allocation/new") { AllocationWizard(api, nav) }
                composable("allocation/{id}/edit") { entry -> AllocationWizard(api, nav, entry.arguments?.getString("id")) }
                composable("allocation/{id}") { entry -> AllocationDetail(api, user!!, nav, entry.arguments?.getString("id") ?: "") }
                composable("users") { UsersScreen(api, nav) }
                composable("user/new") { UserForm(api, nav) }
            }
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

@Composable private fun HomeScreen(user: User, nav: NavHostController, signingOut: Boolean, signOutError: String?, logout: () -> Unit) {
    val destinations = listOf("stores.read" to ("Stores" to "stores"), "products.read" to ("Products" to "products"), "reports.read" to ("Reports" to "reports"), "allocations.read" to ("Allocations" to "allocations"), "allocations.read_own" to ("My Deliveries" to "my-allocations"), "users.read" to ("Users" to "users"))
    Screen("Home") {
        Text("Hello, ${user.fullName}", style = MaterialTheme.typography.headlineSmall)
        Text(user.roles.joinToString())
        destinations.filter { user.can(it.first) }.forEach { (_, item) -> Button(onClick = { nav.navigate(item.second) }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text(item.first) } }
        if (user.can("allocations.update")) OutlinedButton(onClick = { nav.navigate("dispatch-point") }) { Text("Set Dispatch Point") }
        ErrorNotice(signOutError)
        OutlinedButton(onClick = logout, enabled = !signingOut, modifier = Modifier.fillMaxWidth()) { Text(if (signingOut) "Signing out…" else "Log out") }
        DiagnosticsActions()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun Screen(title: String, back: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    Scaffold(topBar = { TopAppBar(title = { Text(title) }, actions = actions, navigationIcon = { if (back != null) IconButton(onClick = back) { Icon(Icons.Default.ArrowBack, "Back") } }) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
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
