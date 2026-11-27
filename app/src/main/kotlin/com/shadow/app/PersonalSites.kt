package com.shadow.app

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URI
import java.util.UUID

internal fun personalSiteAddress(body: String): URI? = runCatching { URI(body.trim()) }.getOrNull()?.takeIf {
    (it.scheme.equals("https", true) || it.scheme.equals("http", true)) &&
        !it.host.isNullOrBlank() && it.rawUserInfo == null && (it.port == -1 || it.port in 1..65535)
}

internal fun openPersonalSite(context: Context, address: URI, onError: (String) -> Unit) {
    val intent = Intent(Intent.ACTION_VIEW, address.toASCIIString().toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
    try { context.startActivity(intent) }
    catch (_: ActivityNotFoundException) { onError("手机上没有可以打开此地址的应用。") }
    catch (_: SecurityException) { onError("系统未允许打开此地址。") }
}

@Composable internal fun PersonalSites(onError: (String) -> Unit) {
    val context = LocalContext.current
    val store = remember(context) { PersonalLibraryStore(SecureStateStore(context)) }
    PersonalSites(store, onError)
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
    val sites = remember(notes) { notes.orEmpty().mapNotNull { note -> personalSiteAddress(note.body)?.let { note to it } } }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("我的站点", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = { editing = true }, enabled = notes != null) { Text("添加站点") }
        }
        when {
            failed -> TextButton(onClick = { revision++ }) { Text("重新读取我的站点") }
            notes == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            sites.isEmpty() -> Text("收藏常用的个人网站和自建服务。", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            else -> LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(sites, key = { it.first.id }) { (note, address) ->
                    Surface(onClick = { openPersonalSite(context, address, onError) }, shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceVariant) {
                        Column(Modifier.widthIn(max = 200.dp).padding(horizontal = 16.dp, vertical = 10.dp)) {
                            Text(note.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                            Text(address.host, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                OutlinedTextField(title, { title = it.take(PersonalLibraryFile.maxTitle) }, enabled = !saving,
                    label = { Text("站点名称") }, singleLine = true)
                OutlinedTextField(url, { url = it }, enabled = !saving, label = { Text("网址") },
                    placeholder = { Text("https://example.com") }, singleLine = true,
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
