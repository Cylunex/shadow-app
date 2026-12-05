package com.shadow.app.life

import com.shadow.app.fileTypeTitle
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.RandomAccessFile
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import java.io.Closeable
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Keep the seekable PDF descriptor private. An interrupted process leaves no named original on disk. */
internal class OriginalFile(context: android.content.Context) : Closeable {
    val contents: RandomAccessFile
    init {
        val path = File.createTempFile("original-", ".part", context.cacheDir)
        try {
            contents = RandomAccessFile(path, "rw")
        } finally {
            path.delete()
        }
    }
    fun rewind() = contents.seek(0)
    override fun close() = contents.close()
}

private suspend fun loadOriginal(app: ShadowApp, owner: ProductSession, asset: LifeOriginal, file: OriginalFile) {
    require(asset.bytes in 0..128L * 1024 * 1024) { "原件超过 128 MB。" }
    val job = currentCoroutineContext()
    readLifeApi(app, owner, "/api/assets/${Uri.encode(asset.id)}") { input ->
        val sha = MessageDigest.getInstance("SHA-256")
        var total = 0L
        val buffer = ByteArray(64 * 1024)
        while (true) {
            job.ensureActive()
            val size = input.read(buffer)
            if (size < 0) break
            total += size
            check(total <= asset.bytes) { "原件长度与资料记录不符。" }
            sha.update(buffer, 0, size)
            file.contents.write(buffer, 0, size)
        }
        val digest = sha.digest().joinToString("") { "%02x".format(it) }
        check(total == asset.bytes && digest.equals(asset.digest, ignoreCase = true)) { "原件校验失败，请重新读取。" }
        file.rewind()
    }
}

internal class OriginalCache : androidx.lifecycle.ViewModel() {
    private val lock = Mutex()
    private data class Key(val account: String, val subject: String, val generation: Long, val base: String, val original: LifeOriginal)
    private var retained: Pair<Key, OriginalFile>? = null
    @Volatile private var closed = false

    suspend fun <T> use(app: ShadowApp, owner: ProductSession, asset: LifeOriginal, read: suspend (OriginalFile) -> T): T =
        withContext(Dispatchers.IO) {
            lock.withLock {
                check(!closed)
                app.checkLifeAccount(owner)
                val key = Key(owner.accountId, owner.subjectId, owner.generation, owner.apiBase, asset)
                try {
                    if (retained?.first != key) {
                        retained?.second?.close()
                        retained = null
                        val file = OriginalFile(app)
                        try { loadOriginal(app, owner, asset, file); retained = key to file }
                        finally { if (retained == null) file.close() }
                    }
                    val file = requireNotNull(retained).second
                    file.rewind()
                    read(file).also { app.checkLifeAccount(owner) }
                } finally {
                    if (closed) { retained?.second?.close(); retained = null }
                }
            }
        }

    fun release() {
        closed = true
        if (lock.tryLock()) {
            try { retained?.second?.close(); retained = null } finally { lock.unlock() }
        } else kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
            lock.withLock { retained?.second?.close(); retained = null }
        }
    }
    override fun onCleared() = release()
}

internal suspend fun exportLifeOriginal(app: ShadowApp, owner: ProductSession, asset: LifeOriginal, destination: Uri, cache: OriginalCache? = null) {
    withContext(Dispatchers.IO) {
        // Verify the complete original before opening the user-selected document for writing.
        val files = cache ?: OriginalCache()
        try { files.use(app, owner, asset) { file ->
            app.checkLifeAccount(owner)
            app.contentResolver.openOutputStream(destination, "wt")?.use { output ->
                val buffer = ByteArray(64 * 1024)
                var copied = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = file.contents.read(buffer)
                    if (n < 0) break
                    app.checkLifeAccount(owner)
                    output.write(buffer, 0, n)
                    copied += n
                }
                check(copied == asset.bytes) { "原件写入不完整。" }
            } ?: error("无法写入所选文件。")
        } } finally { if (cache == null) files.release() }
    }
}

private data class OriginalPage(val bitmap: Bitmap, val pages: Int)
private fun renderOriginal(file: OriginalFile, mime: String, page: Int): OriginalPage {
    file.rewind()
    if (mime == "application/pdf") {
        return PdfRenderer(ParcelFileDescriptor.dup(file.contents.fd)).use { pdf ->
            check(pdf.pageCount > 0) { "PDF 没有可显示的页面。" }
            check(page in 0 until pdf.pageCount) { "引用的页码已超出原件范围。" }
            pdf.openPage(page).use { sheet ->
                val scale = 1600f / maxOf(sheet.width, sheet.height)
                val bitmap = Bitmap.createBitmap(maxOf(1, (sheet.width * scale).toInt()),
                    maxOf(1, (sheet.height * scale).toInt()), Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.WHITE)
                sheet.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                OriginalPage(bitmap, pdf.pageCount)
            }
        }
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFileDescriptor(file.contents.fd, null, bounds)
    check(bounds.outWidth > 0 && bounds.outHeight > 0) { "无法预览这张图片。" }
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2048) sample *= 2
    file.rewind()
    val image = BitmapFactory.decodeFileDescriptor(file.contents.fd, null, BitmapFactory.Options().apply { inSampleSize = sample })
    return OriginalPage(image ?: error("无法预览这张图片。"), 1)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun LifeOriginalReader(app: ShadowApp, owner: ProductSession, asset: LifeOriginal,
    cache: OriginalCache, onExport: () -> Unit, onBack: () -> Unit, initialPage: Int = 1,
    onReadPage: ((LibraryAction, Int, Int) -> Unit)? = null) {
    BackHandler(onBack = onBack)
    var page by rememberSaveable(asset.id, initialPage) { mutableIntStateOf(initialPage.coerceAtLeast(1) - 1) }
    var output by remember(asset, owner.accountId, owner.subjectId, owner.generation) { mutableStateOf<OriginalPage?>(null) }
    var renderedPage by remember(asset, owner.generation) { mutableIntStateOf(-1) }
    var error by remember(asset) { mutableStateOf<String?>(null) }
    var attempt by remember(asset) { mutableIntStateOf(0) }
    val canPreview = asset.mime == "application/pdf" || asset.mime.startsWith("image/")
    LaunchedEffect(asset, owner.accountId, owner.subjectId, owner.generation, attempt) {
        if (!canPreview) return@LaunchedEffect
        snapshotFlow { page }.collectLatest { number ->
            error = null
            try {
                output = cache.use(app, owner, asset) { file -> renderOriginal(file, asset.mime, number) }
                renderedPage = number
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (e: Exception) {
                output = null
                error = (e as? IllegalStateException)?.message ?: "无法预览原件，可尝试保存。"
            }
        }
    }
    Column(Modifier.safeDrawingPadding().fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        LifePageHeading("资料原件", onBack, "返回资料", scroll = null) {
            TextButton(onClick = onExport) { Text("保存原件") }
        }
        Column(Modifier.fillMaxSize().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("${fileTypeTitle(asset.mime)} · ${(asset.bytes + 1023) / 1024} KB")
            val current = output
            when {
                error != null -> { Text(error.orEmpty()); TextButton(onClick = { attempt++ }) { Text("重试") } }
                !canPreview -> Text("可保存原件后使用对应应用打开。")
                current == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                else -> {
                    var zoom by remember(asset.id, page) { mutableFloatStateOf(1f) }
                    var offset by remember(asset.id, page) { mutableStateOf(Offset.Zero) }
                    var viewport by remember { mutableStateOf(IntSize.Zero) }
                    val gesture = rememberTransformableState { factor, move, _ ->
                        zoom = (zoom * factor).coerceIn(1f, 5f)
                        val maxX = viewport.width * (zoom - 1f) / 2
                        val maxY = viewport.height * (zoom - 1f) / 2
                        offset = Offset((offset.x + move.x).coerceIn(-maxX, maxX), (offset.y + move.y).coerceIn(-maxY, maxY))
                    }
                    Box(Modifier.weight(1f).fillMaxWidth().clip(MaterialTheme.shapes.medium)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .onSizeChanged { viewport = it }
                        .transformable(gesture, canPan = { zoom > 1f })
                        .pointerInput(asset.id, page) {
                            detectTapGestures(onDoubleTap = {
                                zoom = if (zoom > 1f) 1f else 2f
                                offset = Offset.Zero
                            })
                        }) {
                        Image(current.bitmap.asImageBitmap(), "原件第 ${renderedPage + 1} 页", Modifier.fillMaxSize().graphicsLayer {
                            scaleX = zoom; scaleY = zoom
                            translationX = offset.x; translationY = offset.y
                        })
                    }
                    if (page != renderedPage) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (asset.mime == "application/pdf" && onReadPage != null) Row {
                        TextButton(onClick = { onReadPage(LibraryAction.Position, page + 1, current.pages) }, enabled = page == renderedPage) { Text("保存阅读位置") }
                        TextButton(onClick = { onReadPage(LibraryAction.Note, page + 1, current.pages) }, enabled = page == renderedPage) { Text("写本页笔记") }
                    }
                    if (current.pages > 1) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { page-- }, enabled = page > 0) { Text("上一页") }
                        Text("${page + 1} / ${current.pages}", Modifier.weight(1f), textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"))
                        TextButton(onClick = { page++ }, enabled = page + 1 < current.pages) { Text("下一页") }
                    }
                }
            }
        }
    }
}
