package com.shadow.app.life

import androidx.compose.foundation.layout.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.shadow.app.ShadowCard

import android.media.MediaPlayer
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
    var request by remember(row, owner) { mutableStateOf<Long?>(null) }
    var progress by remember(row, owner) { mutableStateOf<Float?>(null) }
    var error by remember(row, owner) { mutableStateOf<String?>(null) }
    DisposableEffect(lifecycle,row) {
        val stop = LifecycleEventObserver { _,event -> if (event == Lifecycle.Event.ON_PAUSE) request = null }
        lifecycle.addObserver(stop)
        onDispose { lifecycle.removeObserver(stop) }
    }
    LaunchedEffect(request, owner, row) {
        val started = request ?: return@LaunchedEffect
        val player = MediaPlayer()
        try {
            useLifeOriginal(app,owner,asset,512L*1024*1024) { tmp -> player.setDataSource(tmp.contents.fd); player.prepare() }
            val start = row.getInt("start_ms")
            val end = row.getInt("end_ms")
            require(start in 0 until end && start < player.duration) { "片段范围已失效。" }
            val ready = CompletableDeferred<Unit>()
            player.setOnSeekCompleteListener { ready.complete(Unit) }
            if (start > 0) {
                player.seekTo(start.toLong(), MediaPlayer.SEEK_CLOSEST)
                withTimeout(8000) { ready.await() }
            }
            app.checkLifeAccount(owner)
            val stopAt = minOf(end, player.duration)
            player.start()
            progress = 0f
            while (player.isPlaying && player.currentPosition < stopAt) {
                val position = player.currentPosition
                progress = ((position - start).toFloat() / (stopAt - start)).coerceIn(0f, 1f)
                delay((stopAt - position).toLong().coerceIn(1, 200))
                app.checkLifeAccount(owner)
            }
        } catch (cancel:CancellationException) { throw cancel }
        catch (e:Exception) { error = e.message ?: "无法播放精选录音。" }
        finally {
            player.release()
            if (request == started) request = null
        }
    }
    ShadowCard(padding = 12.dp) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(when {
                request == null -> "原音选段"
                progress == null -> "正在校验原音…"
                else -> "正在播放"
            }, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            TextButton(onClick = {
                error = null
                progress = null
                request = if (request == null) System.nanoTime() else null
            }) { Text(if (request == null) "播放选段" else "停止播放") }
        }
        if (request != null) {
            val position = progress
            if (position == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            else {
                LinearProgressIndicator(progress = { position }, modifier = Modifier.fillMaxWidth(), drawStopIndicator = {})
                val seconds = (row.getInt("end_ms") - row.getInt("start_ms")).coerceAtLeast(0) / 1000
                fun stamp(value: Int) = "%d:%02d".format(value / 60, value % 60)
                Text("${stamp((position * seconds).toInt())} / ${stamp(seconds)}",
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"))
            }
        }
    }
    error?.let { Text(it,color = MaterialTheme.colorScheme.error) }
}
