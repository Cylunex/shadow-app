package com.shadow.app.life

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import com.shadow.app.shadowCardBorder

@Composable internal fun MealListPhoto(photo: MealSource, preview: suspend (String, Int) -> Bitmap) {
    val id = requireNotNull(photo.imageId)
    key(id) {
        var opened by rememberSaveable { mutableStateOf(false) }
        var retry by remember { mutableIntStateOf(0) }
        val result = key(retry) { mealPhoto(id, 320, preview) }
        val image = result?.getOrNull()
        Box(Modifier.size(76.dp).clip(MaterialTheme.shapes.medium).border(shadowCardBorder(), MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(enabled = result != null, role = Role.Button, onClickLabel = if (image != null) "放大图片" else "重试") {
                if (image != null) opened = true else retry++
            }, contentAlignment = Alignment.Center) {
            when {
                image != null -> Image(image.asImageBitmap(), "查看${photo.label}", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                result == null -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                else -> Icon(Icons.Outlined.Refresh, "图片未能加载", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (opened) MealPhotoPreviewDialog(listOf(photo), id, preview, close = { opened = false }, thumbnail = image)
    }
}

@Composable internal fun MealPhotoGallery(photos: List<MealSource>, showHeading: Boolean = true, preview: suspend (String, Int) -> Bitmap) {
    val images = remember(photos) { photos.filter { it.imageId != null }.distinctBy { it.imageId } }
    if (images.isEmpty()) return

    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val retries = remember { mutableStateMapOf<String, Int>() }
    var thumbnail by remember { mutableStateOf<Bitmap?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (showHeading) Text("关联图片 · ${images.size} 张", style = MaterialTheme.typography.titleMedium)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val gap = 10.dp
            val width = if (images.size == 2) ((maxWidth - gap) / 2).coerceIn(112.dp, 164.dp) else 164.dp
            LazyRow(horizontalArrangement = Arrangement.spacedBy(gap)) {
                items(images, key = { requireNotNull(it.imageId) }) { photo ->
                    val id = requireNotNull(photo.imageId)
                    val result = key(retries[id]) { mealPhoto(id, 512, preview) }
                    val shape = MaterialTheme.shapes.medium
                    val image = result?.getOrNull()
                    Column(Modifier.width(width).clip(shape).border(shadowCardBorder(), shape).background(MaterialTheme.colorScheme.surface)
                        .clickable(enabled = result != null, role = Role.Button,
                            onClickLabel = if (image != null) "放大图片" else "重试") {
                            if (image != null) { thumbnail = image; selected = id }
                            else retries[id] = (retries[id] ?: 0) + 1
                        }) {
                        Box(Modifier.fillMaxWidth().aspectRatio(1.25f).background(MaterialTheme.colorScheme.surfaceContainerHigh),
                            contentAlignment = Alignment.Center) {
                            when {
                                image != null -> Image(image.asImageBitmap(), "${photo.label}缩略图", Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop)
                                result == null -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                                else -> Text("图片未能加载\n点按重试", Modifier.padding(horizontal = 8.dp),
                                    textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        Text(photo.label, Modifier.padding(horizontal = 10.dp, vertical = 8.dp), maxLines = 2,
                            overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }

    images.firstOrNull { it.imageId == selected }?.let { photo ->
        MealPhotoPreviewDialog(images, requireNotNull(photo.imageId), preview, close = { selected = null; thumbnail = null }, thumbnail = thumbnail,
            onRetry = { id -> retries[id] = (retries[id] ?: 0) + 1 })
    }
}

@Composable private fun MealPhotoPreviewDialog(photos: List<MealSource>, initial: String, preview: suspend (String, Int) -> Bitmap,
    close: () -> Unit, thumbnail: Bitmap? = null, onRetry: (String) -> Unit = {}) {
    val pager = rememberPagerState(initialPage = photos.indexOfFirst { it.imageId == initial }.coerceAtLeast(0)) { photos.size }
    val scope = rememberCoroutineScope()
    val current = pager.currentPage.coerceIn(photos.indices)
    var zoomedPage by remember { mutableStateOf<Int?>(null) }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false,
        decorFitsSystemWindows = false, securePolicy = SecureFlagPolicy.SecureOn)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(photos[current].label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    TextButton(onClick = close) { Text("关闭") }
                }
                HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth(), userScrollEnabled = zoomedPage != current,
                    key = { requireNotNull(photos[it].imageId) }) { index ->
                    val photo = photos[index]
                    val id = requireNotNull(photo.imageId)
                    var retry by remember { mutableIntStateOf(0) }
                    val result = key(retry) { mealPhoto(id, 2048, preview) }
                    val image = result?.getOrNull() ?: thumbnail.takeIf { id == initial }
                    Column(Modifier.fillMaxSize()) {
                        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().clipToBounds(), contentAlignment = Alignment.Center) {
                            if (image != null) {
                                var zoom by remember { mutableFloatStateOf(1f) }
                                var pan by remember { mutableStateOf(Offset.Zero) }
                                val density = androidx.compose.ui.platform.LocalDensity.current
                                val maxX = with(density) { maxWidth.toPx() }
                                val maxY = with(density) { maxHeight.toPx() }
                                val gesture = rememberTransformableState { factor, delta, _ ->
                                    zoom = (zoom * factor).coerceIn(1f, 5f)
                                    val boundX = maxX * (zoom - 1f) / 2f
                                    val boundY = maxY * (zoom - 1f) / 2f
                                    pan = Offset((pan.x + delta.x).coerceIn(-boundX, boundX),
                                        (pan.y + delta.y).coerceIn(-boundY, boundY))
                                    zoomedPage = index.takeIf { zoom > 1f }
                                }
                                Image(image.asImageBitmap(), "${photo.label}预览", Modifier.fillMaxSize()
                                    .pointerInput(index) {
                                        detectTapGestures(onDoubleTap = {
                                            zoom = if (zoom > 1f) 1f else 2.5f
                                            pan = Offset.Zero
                                            zoomedPage = index.takeIf { zoom > 1f }
                                        })
                                    }.transformable(gesture, canPan = { zoom > 1f }).graphicsLayer {
                                        scaleX = zoom; scaleY = zoom; translationX = pan.x; translationY = pan.y
                                    }, contentScale = ContentScale.Fit)
                            } else if (result == null) CircularProgressIndicator()
                        }
                        if (result?.isFailure == true) Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("暂时无法读取这张图片。", Modifier.weight(1f))
                            TextButton(onClick = { onRetry(id); retry++ }) { Text("重试") }
                        }
                    }
                }
                if (photos.size > 1) Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = { scope.launch { pager.animateScrollToPage(current - 1) } }, enabled = current > 0) { Text("上一张") }
                    Text("${current + 1} / ${photos.size}", style = MaterialTheme.typography.labelMedium)
                    TextButton(onClick = { scope.launch { pager.animateScrollToPage(current + 1) } }, enabled = current < photos.lastIndex) { Text("下一张") }
                }
            }
        }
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
