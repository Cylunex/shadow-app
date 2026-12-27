package com.shadow.app

import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.draw.clip
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shadow.bot.Attachment
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun attachmentSize(bytes: Long) = if (bytes < 1024 * 1024) "${(bytes + 1023) / 1024} KB" else String.format(java.util.Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024))

internal fun fileTypeTitle(mediaType: String): String {
    val type = mediaType.substringBefore(';').trim().lowercase(java.util.Locale.ROOT)
    return when {
        type == "application/pdf" -> "PDF 文档"
        type == "text/markdown" -> "Markdown 文档"
        type == "text/csv" -> "CSV 表格"
        type == "application/zip" -> "ZIP 压缩包"
        type.startsWith("image/") -> "图片"
        type.startsWith("audio/") -> "音频"
        type.startsWith("video/") -> "视频"
        type.startsWith("text/") -> "文本文件"
        else -> "文件"
    }
}

internal fun attachmentMark(mediaType: String) = if (mediaType.startsWith("image/", ignoreCase = true)) Mark.Photo else Mark.Document

internal val AttachmentDraft.canRetryUpload: Boolean
    get() = status == "failed" && uploaded == null && (localReady || uri.isNotBlank())

@Composable internal fun AttachmentCard(attachment: Attachment, vm: BotViewModel? = null, onClick: () -> Unit) {
    Surface(onClick = onClick, color = MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(18.dp),
        border = shadowCardBorder(), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            AttachmentIcon(attachment.mediaType, 38.dp, vm, attachment)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(attachment.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text("${attachmentSize(attachment.bytes)} · ${if (attachmentMark(attachment.mediaType) == Mark.Photo) "查看图片" else "查看文件"}",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable private fun AttachmentIcon(mediaType: String, size: androidx.compose.ui.unit.Dp,
    vm: BotViewModel? = null, file: Attachment? = null, draft: AttachmentDraft? = null) {
    if (vm != null && attachmentMark(mediaType) == Mark.Photo) {
        val thumbnail by key(vm.overviewSessionKey, file, draft?.id, draft?.localReady) {
            produceState<ImageBitmap?>(null) {
                try {
                    val bitmap = if (draft?.localReady == true) vm.draftImage(draft, 144)
                        else file?.let { vm.attachmentThumbnail(it) }
                    value = bitmap?.asImageBitmap()
                } catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { /* The file icon remains available when decoding fails. */ }
            }
        }
        if (thumbnail != null) {
            Image(requireNotNull(thumbnail), null, Modifier.size(size).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop)
            return
        }
    }
    MarkTile(attachmentMark(mediaType), size)
}

@Composable private fun DraftImagePreview(vm: BotViewModel, draft: AttachmentDraft, close: () -> Unit) {
    val image by produceState<Result<ImageBitmap>?>(null, draft.id) {
        value = try { Result.success(requireNotNull(vm.draftImage(draft, 2048)).asImageBitmap()) }
        catch (cancel: CancellationException) { throw cancel }
        catch (failure: Exception) { Result.failure(failure) }
    }
    androidx.compose.ui.window.Dialog(onDismissRequest = close, properties = androidx.compose.ui.window.DialogProperties(
        usePlatformDefaultWidth = false, securePolicy = androidx.compose.ui.window.SecureFlagPolicy.SecureOn)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(draft.name, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    IconButton(onClick = close) { Icon(Icons.Outlined.Close, "关闭预览") }
                }
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    val bitmap = image?.getOrNull()
                    when {
                        bitmap != null -> Image(bitmap, draft.name, Modifier.fillMaxSize().previewZoom(draft.id), contentScale = ContentScale.Fit)
                        image == null -> BusyMark(Mark.Photo, 28.dp)
                        else -> Text("暂时无法预览本机图片。")
                    }
                }
            }
        }
    }
}

@Composable internal fun AttachmentDrafts(attachments: List<AttachmentDraft>, vm: BotViewModel) {
    var previewId by remember { mutableStateOf<String?>(null) }
    attachments.firstOrNull { it.id == previewId && it.localReady }?.let { draft ->
        key(draft.id) { DraftImagePreview(vm, draft) { previewId = null } }
    }
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 160.dp).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items(attachments, key = { it.id }) { draft ->
            Surface(color = MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(16.dp), border = shadowCardBorder()) {
                Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    val localPhoto = draft.localReady && attachmentMark(draft.mediaType) == Mark.Photo
                    Row(Modifier.weight(1f).clickable(enabled = localPhoto || draft.uploaded != null) {
                        if (localPhoto && draft.uploaded == null) previewId = draft.id else draft.uploaded?.let(vm::previewAttachment)
                    }
                        .padding(vertical = 8.dp, horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AttachmentIcon(draft.uploaded?.mediaType ?: draft.mediaType, 38.dp, vm, draft.uploaded, draft)
                        Column(Modifier.weight(1f)) {
                            Text(draft.name, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(when (draft.status) {
                                "ready" -> "${attachmentSize(draft.uploaded?.bytes ?: 0)} · 已上传，待发送"
                                "failed" -> draft.error ?: "上传失败，请重试"
                                "uploading" -> "正在上传…"
                                else -> "等待上传…"
                            }, style = MaterialTheme.typography.labelSmall, color = if (draft.status == "failed") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (draft.canRetryUpload) IconButton(onClick = { vm.retryAttachment(draft.id) }) { Icon(Icons.Outlined.Refresh, "重试上传 ${draft.name}", Modifier.size(20.dp)) }
                    if (draft.status == "uploading") CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    IconButton(onClick = { vm.removeAttachment(draft.id) }) { Icon(Icons.Outlined.Close, "移除附件 ${draft.name}", Modifier.size(20.dp)) }
                }
            }
        }
    }
}

@Composable internal fun AttachmentPreviewScreen(state: ScreenState, vm: BotViewModel) {
    val preview = state.attachmentPreview
    var saving by rememberSaveable { mutableStateOf<String?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null && preview != null && saving == preview.saveKey) vm.saveAttachment(uri, preview)
        saving = null
    }
    if (preview == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (state.attachmentLoading) BusyMark(Mark.Library, 28.dp)
            else Text("附件暂不可用，请返回后重试。", Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    val attachment = preview.attachment
    val isImage = attachmentMark(attachment.mediaType) == Mark.Photo
    val saveOriginal: () -> Unit = { saving = preview.saveKey; save.launch(attachment.name) }
    val decoded by key(preview) {
        produceState<Result<ImageBitmap>?>(null) {
            if (!isImage) return@produceState
            value = try {
                val (image, thumbnail) = withContext(Dispatchers.IO) {
                    val bitmap = decodeAttachmentImage(2048, preview::input)
                    bitmap.asImageBitmap() to bitmap.attachmentThumbnail()
                }
                vm.cachePreviewThumbnail(preview, thumbnail)
                Result.success(image)
            } catch (cancel: CancellationException) { throw cancel }
            catch (failure: Exception) { Result.failure(failure) }
        }
    }
    if (!isImage || decoded?.isFailure == true) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
            ShadowCard(padding = 16.dp) {
                AttachmentInfo(attachment)
                Text(if (isImage) "图片暂无法预览，可以保存原件查看。" else "保存原件后可用其他应用打开。",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                Button(onClick = saveOriginal) { Text("保存原件") }
            }
        }
        return
    }
    Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        AttachmentInfo(attachment)
        Surface(Modifier.weight(1f).fillMaxWidth(), shape = MaterialTheme.shapes.large, border = shadowCardBorder()) {
            Box(Modifier.fillMaxSize().clipToBounds(), contentAlignment = Alignment.Center) {
                val bitmap = decoded?.getOrNull()
                if (bitmap == null) BusyMark(Mark.Photo, 28.dp)
                else {
                    Image(bitmap, attachment.name, Modifier.fillMaxSize().previewZoom(preview),
                        contentScale = ContentScale.Fit)
                }
            }
        }
        Button(onClick = saveOriginal, modifier = Modifier.fillMaxWidth()) { Text("保存原件") }
    }
}

/** Keep the content under the pinch centroid stationary, within the scaled viewport. */
internal fun Offset.previewPan(
    centroid: Offset, movement: Offset, width: Float, height: Float, fromZoom: Float, toZoom: Float,
): Offset {
    val anchor = if (centroid.isSpecified) centroid - Offset(width / 2f, height / 2f) else Offset.Zero
    val moved = anchor + (this - anchor) * (toZoom / fromZoom) + movement
    val maxX = width * (toZoom - 1f) / 2f
    val maxY = height * (toZoom - 1f) / 2f
    return Offset(moved.x.coerceIn(-maxX, maxX), moved.y.coerceIn(-maxY, maxY))
}

@Composable internal fun Modifier.previewZoom(content: Any): Modifier {
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val measured = clipToBounds().onSizeChanged { viewport = it }
    return key(content) {
        var zoom by remember { mutableFloatStateOf(1f) }
        var pan by remember { mutableStateOf(Offset.Zero) }
        val scope = rememberCoroutineScope()
        val transform = rememberTransformableState { centroid, factor, movement, _ ->
            val next = (zoom * factor).coerceIn(1f, 5f)
            pan = pan.previewPan(centroid, movement, viewport.width.toFloat(), viewport.height.toFloat(), zoom, next)
            zoom = next
        }
        measured
            .transformable(transform, canPan = { zoom > 1f })
            .pointerInput(transform) {
                detectTapGestures(onDoubleTap = {
                    scope.launch {
                        transform.transform {
                            val startZoom = zoom
                            val startPan = pan
                            val endZoom = if (startZoom > 1f) 1f else 2f
                            animate(0f, 1f) { fraction, _ ->
                                zoom = startZoom + (endZoom - startZoom) * fraction
                                pan = startPan * (1f - fraction)
                            }
                        }
                    }
                })
            }
            .graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = pan.x; translationY = pan.y }
    }
}

@Composable private fun AttachmentInfo(attachment: Attachment) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        AttachmentIcon(attachment.mediaType, 38.dp)
        Column(Modifier.weight(1f)) {
            Text(attachment.name, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("${attachmentSize(attachment.bytes)} · ${fileTypeTitle(attachment.mediaType)}",
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
    }
}
