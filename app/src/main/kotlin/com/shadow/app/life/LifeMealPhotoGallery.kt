package com.shadow.app.life

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.CancellationException

@Composable internal fun MealListPhoto(photo: MealSource, preview: suspend (String, Int) -> Bitmap) {
    val id = requireNotNull(photo.imageId)
    key(id) {
        var opened by rememberSaveable { mutableStateOf(false) }
        var retry by remember { mutableIntStateOf(0) }
        val result = key(retry) { mealPhoto(id, 320, preview) }
        val image = result?.getOrNull()
        Box(Modifier.size(76.dp).clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(enabled = result != null, role = Role.Button, onClickLabel = if (image != null) "放大图片" else "重试") {
                if (image != null) opened = true else retry++
            }, contentAlignment = Alignment.Center) {
            when {
                image != null -> Image(image.asImageBitmap(), "查看${photo.label}", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                result == null -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                else -> Icon(Icons.Outlined.Refresh, "图片未能加载", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (opened) MealPhotoPreviewDialog(photo, preview, close = { opened = false }, thumbnail = image)
    }
}

@Composable internal fun MealPhotoGallery(photos: List<MealSource>, preview: suspend (String, Int) -> Bitmap) {
    val images = remember(photos) { photos.filter { it.imageId != null }.distinctBy { it.imageId } }
    if (images.isEmpty()) return

    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("关联图片 · ${images.size} 张", style = MaterialTheme.typography.titleMedium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(images, key = { requireNotNull(it.imageId) }) { photo ->
                val id = requireNotNull(photo.imageId)
                val result = mealPhoto(id, 512, preview)
                val shape = MaterialTheme.shapes.medium
                Column(Modifier.width(164.dp).clip(shape).background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .clickable(role = Role.Button, onClickLabel = "放大图片") { selected = id }) {
                    Box(Modifier.fillMaxWidth().aspectRatio(1.25f).background(MaterialTheme.colorScheme.surfaceContainerHigh),
                        contentAlignment = Alignment.Center) {
                        val image = result?.getOrNull()
                        when {
                            image != null -> Image(image.asImageBitmap(), "${photo.label}缩略图", Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop)
                            result == null -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            else -> Text("图片未能加载", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Text(photo.label, Modifier.padding(horizontal = 10.dp, vertical = 8.dp), maxLines = 2,
                        overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }

    images.firstOrNull { it.imageId == selected }?.let { photo ->
        MealPhotoPreviewDialog(photo, preview, close = { selected = null })
    }
}

@Composable private fun MealPhotoPreviewDialog(photo: MealSource, preview: suspend (String, Int) -> Bitmap,
    close: () -> Unit, thumbnail: Bitmap? = null) {
    key(photo.imageId) {
        var retry by remember { mutableIntStateOf(0) }
        val result = key(retry) { mealPhoto(requireNotNull(photo.imageId), 2048, preview) }
        AlertDialog(onDismissRequest = close, confirmButton = { TextButton(onClick = close) { Text("关闭") } },
            title = { Text("图片预览") }, properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val image = result?.getOrNull() ?: thumbnail
                    if (image != null) Image(image.asImageBitmap(), "${photo.label}预览", Modifier.fillMaxWidth().heightIn(max = 420.dp))
                    if (result == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (result?.isFailure == true) {
                        Text("暂时无法读取这张图片。")
                        TextButton(onClick = { retry++ }) { Text("重试") }
                    }
                }
            })
    }
}

@Composable private fun mealPhoto(id: String, maxEdge: Int, preview: suspend (String, Int) -> Bitmap): Result<Bitmap>? {
    var result by remember(id, maxEdge) { mutableStateOf<Result<Bitmap>?>(null) }
    LaunchedEffect(id, maxEdge) {
        result = try { Result.success(preview(id, maxEdge)) }
        catch (cancel: CancellationException) { throw cancel }
        catch (error: Exception) { Result.failure(error) }
    }
    return result
}
