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

@Composable internal fun LifeClipPlayback(app: ShadowApp, owner: ProductSession, row: JSONObject) {
    val asset = row.opt("asset_version_id") as? String
    if (asset == null) { Text("原录音已不可用"); return }
    val start = row.getInt("start_ms")
    val end = row.getInt("end_ms")
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    key(owner.accountId, owner.subjectId, owner.generation, asset) {
        var requested by remember { mutableStateOf(false) }
        var playing by remember { mutableStateOf(false) }
        var player by remember { mutableStateOf<MediaPlayer?>(null) }
        var duration by remember { mutableIntStateOf(0) }
        val stopAt = if (duration > 0) minOf(end, duration) else end
        val validRange = start in 0 until stopAt
        var appliedRange by remember { mutableStateOf<IntRange?>(null) }
        var position by remember { mutableIntStateOf(start) }
        var scrub by remember { mutableFloatStateOf(-1f) }
        var seekTo by remember { mutableStateOf<Int?>(null) }
        var error by remember { mutableStateOf<String?>(null) }
        DisposableEffect(lifecycle) {
            val stop = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_PAUSE) {
                    playing = false
                    scrub = -1f
                    if (player == null) requested = false
                }
            }
            lifecycle.addObserver(stop)
            onDispose { lifecycle.removeObserver(stop) }
        }
        WatchLifeBrowseOwner(app) { playing = false; requested = false; scrub = -1f }
        LaunchedEffect(requested) {
            if (!requested) return@LaunchedEffect
            val media = MediaPlayer()
            try {
                useLifeOriginal(app, owner, asset, 512L * 1024 * 1024) { file ->
                    media.setDataSource(file.contents.fd)
                    media.prepare()
                }
                duration = media.duration
                appliedRange = null
                player = media
                awaitCancellation()
            } catch (cancel: CancellationException) { throw cancel }
            catch (failure: Exception) {
                error = failure.message ?: "无法播放精选录音。"
                requested = false
                playing = false
            } finally {
                player = null
                media.release()
            }
        }
        LaunchedEffect(player, start, stopAt, playing, seekTo) {
            val media = player ?: return@LaunchedEffect
            try {
                if (media.isPlaying) media.pause()
                if (!validRange) {
                    playing = false
                    scrub = -1f
                    return@LaunchedEffect
                }
                val range = start..stopAt
                val rangeChanged = appliedRange != range
                if (rangeChanged) scrub = -1f
                val offset = if (rangeChanged) start else seekTo
                if (offset != null) {
                    val ready = CompletableDeferred<Unit>()
                    media.setOnSeekCompleteListener { ready.complete(Unit) }
                    try {
                        media.seekTo(offset.toLong(), MediaPlayer.SEEK_CLOSEST)
                        withTimeout(8_000) { ready.await() }
                    } finally {
                        media.setOnSeekCompleteListener(null)
                    }
                    position = offset
                    appliedRange = range
                    if (seekTo != null) {
                        seekTo = null
                        return@LaunchedEffect
                    }
                }
                if (!playing) return@LaunchedEffect
                withContext(Dispatchers.IO) { app.checkLifeAccount(owner) }
                media.start()
                while (media.isPlaying) {
                    position = media.currentPosition.coerceIn(start, stopAt)
                    if (position >= stopAt) break
                    delay((stopAt - position).toLong().coerceIn(1L, 100L))
                }
                if (media.isPlaying) media.pause()
                position = stopAt
                playing = false
            } catch (_: TimeoutCancellationException) {
                error = "无法定位这段录音，请重试。"
                requested = false
                playing = false
            } catch (cancel: CancellationException) { throw cancel }
            catch (failure: Exception) {
                error = failure.message ?: "无法播放精选录音。"
                requested = false
                playing = false
            }
        }
        val loading = requested && player == null
        ShadowCard(padding = 12.dp) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (loading) "正在校验原音…" else "原音选段", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                TextButton(onClick = {
                    error = null
                    when {
                        loading -> { requested = false; playing = false }
                        playing -> playing = false
                        else -> {
                            if (position >= stopAt) seekTo = start
                            requested = true
                            playing = true
                        }
                    }
                }, enabled = validRange || loading) { Text(when { loading -> "取消"; playing -> "暂停"; player != null && position < stopAt -> "继续播放"; else -> "播放选段" }) }
            }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (!validRange) Text("片段范围已失效。", color = MaterialTheme.colorScheme.error)
            if (player != null && validRange) {
                val displayed = if (scrub >= 0f) scrub else position.toFloat()
                Slider(state = rememberLifeSlider(displayed, start.toFloat()..stopAt.toFloat()),
                    onValueChange = { scrub = it },
                    onValueChangeFinished = {
                        if (scrub >= 0f) {
                            val selected = scrub.toInt().coerceIn(start, stopAt)
                            position = selected
                            if (selected == stopAt) playing = false
                            seekTo = selected
                            scrub = -1f
                        }
                    }, modifier = Modifier.fillMaxWidth())
                val duration = stopAt - start
                Text("${clipTime(displayed.toInt() - start, duration)} / ${clipTime(duration, duration)}",
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"))
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

private fun clipTime(positionMs: Int, durationMs: Int): String {
    val seconds = positionMs.coerceAtLeast(0) / 1000
    return if (durationMs < 1000) "%.1f 秒".format(positionMs.coerceAtLeast(0) / 1000f)
    else "%d:%02d".format(seconds / 60, seconds % 60)
}
