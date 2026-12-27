package com.shadow.app.life

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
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
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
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

class LifeReferenceActivity : ComponentActivity() {
    companion object {
        private const val EXPECTED_ACCOUNT = "com.shadow.app.life.REFERENCE_ACCOUNT"

        fun forAccount(context: Context, itemId: String, accountId: String, subjectId: String? = null, revision: Long? = null, page: Int? = null): Intent {
            require(accountId.isNotBlank())
            require(page == null || (page > 0 && revision != null))
            val uri = Uri.Builder().scheme("shadow").authority("life").appendPath("library").appendPath(itemId)
                .apply { revision?.let { appendQueryParameter("revision", it.toString()) } }.build()
            require(LifeLibraryLink.parse(uri) != null)
            return Intent(context, LifeReferenceActivity::class.java).setAction(Intent.ACTION_VIEW).setData(uri)
                .putExtra(EXPECTED_ACCOUNT, accountId).putExtra("subject", subjectId).putExtra("pdfPage",page ?: 0)
        }
    }

    private val originals by viewModels<OriginalCache>()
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
            var newerRevision by remember { mutableStateOf(false) }
            var article by remember { mutableStateOf<LifeArticle?>(null) }
            var session by remember { mutableStateOf<ProductSession?>(null) }
            var error by remember { mutableStateOf<String?>(null) }
            var login by remember { mutableStateOf(false) }
            var openOriginal by rememberSaveable { mutableStateOf<String?>(null) }
            var initialPage by rememberSaveable { mutableIntStateOf(1) }
            var originalRevision by rememberSaveable { mutableLongStateOf(-1) }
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
                    check(article?.revision == originalRevision) { "原件修订已变化。" }
                    exportLifeOriginal(app, owner, asset, target.toUri(), originals)
                    exportMessage = "原件已保存。"
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { exportMessage = "原件未能完整写入，请重新保存。" }
                exportUri = null
                exportId = null
            }
            LaunchedEffect(generation) {
                if (requested == null) { error = "资料引用格式无效。"; return@LaunchedEffect }
                try {
                    error = null; login = false; newerRevision = false
                    val owner = withContext(Dispatchers.IO) { app.sessions.active() }
                    if (owner == null) {
                        article = null; session = null; login = true
                        return@LaunchedEffect
                    }
                    val previous = session
                    if (previous != null && !owner.matchesInboxOwner(previous)) {
                        article = null; session = null; openOriginal = null
                    }
                    check((openedAccount == null || owner.accountId == openedAccount) &&
                        (openedSubject == null || owner.subjectId == openedSubject)) { "生活账号已切换，请从当前账号重新打开资料。" }
                    openedAccount = owner.accountId
                    openedSubject = owner.subjectId
                    article = readLifeApi(app, owner, "/api/library/items/${requested.id}") { requested.resolve(it.readLifeJson()) }
                    session = owner
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (e: LibraryRevisionChanged) { article = null; error = e.message; newerRevision = true }
                catch (e: IllegalStateException) {
                    if (!e.isTemporaryLifeReadFailure()) {
                        article = null; session = null; openOriginal = null
                    }
                    error = e.message ?: "无法读取生活资料。"
                }
                catch (_: Exception) { error = "无法读取生活资料，请重新打开。" }
            }
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                val original = article?.takeIf { it.revision == originalRevision }?.originals?.find { it.id == openOriginal }
                val owner = session
                val recordKey = if (owner != null && link != null) libraryOwnerKey(owner, link.id) else null
                val pages = key(recordKey, article?.revision) { rememberSaveableStateHolder() }
                if (original != null && owner != null) {
                    androidx.activity.compose.BackHandler { openOriginal = null }
                    Column(Modifier.fillMaxSize()) {
                        exportMessage?.let { Text(it, Modifier.safeDrawingPadding().padding(horizontal = 16.dp)) }
                        LifeOriginalReader(app, owner, original, originals, onExport = {
                            if (exportId == null) {
                                exportOwner = owner.accountId
                                exportGeneration = owner.generation
                                exportId = original.id
                                val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(original.mime) ?: "bin"
                                exporter.launch("生活资料-${original.id}.$ext")
                            }
                        }, onBack = { openOriginal = null }, initialPage = initialPage,
                            onReadPage = { action, page, count ->
                                val current = requireNotNull(article)
                                editor.bind(libraryOwnerKey(owner,requireNotNull(link).id))
                                editor.change(LibraryEdit(action,current.revision,pdf = LibraryPdfPlace(original.id,page),pages = count))
                                openOriginal = null
                            })
                    }
                } else if (article != null && owner != null && link != null) {
                    pages.SaveableStateProvider("article") {
                        LifeLibraryPage(this@LifeReferenceActivity, owner, link.id, requireNotNull(article), editor,
                            openOriginal = { asset, page ->
                                originalRevision = requireNotNull(article).revision
                                initialPage = page
                                openOriginal = asset
                            },
                            reportPage = intent.getIntExtra("pdfPage", 0)
                                .takeIf { it > 0 && !readLatest && link.revision == article?.revision },
                            refresh = { generation++ })
                    }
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
