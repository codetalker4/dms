package com.distribution.mobile

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.distribution.mobile.core.*
import kotlinx.coroutines.launch
import retrofit2.HttpException

@Composable fun UsersScreen(api: Api, nav: NavHostController) {
    val scope = rememberCoroutineScope(); var users by remember { mutableStateOf<List<User>?>(null) }; var error by remember { mutableStateOf<String?>(null) }; var reload by remember { mutableIntStateOf(0) }; var pending by remember { mutableStateOf<User?>(null) }
    LaunchedEffect(reload) { try { users = api.users().items; error = null } catch (e: Exception) { error = readable(e) } }
    Screen("Users", { nav.popBackStack() }) {
        Button(onClick = { nav.navigate("user/new") }) { Text("Add user") }
        ErrorNotice(error) { reload++ }; if (users == null && error == null) CircularProgressIndicator(); if (users?.isEmpty() == true) Text("No users")
        users?.let { list -> LazyColumn { items(list) { user -> ListItem(headlineContent = { Text(user.fullName) }, supportingContent = { Text("${user.userName} · ${user.roles.joinToString().ifBlank { "No role" }} · ${if (user.isActive) "Active" else "Inactive"}") }, trailingContent = { TextButton(onClick = { pending = user }) { Text(if (user.isActive) "Deactivate" else "Activate") } }) } } }
    }
    pending?.let { user -> AlertDialog(onDismissRequest = { pending = null }, title = { Text("Change user status?") }, confirmButton = { TextButton(onClick = { scope.launch { try { val response = api.userStatus(user.id, StatusInput(!user.isActive)); if (!response.isSuccessful) throw HttpException(response); reload++ } catch (e: Exception) { error = readable(e) }; pending = null } }) { Text("Confirm") } }, dismissButton = { TextButton(onClick = { pending = null }) { Text("Cancel") } }) }
}

@Composable fun UserForm(api: Api, nav: NavHostController) {
    val scope = rememberCoroutineScope(); var name by rememberSaveable { mutableStateOf("") }; var username by rememberSaveable { mutableStateOf("") }; var phone by rememberSaveable { mutableStateOf("") }; var password by rememberSaveable { mutableStateOf("") }; var role by rememberSaveable { mutableStateOf("DeliveryExecutive") }; var error by remember { mutableStateOf<String?>(null) }; var busy by remember { mutableStateOf(false) }
    Screen("Add user", { nav.popBackStack() }) {
        Text("Role")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = role == "DeliveryExecutive", onClick = { role = "DeliveryExecutive" }, label = { Text("Delivery Executive") })
            FilterChip(selected = role == "Manager", onClick = { role = "Manager" }, label = { Text("Manager") })
        }
        OutlinedTextField(name, { name = it }, label = { Text("Full name") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(username, { username = it }, label = { Text("Username") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(phone, { phone = it }, label = { Text("Phone number") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(password, { password = it }, label = { Text("Temporary password") }, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
        ErrorNotice(error)
        Button(enabled = !busy && name.isNotBlank() && username.isNotBlank() && phone.isNotBlank() && password.length >= 8, onClick = { scope.launch { busy = true; try { api.createUser(CreateUser(name.trim(), username.trim(), phone.trim(), password, role)); nav.popBackStack() } catch (e: Exception) { error = readable(e) }; busy = false } }) { Text("Create user") }
    }
}
