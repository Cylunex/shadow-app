package com.shadow.app

import androidx.compose.ui.text.input.ImeAction
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URI
import java.util.UUID

internal fun personalSiteAddress(body: String): URI? {
    val text = body.trim()
    if (!text.startsWith("https://", true) && !text.startsWith("http://", true)) return null
    return runCatching { URI(text) }.getOrNull()?.takeIf {
        !it.host.isNullOrBlank() && it.rawUserInfo == null && (it.port == -1 || it.port in 1..65535)
    }
}

internal fun openPersonalSite(context: Context, address: URI, onError: (String) -> Unit) {
    val intent = Intent(Intent.ACTION_VIEW, address.toASCIIString().toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
    try { context.startActivity(intent) }
    catch (_: ActivityNotFoundException) { onError("手机上没有可以打开此地址的应用。") }
    catch (_: SecurityException) { onError("系统未允许打开此地址。") }
}

@Composable internal fun PersonalSites(store: PersonalLibraryStore, onError: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var notes by remember { mutableStateOf<List<PersonalNote>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf(false) }
    LaunchedEffect(store, revision) {
        try {
            notes = withContext(Dispatchers.IO) { store.notes() }
            failed = false
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { notes = null; failed = true }
    }
    val sites = remember(notes) {
        notes.orEmpty().mapNotNull { note -> personalSiteAddress(note.body)?.let { note to it } }
            .groupBy { it.second.rawAuthority.lowercase(java.util.Locale.ROOT) }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (sites.isNotEmpty()) item {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                Button(onClick = { editing = true }) { Text("添加站点") }
            }
        }
        when {
            failed -> item { TextButton(onClick = { revision++ }) { Text("重新读取我的站点") } }
            notes == null -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            sites.isEmpty() -> item {
                ShadowEmptyState(Mark.Library, "收藏常用的个人网站和自建服务。") {
                    Button(onClick = { editing = true }) { Text("添加站点") }
                }
            }
            else -> for ((host, bookmarks) in sites) {
                item(key = "host:$host") {
                    ShadowCard(padding = 14.dp) {
                        Text(host, style = MaterialTheme.typography.titleMedium, color = Mark.Library.ink)
                        bookmarks.forEachIndexed { index, (note, address) ->
                            if (index > 0) ShadowRowDivider()
                            ShadowRow(Mark.Library, note.title, note = address.rawPath.orEmpty().ifBlank { "/" },
                                titleMaxLines = 2, open = { openPersonalSite(context, address, onError) })
                        }
                    }
                }
            }
        }
    }
    if (editing) {
        var title by remember { mutableStateOf("") }
        var url by remember { mutableStateOf("") }
        var saving by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        val address = personalSiteAddress(url)
        AlertDialog(onDismissRequest = { if (!saving) editing = false }, title = { Text("添加站点") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ShadowTextField(title, { title = it.take(PersonalLibraryFile.maxTitle) }, enabled = !saving,
                    label = { Text("站点名称") }, singleLine = true, imeAction = ImeAction.Next)
                ShadowTextField(url, { url = it }, enabled = !saving, label = { Text("网址") },
                    placeholder = { Text("https://example.com") }, singleLine = true,
                    isError = url.isNotBlank() && address == null,
                    supportingText = if (url.isNotBlank() && address == null) {
                        { Text("请输入完整的 http:// 或 https:// 网址。") }
                    } else null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                Text(error ?: "站点随个人资料保存，可以在资料页编辑或导出。", style = MaterialTheme.typography.bodySmall)
            }
        }, confirmButton = {
            TextButton(enabled = !saving && title.isNotBlank() && address != null, onClick = {
                val note = PersonalNote(UUID.randomUUID().toString(), title.trim(), requireNotNull(address).toASCIIString())
                saving = true
                scope.launch {
                    try { notes = withContext(Dispatchers.IO) { store.save(null, note) }; editing = false }
                    catch (cancel: CancellationException) { throw cancel }
                    catch (failure: IllegalArgumentException) { error = failure.message }
                    catch (_: Exception) { error = "站点未能保存，请重试。" }
                    finally { saving = false }
                }
            }) { Text("保存") }
        }, dismissButton = { TextButton(onClick = { editing = false }, enabled = !saving) { Text("取消") } })
    }
}
