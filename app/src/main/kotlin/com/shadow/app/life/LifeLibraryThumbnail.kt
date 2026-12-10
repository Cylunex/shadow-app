package com.shadow.app.life

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException

@Composable internal fun LibraryThumbnail(app: ShadowApp, session: ProductSession, id: String, modifier: Modifier) {
    var image by remember(session, id) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(session, id) {
        image = try {
            readLifeImagePreview(app, session, reviewId(id), maxEdge = 320, revalidate = true)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }
    image?.let { Image(it.asImageBitmap(), "资料缩略图", modifier, contentScale = ContentScale.Crop) }
}
