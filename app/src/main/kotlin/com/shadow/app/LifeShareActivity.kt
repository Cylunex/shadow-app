package com.shadow.app

import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Process
import android.provider.OpenableColumns
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.shadow.app.life.LifeWorkspaceActivity
import com.shadow.app.life.checkLifeAccount
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import com.shadow.life.SyncScheduler
import com.shadow.life.sharedImageMetadata
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** The destination choice has already been made in the Android share chooser. */
class LifeShareActivity : ComponentActivity() {
    private val model by viewModels<LifeShareModel>()
    private var foregroundGeneration by mutableIntStateOf(0)

    override fun onResume() {
        super.onResume()
        foregroundGeneration++
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        val content = runCatching {
            ReceivedShare.read(intent) { uri ->
                checkUriPermission(uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION) ==
                    PackageManager.PERMISSION_GRANTED
            }
        }.getOrNull()
        setContent { BotTheme {
            LaunchedEffect(foregroundGeneration) {
                if (content != null && model.outcome in setOf(ShareOutcome.Start, ShareOutcome.Login)) model.save(content)
            }
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    ShadowCard(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            MarkTile(Mark.Library)
                            Text("生活资料", style = MaterialTheme.typography.headlineMedium)
                        }
                        if (content == null) Text("分享已失效，请从原应用重新分享。", color = MaterialTheme.colorScheme.error)
                        else when (model.outcome) {
                            ShareOutcome.Start, ShareOutcome.Busy -> {
                                LinearProgressIndicator(Modifier.fillMaxWidth(), color = Mark.Library.ink, trackColor = Mark.Library.wash)
                                Text("正在保存到本机加密队列…")
                            }
                            ShareOutcome.Login -> {
                                Text("请登录生活账号，返回后将继续收录这次分享。")
                                Button(onClick = { startActivity(Intent(this@LifeShareActivity, LifeWorkspaceActivity::class.java)) }) {
                                    Text("打开生活账号")
                                }
                            }
                            ShareOutcome.Done -> Text("已加入生活资料同步队列。")
                            ShareOutcome.Error -> {
                                Text(model.message, color = MaterialTheme.colorScheme.error)
                                FilledTonalButton(onClick = { model.save(content) }) { Text("重试") }
                            }
                        }
                    }
                    if (model.outcome != ShareOutcome.Busy) TextButton(onClick = { finish() }) { Text("返回") }
                }
            }
        } }
    }
}

internal enum class ShareOutcome { Start, Busy, Login, Done, Error }

internal class LifeShareModel(app: Application, private val saved: SavedStateHandle) : AndroidViewModel(app) {
    var outcome by mutableStateOf(if (saved.get<Boolean>("finished") == true) ShareOutcome.Done else ShareOutcome.Start)
        private set
    var message by mutableStateOf("")
        private set

    fun save(content: ReceivedShare) {
        if (outcome == ShareOutcome.Busy || outcome == ShareOutcome.Done) return
        val batch = saved.get<String>(EXTRA_LIFE_SHARE_BATCH)
        if (batch == null || !Regex("[a-f0-9]{32}").matches(batch)) {
            message = "这次分享已失效，请从原应用重新分享。"
            outcome = ShareOutcome.Error
            return
        }
        outcome = ShareOutcome.Busy
        viewModelScope.launch {
            try {
                val app = getApplication<ShadowApp>()
                val session = withContext(Dispatchers.IO) { app.sessions.active() }
                if (session == null) {
                    outcome = ShareOutcome.Login
                    return@launch
                }
                val owner = saved.get<String>("account")
                check(owner == null || owner == session.accountId) { "生活账号已切换，请切回原账号重试。" }
                saved["account"] = session.accountId
                enqueueLifeShare(app, session, content, batch)
                saved["finished"] = true
                outcome = ShareOutcome.Done
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                message = when (e) {
                    is IllegalStateException -> if (e.message == "生活账号已切换，请切回原账号重试。" ||
                        e.message == "生活账号已切换，请重新打开。") e.message.orEmpty() else "暂时无法保存，请重试。"
                    is SecurityException, is java.io.FileNotFoundException -> "无法读取分享的附件，请检查原件和读取授权。"
                    else -> "暂时无法保存，请重试。"
                }
                outcome = ShareOutcome.Error
            }
        }
    }
}

private suspend fun enqueueLifeShare(app: ShadowApp, session: ProductSession, share: ReceivedShare, batch: String) =
    withContext(Dispatchers.IO) {
        // Each member of a share uses its original command ID after a partial write or process restart.
        val prefix = "cmd_android_share_${batch}_"
        app.checkLifeAccount(session)
        share.text?.trim()?.takeIf(String::isNotEmpty)?.let { text ->
            val link = isLifeShareLink(text)
            require(text.length <= if (link) 2_000 else 100_000)
            val id = prefix + "text"
            val input = JSONObject().put("item_type", if (link) "link" else "note")
                .put(if (link) "url" else "text", text)
                .put("title", text.lineSequence().first().take(120))
                .put("tags", JSONArray().put("losna:process").put("losna:batch:$batch"))
            val body = JSONObject().put("protocol", "shadow.command").put("command_id", id)
                .put("capability", "library.capture").put("input", input)
            if (app.queue.enqueueCommand(session, id, "library.capture", body.toString()) < 0) {
                val existing = app.database.commands().command(id)
                check(existing?.accountId == session.accountId && existing.subjectId == session.subjectId) {
                    "生活账号已切换，请切回原账号重试。"
                }
            }
            SyncScheduler.schedule(app, session.accountId)
        }
        for ((index, uri) in share.uris.withIndex()) {
            app.checkLifeAccount(session)
            val id = "attachment_${batch}_$index"
            val existing = app.database.commands().attachment(id)
            if (existing != null) {
                check(existing.accountId == session.accountId && existing.subjectId == session.subjectId) {
                    "生活账号已切换，请切回原账号重试。"
                }
            } else {
                val mime = app.contentResolver.getType(uri) ?: "application/octet-stream"
                val metadata = if (mime in setOf("image/jpeg", "image/png", "image/webp"))
                    sharedImageMetadata(app, session.accountId, batch) else ""
                val filename = runCatching {
                    app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { if (it.moveToFirst()) it.getString(0) else null }
                }.getOrNull().orEmpty()
                val target = File(app.filesDir, "pending-attachments/$id.bin")
                val source = app.contentResolver.openInputStream(uri) ?: throw java.io.FileNotFoundException()
                source.use {
                    app.queue.enqueueAttachment(session, id, prefix + index, mime, LocalDate.now().toString(), filename, it, target, metadata)
                }
            }
            SyncScheduler.schedule(app, session.accountId)
        }
        app.checkLifeAccount(session)
    }
