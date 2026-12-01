package com.shadow.app.life

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException
import java.io.ByteArrayOutputStream

@Composable internal fun LibraryThumbnail(app:ShadowApp,session:ProductSession,id:String) {
    val image by produceState<Bitmap?>(null,session,id){
        try {
            value=readLifeApi(app,session,"/api/assets/${reviewId(id)}/preview"){input->
                val sink=ByteArrayOutputStream()
                val buffer=ByteArray(8192)
                while(true){
                    val size=input.read(buffer);if(size<0)break
                    require(sink.size()+size<=4*1024*1024)
                    sink.write(buffer,0,size)
                }
                val bytes=sink.toByteArray()
                val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
                BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
                require(bounds.outWidth>0 && bounds.outHeight>0)
                val options=BitmapFactory.Options().apply{inSampleSize=1;while(maxOf(bounds.outWidth,bounds.outHeight)/inSampleSize>320)inSampleSize*=2}
                BitmapFactory.decodeByteArray(bytes,0,bytes.size,options)
            }
        }catch(c:CancellationException){throw c}catch(_:Exception){value=null}
    }
    image?.let{Image(it.asImageBitmap(),"资料缩略图",Modifier.size(56.dp),contentScale=ContentScale.Crop)}
}
