package com.shadow.app

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

internal const val EXTRA_LIFE_SHARE_BATCH = "com.shadow.app.extra.LIFE_SHARE_BATCH"
internal const val ACTION_COLLECT_TEXT = "com.shadow.app.action.COLLECT_TEXT"

internal fun isLifeShareLink(text: String): Boolean {
    val uri = runCatching { java.net.URI(text) }.getOrNull() ?: return false
    return uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrBlank()
}

class ShareDestinationActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        applyShadowTheme()
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        val share = try {
            ReceivedShare.read(intent) { uri ->
                checkUriPermission(uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION) ==
                    PackageManager.PERMISSION_GRANTED
            }
        } catch (error: IllegalArgumentException) {
            setContent { BotTheme { ShareReadError(error.message ?: "分享内容格式有误。", ::finish) } }
            return
        } catch (_: RuntimeException) {
            setContent { BotTheme { ShareReadError("无法读取这次分享，请从原应用重新分享。", ::finish) } }
            return
        }

        setContent {
            var failure by remember { mutableStateOf<String?>(null) }
            BotTheme {
                val message = failure
                if (message != null) ShareReadError(message, ::finish)
                else ShareDestinationSheet(share, ::finish) { destination ->
                    if (!isFinishing) {
                        try {
                            startActivity(share.intentFor(this, destination))
                            finish()
                        } catch (_: SecurityException) {
                            failure = "附件的读取权限已失效，请从原应用重新分享。"
                        } catch (_: ActivityNotFoundException) {
                            failure = "无法打开所选页面。"
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun ShareReadError(message: String, close: () -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Text("无法接收分享") }, text = { Text(message) },
        confirmButton = { TextButton(onClick = close) { Text("关闭") } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun ShareDestinationSheet(share: ReceivedShare, close: () -> Unit, choose: (ShareTarget) -> Unit) {
    val text = share.text.orEmpty().trim()
    val lifeLimit = when {
        isLifeShareLink(text) && text.length > 2000 -> "Life 收录的链接最多可含 2000 字。"
        text.length > 100_000 -> "Life 每篇文字最多可含 100000 字。"
        else -> null
    }
    val assistantLimit = when {
        share.uris.size > 8 -> "助手一次最多接收 8 个附件。"
        text.length > 4000 -> "助手一次最多接收 4000 字。"
        else -> null
    }
    ModalBottomSheet(onDismissRequest = close, containerColor = MaterialTheme.colorScheme.surface,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("分享到 Shadow", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = close) { Text("取消") }
            }
            if (text.isNotBlank() || share.uris.isNotEmpty()) {
                ShadowCard(padding = 12.dp, color = MaterialTheme.colorScheme.surfaceContainer) {
                    if (text.isNotBlank()) {
                        Text(text.take(180) + if (text.length > 180) "…" else "",
                            maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                    }
                    if (share.uris.isNotEmpty()) Text("${share.uris.size} 个附件", style = MaterialTheme.typography.labelMedium)
                }
            }
            ShareChoice(Mark.Health, "收录到 Life", lifeLimit) { choose(ShareTarget.LIFE) }
            ShareChoice(Mark.Assistant, "发给助手", assistantLimit) { choose(ShareTarget.ASSISTANT) }
            if (share.uris.isEmpty()) {
                val reason = if (share.text.orEmpty().length > PersonalLibraryFile.maxBody)
                    "本机资料每篇最多 ${PersonalLibraryFile.maxBody} 字。" else null
                ShareChoice(Mark.Library, "存入我的资料", reason) { choose(ShareTarget.LIBRARY) }
            }
        }
    }
}

@Composable private fun ShareChoice(mark: Mark, title: String, unavailable: String?, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
        .clickable(enabled = unavailable == null, role = Role.Button, onClick = onClick)
        .heightIn(min = 56.dp).padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (unavailable == null) MarkTile(mark)
        else Surface(Modifier.size(38.dp), shape = MaterialTheme.shapes.medium, color = colors.surfaceContainerHigh) {
            Box(contentAlignment = Alignment.Center) { MarkIcon(mark, Modifier.size(20.dp), tint = colors.onSurfaceVariant) }
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium,
                color = if (unavailable == null) colors.onSurface else colors.onSurfaceVariant)
            if (unavailable != null) Text(unavailable, style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant)
        }
        if (unavailable == null) Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.size(18.dp), tint = colors.outline)
    }
}

internal enum class ShareTarget { LIFE, ASSISTANT, LIBRARY }

internal data class ReceivedShare(val text: String?, val uris: List<Uri>, val type: String) {
    fun intentFor(activity: Activity, target: ShareTarget): Intent {
        val outgoing = when (target) {
            ShareTarget.LIFE -> Intent(activity, LifeShareActivity::class.java)
                .putExtra(EXTRA_LIFE_SHARE_BATCH, java.util.UUID.randomUUID().toString().replace("-", ""))
            else -> Intent(activity, MainActivity::class.java)
        }
        outgoing.action = when {
            target == ShareTarget.LIBRARY -> ACTION_COLLECT_TEXT
            uris.size > 1 -> Intent.ACTION_SEND_MULTIPLE
            else -> Intent.ACTION_SEND
        }
        outgoing.type = type
        text?.let { outgoing.putExtra(Intent.EXTRA_TEXT, it) }
        if (uris.isNotEmpty()) {
            if (uris.size == 1) outgoing.putExtra(Intent.EXTRA_STREAM, uris.single())
            else outgoing.putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            outgoing.clipData = ClipData("Shadow", arrayOf(type), ClipData.Item(uris.first())).apply {
                uris.drop(1).forEach { addItem(ClipData.Item(it)) }
            }
            outgoing.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return outgoing
    }

    companion object {
        @Suppress("DEPRECATION")
        fun read(intent: Intent, canRead: (Uri) -> Boolean): ReceivedShare {
            val processText = intent.action == Intent.ACTION_PROCESS_TEXT
            require(processText || intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE) {
                "请选择分享或发送选中文字。"
            }
            val clip = intent.clipData
            val items = clip?.let { data -> (0 until data.itemCount).map(data::getItemAt) }.orEmpty()
            val key = if (processText) Intent.EXTRA_PROCESS_TEXT else Intent.EXTRA_TEXT
            val text = when (val raw = intent.extras?.get(key)) {
                null -> if (processText) null else items.mapNotNull { it.text?.toString() }.joinToString("\n\n")
                is CharSequence -> raw.toString()
                is List<*> -> {
                    require(intent.action == Intent.ACTION_SEND_MULTIPLE && raw.all { it is CharSequence }) { "分享文字格式有误。" }
                    raw.joinToString("\n\n")
                }
                else -> throw IllegalArgumentException("分享文字格式有误。")
            }?.takeIf(String::isNotBlank)

            val uris = linkedSetOf<Uri>()
            if (!processText) {
                items.mapNotNullTo(uris) { it.uri }
                when (val raw = intent.extras?.get(Intent.EXTRA_STREAM)) {
                    null -> Unit
                    is Uri -> uris.add(raw)
                    is List<*> -> raw.forEach {
                        require(it is Uri) { "分享附件格式有误。" }
                        uris.add(it)
                    }
                    else -> throw IllegalArgumentException("分享附件格式有误。")
                }
            }
            require(uris.isNotEmpty() || text != null) { "没有可接收的文字或附件。" }
            val mime = intent.type ?: clip?.description?.let { if (it.mimeTypeCount > 0) it.getMimeType(0) else null }
            if (uris.isEmpty()) {
                require(mime?.startsWith("text/", ignoreCase = true) == true) { "文字分享需要文本类型。" }
                return ReceivedShare(text, emptyList(), "text/plain")
            }
            require(uris.all { it.scheme == "content" && !it.authority.isNullOrBlank() }) { "请从原应用分享可读取的文件。" }
            require(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0 && uris.all(canRead)) {
                "没有附件的临时读取权限，请从原应用重新分享。"
            }
            return ReceivedShare(text, uris.toList(), mime?.takeIf { '/' in it } ?: "application/octet-stream")
        }
    }
}
