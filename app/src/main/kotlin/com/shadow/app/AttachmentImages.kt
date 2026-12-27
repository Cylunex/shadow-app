package com.shadow.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.core.graphics.scale
import androidx.exifinterface.media.ExifInterface
import java.io.InputStream

// Reopen the bounded source for each pass. Never copy a full-size original into a bitmap just for a thumbnail.
internal fun decodeAttachmentImage(edge: Int, open: () -> InputStream): Bitmap {
    require(edge in 1..2048)
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    open().use { BitmapFactory.decodeStream(it, null, bounds) }
    require(bounds.outWidth > 0 && bounds.outHeight > 0)
    val orientation = try {
        open().buffered().use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) }
    } catch (_: java.io.IOException) { 1 }
    val options = BitmapFactory.Options().apply {
        var sample = 1
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        while (longest.toLong() > edge.toLong() * sample && sample < (1 shl 30)) sample *= 2
        inSampleSize = sample
    }
    val bitmap = requireNotNull(open().use { BitmapFactory.decodeStream(it, null, options) })
    val transform = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> transform.setScale(-1f, 1f)
        ExifInterface.ORIENTATION_ROTATE_180 -> transform.setRotate(180f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> transform.setScale(1f, -1f)
        ExifInterface.ORIENTATION_TRANSPOSE -> { transform.setRotate(90f); transform.postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_90 -> transform.setRotate(90f)
        ExifInterface.ORIENTATION_TRANSVERSE -> { transform.setRotate(-90f); transform.postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_270 -> transform.setRotate(-90f)
        else -> return bitmap
    }
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, transform, false)
}

internal fun Bitmap.attachmentThumbnail(): Bitmap {
    val ratio = 144f / maxOf(width, height)
    if (ratio >= 1f) return this
    return scale((width * ratio).toInt().coerceAtLeast(1), (height * ratio).toInt().coerceAtLeast(1))
}
