package com.shadow.app.life

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private data class LifeThumbnailKey(
    val accountId: String, val subjectId: String, val generation: Long, val apiBase: String, val imageId: String, val maxEdge: Int,
)

private data class LifeThumbnail(val bitmap: Bitmap, val etag: String?)

private val lifeThumbnails = object : LruCache<LifeThumbnailKey, LifeThumbnail>(8 * 1024 * 1024) {
    override fun sizeOf(key: LifeThumbnailKey, value: LifeThumbnail): Int = value.bitmap.allocationByteCount
}

internal suspend fun readLifeImagePreview(
    app: ShadowApp, owner: ProductSession, id: String, maxEdge: Int, revalidate: Boolean = false,
): Bitmap {
    require(maxEdge > 0)
    val key = LifeThumbnailKey(owner.accountId, owner.subjectId, owner.generation, owner.apiBase, id, maxEdge)
    val cached = if (maxEdge <= 512) lifeThumbnails.get(key) else null
    if (cached != null && !revalidate) {
        withContext(Dispatchers.IO) { app.checkLifeAccount(owner) }
        return cached.bitmap
    }
    val job = currentCoroutineContext()
    val byteLimit = 32L * 1024 * 1024
    var etag = cached?.etag
    return readLifeApi(
        app, owner, "/api/assets/${Uri.encode(key.imageId)}/preview",
        onHeaders = { length, receivedEtag ->
            check(length <= byteLimit) { "此图片超过本机预览大小。" }
            etag = receivedEtag
        },
        ifNoneMatch = cached?.etag,
        onNotModified = cached?.let { thumbnail -> { thumbnail.bitmap } },
    ) { stream ->
        val path = File.createTempFile("image-preview-", ".part", app.cacheDir)
        try {
            RandomAccessFile(path, "rw").use { file ->
                check(path.delete()) { "无法打开图片预览。" }
                val buffer = ByteArray(64 * 1024)
                var copied = 0L
                while (true) {
                    job.ensureActive()
                    val size = stream.read(buffer)
                    if (size < 0) break
                    copied += size
                    check(copied <= byteLimit) { "此图片超过本机预览大小。" }
                    file.write(buffer, 0, size)
                }
                file.seek(0)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFileDescriptor(file.fd, null, bounds)
                check(bounds.outWidth > 0 && bounds.outHeight > 0) { "此原件无法作为图片预览。" }
                var sampleSize = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / sampleSize > maxEdge) sampleSize *= 2
                file.seek(0)
                checkNotNull(BitmapFactory.decodeFileDescriptor(file.fd, null, BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                })) { "无法显示此图片。" }
            }
        } finally { path.delete() }
    }.also { if (maxEdge <= 512) lifeThumbnails.put(key, LifeThumbnail(it, etag)) }
}
