package com.distribution.mobile

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Store
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.distribution.mobile.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream

enum class PhotoKind(val path: String) { Store("stores"), Product("products"), User("users"), Profile("me") }
val LocalPhotoCacheKey = compositionLocalOf<String?> { null }

data class PhotoEdit(val bitmap: Bitmap? = null, val remove: Boolean = false) {
    val changed get() = bitmap != null || remove
}

@Composable fun EntityPhoto(id: String?, kind: PhotoKind, size: Dp = 48.dp) {
    val context = LocalContext.current
    val cache = LocalPhotoCacheKey.current
    var loaded by remember(id, cache) { mutableStateOf(false) }
    val icon = when (kind) {
        PhotoKind.Store -> Icons.Default.Store
        PhotoKind.Product -> Icons.Default.Inventory2
        else -> Icons.Default.Person
    }
    Box(Modifier.size(size).clip(if (kind == PhotoKind.User || kind == PhotoKind.Profile) CircleShape else RoundedCornerShape(8.dp))
        .background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        if (!loaded) Icon(icon, null, Modifier.size(size / 2), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        if (id != null && cache != null) AsyncImage(
            model = remember(id, cache) { ImageRequest.Builder(context)
                .data(BuildConfig.API_BASE_URL + "api/v1/images/$id")
                .memoryCacheKey("$cache:$id").diskCacheKey("$cache:$id").build() },
            contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop,
            onSuccess = { loaded = true }, onError = { loaded = false }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun ImagePickerField(id: String?, kind: PhotoKind, edit: PhotoEdit, onChange: (PhotoEdit) -> Unit,
    enabled: Boolean = true) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var choices by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<Bitmap?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            try { pending = withContext(Dispatchers.IO) { decodeSquare(context, uri) }; error = null }
            catch (_: Exception) { error = "Couldn’t open the selected photo." }
        }
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { bitmap ->
        if (bitmap != null) { pending = square(bitmap); error = null }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (edit.bitmap != null) Image(edit.bitmap.asImageBitmap(), "Selected photo", Modifier.size(72.dp).clip(RoundedCornerShape(8.dp)))
        else EntityPhoto(id.takeUnless { edit.remove }, kind, 72.dp)
        OutlinedButton(enabled = enabled, onClick = { choices = true }) { Text("Edit photo") }
    }
    ErrorNotice(error)
    if (choices) ModalBottomSheet(onDismissRequest = { choices = false }) {
        TextButton(onClick = {
            choices = false
            try { camera.launch(null) } catch (_: android.content.ActivityNotFoundException) { error = "Camera is unavailable." }
        }) { Text("Take photo") }
        TextButton(onClick = {
            choices = false
            gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }) { Text("Choose from gallery") }
        if (!edit.remove && (edit.bitmap != null || id != null)) TextButton(onClick = {
            choices = false
            onChange(PhotoEdit(remove = id != null))
        }) { Text("Remove photo") }
    }
    pending?.let { preview ->
        AlertDialog(onDismissRequest = { pending = null }, title = { Text("Photo preview") },
            text = { Image(preview.asImageBitmap(), "Cropped photo", Modifier.size(128.dp)) },
            confirmButton = { TextButton(onClick = { onChange(PhotoEdit(preview)); pending = null }) { Text("Use photo") } },
            dismissButton = { TextButton(onClick = { pending = null; choices = true }) { Text("Retake") } })
    }
}

@Suppress("DEPRECATION")
suspend fun PhotoEdit.save(api: Api, kind: PhotoKind, id: String? = null): String? {
    val path = if (kind == PhotoKind.Profile) "api/v1/me/image" else "api/v1/${kind.path}/$id/image"
    val photo = bitmap
    if (photo == null) {
        if (remove) api.deleteImage(path).requireSuccess()
        return null
    }
    val bytes = withContext(Dispatchers.IO) {
        ByteArrayOutputStream().use { stream ->
            photo.compress(if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP, 70, stream)
            stream.toByteArray()
        }
    }
    return api.uploadImage(path, MultipartBody.Part.createFormData("file", "image.webp",
        bytes.toRequestBody("image/webp".toMediaType()))).imageId
}

@Composable fun PhotoEditor(api: Api, nav: NavHostController, kind: PhotoKind, id: String?, current: String?) {
    val scope = rememberCoroutineScope()
    var edit by remember { mutableStateOf(PhotoEdit()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    Screen("Edit photo", { if (!busy) nav.popBackStack() }) {
        ImagePickerField(current, kind, edit, { edit = it }, !busy)
        ErrorNotice(error)
        Button(enabled = !busy && edit.changed, onClick = {
            busy = true
            scope.launch {
                try {
                    val image = edit.save(api, kind, id)
                    nav.previousBackStackEntry?.savedStateHandle?.set("photo-result", image.orEmpty())
                    nav.popBackStack()
                } catch (failure: Exception) { error = readable(failure) }
                finally { busy = false }
            }
        }) { Text(if (busy) "Saving…" else "Save photo") }
    }
}

private fun square(bitmap: Bitmap): Bitmap {
    val size = minOf(bitmap.width, bitmap.height)
    val crop = Bitmap.createBitmap(bitmap, (bitmap.width - size) / 2, (bitmap.height - size) / 2, size, size)
    return Bitmap.createScaledBitmap(crop, 256, 256, true)
}

private fun decodeSquare(context: Context, uri: Uri): Bitmap {
    val resolver = context.contentResolver
    if (Build.VERSION.SDK_INT >= 28) {
        return square(ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSampleSize((minOf(info.size.width, info.size.height) / 256)
                .coerceAtLeast((maxOf(info.size.width, info.size.height) / 1024).coerceAtLeast(1)))
        })
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, bounds) }
    val options = BitmapFactory.Options().apply { inSampleSize = (maxOf(bounds.outWidth, bounds.outHeight) / 512).coerceAtLeast(1) }
    val bitmap = resolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, options) }
        ?: throw IllegalArgumentException("Invalid photo")
    val orientation = resolver.openInputStream(uri)?.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) } ?: 1
    val matrix = android.graphics.Matrix().apply {
        when (orientation) {
            2 -> setScale(-1f, 1f)
            3 -> setRotate(180f)
            4 -> setScale(1f, -1f)
            5 -> { setScale(1f, -1f); postRotate(90f) }
            6 -> setRotate(90f)
            7 -> { setScale(-1f, 1f); postRotate(90f) }
            8 -> setRotate(-90f)
        }
    }
    return square(Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true))
}
