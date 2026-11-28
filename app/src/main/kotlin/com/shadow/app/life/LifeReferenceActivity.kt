package com.shadow.app.life

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.shadow.app.BotTheme
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import android.webkit.MimeTypeMap
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class LifeLibraryLink(val id: String, val revision: Long?) {
    companion object {
        private val link = Regex("""shadow://life/library/(library_[A-Za-z0-9_-]{1,120})(?:\?revision=([1-9][0-9]{0,9}))?""")
        fun parse(uri: Uri?): LifeLibraryLink? {
            val match = link.matchEntire(uri?.toString().orEmpty()) ?: return null
            return LifeLibraryLink(match.groupValues[1], match.groups[2]?.value?.toLong())
        }
    }
}

internal data class LifeOriginal(val id: String, val mime: String, val bytes: Long, val digest: String)
internal data class LifeArticle(
    val title: String, val revision: Long, val text: String?, val url: String?, val originals: List<LifeOriginal>,
    val tags: List<String>?, val notes: List<LibraryNote>, val reading: LibraryPosition?,
)

internal class LibraryRevisionChanged(val latest: Long, expected: Long) :
    IllegalStateException("这条引用指向修订 $expected，资料已更新到修订 $latest。")

internal fun LifeLibraryLink.resolve(data: JSONObject): LifeArticle {
    val item = data.getJSONObject("item")
    check(item.getString("id") == id && item.getString("state") == "active") { "这条资料已无法读取。" }
    val current = item.getLong("current_revision")
    if (revision != null && current != revision) throw LibraryRevisionChanged(current, revision)
    val revisions = data.getJSONArray("revisions")
    val snapshot = (0 until revisions.length()).map(revisions::getJSONObject)
        .firstOrNull { it.getString("item_id") == id && it.getLong("revision") == current }
        ?: error("当前修订的正文暂时不可用。")
    val sources = data.getJSONArray("sources")
    val assets = (0 until sources.length()).mapNotNull { index ->
        val asset = sources.getJSONObject(index).optJSONObject("asset") ?: return@mapNotNull null
        LifeOriginal(asset.getString("id"), asset.getString("media_type"), asset.getLong("byte_size"), asset.getString("sha256"))
    }.distinctBy { it.id }
    fun field(key: String) = if (snapshot.isNull(key)) null else snapshot.getString(key).takeIf(String::isNotBlank)
    val tags = snapshot.optJSONArray("tags")?.let { values -> (0 until values.length()).map(values::getString) }
    val notes = data.optJSONArray("annotations")?.let { rows -> (0 until rows.length()).map(rows::getJSONObject) }.orEmpty().map { row ->
        check(row.getString("item_id") == id) { "批注与资料不一致。" }
        val anchor = row.optJSONObject("anchor")
        LibraryNote(row.getString("id"), row.getString("note"), anchor?.optLong("item_revision")?.takeIf { it > 0 })
    }
    val reading = data.optJSONObject("reading_state")?.let { LibraryPosition.read(id, it) }
    return LifeArticle(item.getString("title"), current, field("text"), field("url"), assets, tags, notes, reading)
}

class LifeReferenceActivity : ComponentActivity() {
    companion object {
        private const val EXPECTED_ACCOUNT = "com.shadow.app.life.REFERENCE_ACCOUNT"

        fun forAccount(context: Context, itemId: String, accountId: String, subjectId: String? = null): Intent {
            require(accountId.isNotBlank())
            val uri = Uri.Builder().scheme("shadow").authority("life").appendPath("library").appendPath(itemId).build()
            require(LifeLibraryLink.parse(uri) != null)
            return Intent(context, LifeReferenceActivity::class.java).setAction(Intent.ACTION_VIEW).setData(uri)
                .putExtra(EXPECTED_ACCOUNT, accountId).putExtra("subject", subjectId)
        }
    }

    private val editor by viewModels<LifeLibraryEditor>()
    private var generation by mutableIntStateOf(0)
    override fun onResume() {
        super.onResume()
        generation++
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        val link = LifeLibraryLink.parse(intent.data.takeIf { intent.action == Intent.ACTION_VIEW })
        val expectedAccount = intent.getStringExtra(EXPECTED_ACCOUNT)
        val app = application as ShadowApp
        setContent { BotTheme {
            var readLatest by rememberSaveable { mutableStateOf(false) }
            var openedAccount by rememberSaveable { mutableStateOf(expectedAccount) }
            var openedSubject by rememberSaveable { mutableStateOf(intent.getStringExtra("subject")) }
            val requested = if (readLatest) link?.copy(revision = null) else link
            var newerRevision by remember(generation) { mutableStateOf(false) }
            var article by remember(generation) { mutableStateOf<LifeArticle?>(null) }
            var session by remember(generation) { mutableStateOf<ProductSession?>(null) }
            var error by remember(generation) { mutableStateOf<String?>(null) }
            var login by remember(generation) { mutableStateOf(false) }
            var openOriginal by rememberSaveable { mutableStateOf<String?>(null) }
            var exportOwner by rememberSaveable { mutableStateOf<String?>(null) }
            var exportGeneration by rememberSaveable { mutableLongStateOf(-1) }
            var exportId by rememberSaveable { mutableStateOf<String?>(null) }
            var exportUri by rememberSaveable { mutableStateOf<String?>(null) }
            var exportMessage by remember { mutableStateOf<String?>(null) }
            val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
                exportUri = uri?.toString()
                if (uri == null) exportId = null
            }
            LaunchedEffect(article, session, exportUri) {
                val target = exportUri ?: return@LaunchedEffect
                val owner = session ?: return@LaunchedEffect
                try {
                    check(owner.accountId == exportOwner && owner.generation == exportGeneration) { "生活账号已切换。" }
                    val asset = article?.originals?.find { it.id == exportId } ?: error("原件已变更。")
                    exportLifeOriginal(app, owner, asset, Uri.parse(target))
                    exportMessage = "原件已保存。"
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { exportMessage = "原件未能完整写入，请重新保存。" }
                exportUri = null
                exportId = null
            }
            LaunchedEffect(generation) {
                if (requested == null) { error = "资料引用格式无效。"; return@LaunchedEffect }
                try {
                    val owner = withContext(Dispatchers.IO) { app.sessions.active() }
                    if (owner == null) { login = true; return@LaunchedEffect }
                    check((openedAccount == null || owner.accountId == openedAccount) &&
                        (openedSubject == null || owner.subjectId == openedSubject)) { "生活账号已切换，请从当前账号重新打开资料。" }
                    openedAccount = owner.accountId
                    openedSubject = owner.subjectId
                    article = readLifeApi(app, owner, "/api/library/items/${requested.id}") { requested.resolve(it.readLifeJson()) }
                    session = owner
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (e: LibraryRevisionChanged) { error = e.message; newerRevision = true }
                catch (e: IllegalStateException) { error = e.message ?: "无法读取生活资料。" }
                catch (_: Exception) { error = "无法读取生活资料，请重新打开。" }
            }
            Surface(Modifier.fillMaxSize()) {
                val original = article?.originals?.find { it.id == openOriginal }
                val owner = session
                if (original != null && owner != null) {
                    Column(Modifier.fillMaxSize()) {
                        exportMessage?.let { Text(it, Modifier.safeDrawingPadding().padding(horizontal = 16.dp)) }
                        LifeOriginalReader(app, owner, original, onExport = {
                            if (exportId == null) {
                                exportOwner = owner.accountId
                                exportGeneration = owner.generation
                                exportId = original.id
                                val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(original.mime) ?: "bin"
                                exporter.launch("生活资料-${original.id}.$ext")
                            }
                        }, onBack = { openOriginal = null })
                    }
                } else if (article != null && owner != null && link != null) {
                    LifeLibraryPage(this@LifeReferenceActivity, owner, link.id, requireNotNull(article), editor,
                        openOriginal = { openOriginal = it }, refresh = { generation++ })
                } else LazyColumn(Modifier.safeDrawingPadding().fillMaxSize(), contentPadding = PaddingValues(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    item { TextButton(onClick = { finish() }) { Text("返回") } }
                    item { Text("生活资料", style = MaterialTheme.typography.labelLarge) }
                    when {
                        login -> item {
                            Text("请登录生活账号后重新打开资料。")
                            Button(onClick = { startActivity(Intent(this@LifeReferenceActivity, LifeWorkspaceActivity::class.java)) }) {
                                Text("打开生活账号")
                            }
                        }
                        error != null -> item {
                            Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
                            if (newerRevision) Button(onClick = { readLatest = true; generation++ }) { Text("打开最新修订") }
                            else if (link != null) TextButton(onClick = { generation++ }) { Text("重新读取") }
                        }
                        article == null -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }

                    }
                }
            }
        } }
    }
}
