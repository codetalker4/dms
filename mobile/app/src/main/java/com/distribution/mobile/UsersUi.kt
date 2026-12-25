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

@Composable fun UsersScreen(api: Api, nav: NavHostController, viewer: User) {
    val scope = rememberCoroutineScope(); var users by remember { mutableStateOf<List<User>?>(null) }; var error by remember { mutableStateOf<String?>(null) }; var reload by remember { mutableIntStateOf(0) }; var pending by remember { mutableStateOf<User?>(null) }
    var busy by remember { mutableStateOf(false) }
    var unconfirmed by remember { mutableStateOf(false) }
    LaunchedEffect(reload) { try { users = api.users().items; error = null; unconfirmed = false } catch (e: Exception) { error = readable(e, Operation.USERS) } }
    Screen("Users", { nav.popBackStack() }) {
        Button(onClick = { nav.navigate("user/new") }) { Text("Add user") }
        ErrorNotice(error) { reload++ }; if (users == null && error == null) CircularProgressIndicator(); if (users?.isEmpty() == true) Text("No users")
        users?.let { list -> LazyColumn { items(list) { user -> ListItem(leadingContent = { EntityPhoto(user.imageId, PhotoKind.User) }, headlineContent = { Text(user.fullName) }, supportingContent = { Text("${user.userName} · ${user.roles.joinToString().ifBlank { "No role" }} · ${if (user.isActive) "Active" else "Inactive"}") }, trailingContent = { Column {
            if (viewer.can("users.image.update")) TextButton(onClick = { nav.navigate("photo/user/${user.id}/${user.imageId ?: "none"}") }) { Text("Edit photo") }
            TextButton(enabled = !busy && !unconfirmed, onClick = { pending = user }) { Text(if (user.isActive) "Deactivate" else "Activate") } } }) } } }
    }
    pending?.let { user -> AlertDialog(onDismissRequest = { if (!busy) pending = null },
        title = { Text("Change user status?") }, confirmButton = {
            TextButton(enabled = !busy, onClick = { scope.launch {
                busy = true
                try { api.userStatus(user.id, StatusInput(!user.isActive)).requireSuccess(); reload++ }
                catch (failure: Exception) {
                    val mapped = Diagnostics.failure(failure, Operation.USERS)
                    unconfirmed = mapped.code == "write_unconfirmed"
                    error = Diagnostics.message(mapped)
                } finally { busy = false; pending = null }
            } }) { Text("Confirm") }
        }, dismissButton = { TextButton(enabled = !busy, onClick = { pending = null }) { Text("Cancel") } }) }
}

@Composable fun UserForm(api: Api, nav: NavHostController, viewer: User) {
    var photo by remember { mutableStateOf(PhotoEdit()) }
    var createdId by rememberSaveable { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope(); var name by rememberSaveable { mutableStateOf("") }; var username by rememberSaveable { mutableStateOf("") }; var phone by rememberSaveable { mutableStateOf("") }; var password by remember { mutableStateOf("") }; var role by rememberSaveable { mutableStateOf("DeliveryExecutive") }; var error by remember { mutableStateOf<String?>(null) }; var busy by remember { mutableStateOf(false) }
    var fields by remember { mutableStateOf<Map<String, List<String>>>(emptyMap()) }
    var unconfirmed by remember { mutableStateOf(false) }
    Screen("Add user", { nav.popBackStack() }) {
        if (viewer.can("users.image.update")) ImagePickerField(null, PhotoKind.User, photo, { photo = it }, !busy)
        Text("Role")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = role == "DeliveryExecutive", onClick = { role = "DeliveryExecutive" }, label = { Text("Delivery Executive") })
            FilterChip(selected = role == "Manager", onClick = { role = "Manager" }, label = { Text("Manager") })
        }
        ErrorNotice(fields["role"]?.firstOrNull())
        ValidatedField(name, { name = it; fields -= "fullName" }, "Full name", fields["fullName"]?.firstOrNull())
        ValidatedField(username, { username = it; fields -= "userName" }, "Username", fields["userName"]?.firstOrNull())
        ValidatedField(phone, { phone = it; fields -= "phoneNumber" }, "Phone number", fields["phoneNumber"]?.firstOrNull())
        ValidatedField(password, { password = it; fields -= "password" }, "Temporary password", fields["password"]?.firstOrNull(), secret = true)
        ErrorNotice(error)
        if (unconfirmed) TextButton(onClick = { nav.popBackStack() }) { Text("Back to check users") }
        Button(enabled = !busy && !unconfirmed && (createdId != null || name.isNotBlank() && username.isNotBlank() && phone.isNotBlank() && password.length >= 8), onClick = { scope.launch {
            busy = true
            try {
                if (createdId == null) createdId = api.createUser(CreateUser(name.trim(), username.trim(), phone.trim(), password, role)).id
                if (photo.changed) photo.save(api, PhotoKind.User, createdId)
                nav.popBackStack()
            }
            catch (failure: Exception) {
                val mapped = Diagnostics.failure(failure, Operation.USERS)
                fields = mapped.problem?.errors.orEmpty()
                unconfirmed = mapped.code == "write_unconfirmed"
                if (createdId != null) { unconfirmed = false; error = "User saved. Couldn’t upload the photo." }
                else error = Diagnostics.message(mapped)
            } finally { busy = false }
        } }) { Text(if (createdId == null) "Create user" else "Retry photo") }
    }
}
