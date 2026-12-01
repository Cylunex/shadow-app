package com.shadow.app.life

import android.media.MediaPlayer
import android.os.Build
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.*
import org.json.JSONObject
import java.security.MessageDigest

/** Keep audio under the original's grant. The temporary seekable file has no directory entry. */
internal suspend fun <T> useLifeOriginal(app:ShadowApp, owner:ProductSession, asset:String, maxBytes:Long, read:(OriginalFile)->T):T = withContext(Dispatchers.IO) {
    require(Regex("[a-z][a-z0-9_]{7,127}").matches(asset))
    OriginalFile(app).use { tmp ->
        var expected = ""
        var length = -1L
        readLifeApi(app,owner,"/api/assets/$asset",onHeaders = { size, etag ->
            length = size
            expected = etag.orEmpty().trim('"').lowercase()
            require(size in 1..maxBytes && expected.matches(Regex("[0-9a-f]{64}"))) { "无法校验原件。" }
        }) { stream ->
            val hash = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(65536)
            var total = 0L
            while (true) {
                coroutineContext.ensureActive()
                val count = stream.read(buffer)
                if (count < 0) break
                total += count
                require(total <= length) { "原件大小有变化。" }
                tmp.contents.write(buffer,0,count)
                hash.update(buffer,0,count)
            }
            require(total == length && hash.digest().joinToString("") { "%02x".format(it) } == expected) { "原件校验失败。" }
        }
        tmp.rewind(); read(tmp).also { app.checkLifeAccount(owner) }
    }
}

@Composable internal fun LifeClipPlayback(app:ShadowApp, owner:ProductSession, row:JSONObject) {
    val asset = row.opt("asset_version_id") as? String
    if (asset == null) { Text("原录音已不可用"); return }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var playing by remember(row) { mutableStateOf(false) }
    var error by remember(row) { mutableStateOf<String?>(null) }
    DisposableEffect(lifecycle,row) {
        val stop = LifecycleEventObserver { _,event -> if (event == Lifecycle.Event.ON_PAUSE) playing = false }
        lifecycle.addObserver(stop)
        onDispose { lifecycle.removeObserver(stop) }
    }
    LaunchedEffect(playing,owner,row) {
        if (!playing) return@LaunchedEffect
        val player = MediaPlayer()
        try {
            useLifeOriginal(app,owner,asset,512L*1024*1024) { tmp -> player.setDataSource(tmp.contents.fd); player.prepare() }
            val start = row.getInt("start_ms")
            val end = row.getInt("end_ms")
            require(start in 0 until end && start < player.duration) { "片段范围已失效。" }
            val ready = CompletableDeferred<Unit>()
            player.setOnSeekCompleteListener { ready.complete(Unit) }
            if (start > 0) {
                if (Build.VERSION.SDK_INT >= 26) player.seekTo(start.toLong(),MediaPlayer.SEEK_CLOSEST) else player.seekTo(start)
                withTimeout(8000) { ready.await() }
            }
            app.checkLifeAccount(owner)
            player.start()
            while (player.isPlaying && player.currentPosition < end) {
                delay((end-player.currentPosition).toLong().coerceIn(1,200))
                app.checkLifeAccount(owner)
            }
        } catch (cancel:CancellationException) { throw cancel }
        catch (e:Exception) { error = e.message ?: "无法播放精选录音。" }
        finally { player.release(); playing = false }
    }
    OutlinedButton(onClick = { error = null; playing = !playing }) { Text(if (playing) "停止播放" else "播放选段") }
    error?.let { Text(it,color = MaterialTheme.colorScheme.error) }
}
