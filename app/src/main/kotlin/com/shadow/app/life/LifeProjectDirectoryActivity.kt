package com.shadow.app.life

import com.shadow.app.ShadowEmptyState
import com.shadow.app.Mark

import com.shadow.app.ShadowSearchBar
import com.shadow.app.ShadowTopAppBar

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import android.text.Html
import android.text.style.URLSpan
import android.text.style.StyleSpan
import android.graphics.Typeface
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontStyle
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.lifecycleScope
import com.shadow.app.BotTheme
import com.shadow.bot.GardenArticle
import com.shadow.bot.GardenPost
import com.shadow.bot.GardenPublic
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal const val LIFE_HOST_PROJECTS="com.shadow.app.life.available_projects"
internal const val LIFE_HOST_PROJECT="com.shadow.app.life.open_project"
internal val lifeHostProjectIds=mapOf("shadow-foliant" to "foliant","shadow-mdc" to "mdc","shadow-novel" to "novel","shadow-life" to "life")
internal data class LifeDirectoryEntry(val id:String,val title:String,val subtitle:String,val state:String,val url:String?,val auth:String)
internal fun lifeDirectory(data:JSONObject):List<LifeDirectoryEntry> {
    require(data.getInt("schema_version")==1 && data.getString("catalog_revision").isNotBlank())
    val entries=data.reviewRows("items").sortedBy { it.getInt("order") }.map { row ->
        val state=row.getString("state")
        val target=row.optJSONObject("target")
        val uri=target?.let { if(it.optString("kind")=="app_link")it.getString("web_fallback_url") else it.getString("url") }
        require(state in setOf("configured","not_configured","disabled") && (state=="configured")==(uri!=null))
        uri?.let{ val address=URI(it); require(address.scheme=="https" && address.host!=null && address.rawUserInfo==null) }
        LifeDirectoryEntry(row.getString("id"),row.getString("title"),row.getString("subtitle"),state,uri,row.getString("auth_hint"))
    }
    require(entries.size<=20 && entries.distinctBy{it.id}.size==entries.size)
    return entries
}
internal fun LifeDirectoryEntry.hostProject(available:List<String>):String? =
    lifeHostProjectIds[id]?.takeIf { state=="configured" && it in available }

internal data class GardenParagraph(val offset:Int,val body:AnnotatedString,val links:List<Pair<String,String>>)
internal fun gardenParagraphs(article:GardenArticle):List<GardenParagraph> {
    val rich=Html.fromHtml(article.html,Html.FROM_HTML_MODE_COMPACT)
    if(rich.isBlank())return libraryParts(article.markdown).map{ GardenParagraph(it.offset,AnnotatedString(it.text),emptyList()) }
    return libraryParts(rich.toString()).map{part->
        val finish=part.offset+part.text.length
        val builder=AnnotatedString.Builder(part.text)
        for(span in rich.getSpans(part.offset,finish,StyleSpan::class.java)){
            val start=maxOf(rich.getSpanStart(span),part.offset)-part.offset
            val end=minOf(rich.getSpanEnd(span),finish)-part.offset
            if(start<end)builder.addStyle(SpanStyle(fontWeight=if(span.style and Typeface.BOLD!=0)FontWeight.Bold else null,
                fontStyle=if(span.style and Typeface.ITALIC!=0)FontStyle.Italic else null),start,end)
        }
        val links=rich.getSpans(part.offset,finish,URLSpan::class.java).mapNotNull{span->
            val start=rich.getSpanStart(span);val end=rich.getSpanEnd(span)
            val url=runCatching{URI(article.source).resolve(span.url)}.getOrNull()
            if(start !in part.offset until finish || end<=start || url==null || url.scheme !in setOf("http","https") ||
                url.host==null || url.rawUserInfo!=null)null else rich.subSequence(start,end).toString() to url.toASCIIString()
        }
        GardenParagraph(part.offset,builder.toAnnotatedString(),links)
    }
}

private data class LifeDirectoryPage(
    val owner: ProductSession? = null,
    val entries: List<LifeDirectoryEntry>? = null,
    val posts: List<GardenPost>? = null,
    val article: GardenArticle? = null,
    val error: String? = null,
)

class LifeProjectDirectoryActivity:ComponentActivity() {
    companion object {
        internal fun intent(c:Context,owner:ProductSession)=Intent(c,LifeProjectDirectoryActivity::class.java)
            .putExtra("owner",owner.accountId).putExtra("subject",owner.subjectId).putExtra("generation",owner.generation)
    }
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState);enableEdgeToEdge();window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val app=application as ShadowApp
        val gateway=intent.getStringExtra(LifeWorkspaceActivity.GATEWAY_SESSION)?.takeIf{callingActivity?.packageName==packageName}
        val available=if(gateway!=null)intent.getStringArrayListExtra(LIFE_HOST_PROJECTS).orEmpty() else emptyList()
        setContent { BotTheme {
            var garden by rememberSaveable { mutableStateOf<String?>(null) }
            var postSlug by rememberSaveable { mutableStateOf<String?>(null) }
            var postId by rememberSaveable { mutableLongStateOf(-1) }
            var origin by rememberSaveable { mutableStateOf<String?>(null) }
            var reload by remember { mutableIntStateOf(0) }
            val gardenId = garden
            val slug = postSlug
            val articleId = postId
            val site = origin
            var identity by remember { mutableIntStateOf(0) }
            WatchLifeBrowseOwner(app) { identity++ }
            var page by remember(identity, gardenId, slug, articleId, site) { mutableStateOf<LifeDirectoryPage?>(null) }
            var loading by remember(identity, gardenId, slug, articleId, site) { mutableStateOf(true) }
            val scope=rememberCoroutineScope()
            fun back(){ when { postSlug!=null->{postSlug=null;postId=-1};garden!=null->{garden=null;origin=null};else->finish() } }
            fun showError(message: String) { page = (page ?: LifeDirectoryPage()).copy(error = message) }
            BackHandler { back() }
            LifecycleResumeEffect(identity, reload, gardenId, slug, articleId, site) {
                val load = lifecycleScope.launch {
                    loading = page == null || page?.error != null
                    var validOwner = false
                    try {
                        val session = withContext(Dispatchers.IO) { app.sessions.active() }
                        check(session != null && session.accountId == intent.getStringExtra("owner") &&
                            session.subjectId == intent.getStringExtra("subject") && session.generation == intent.getLongExtra("generation", -1)) {
                            "当前生活账号已切换，请从生活目录重新打开。"
                        }
                        validOwner = true
                        page = withContext(Dispatchers.IO) {
                            val catalog = readLifeApi(app, session, "/api/project-links") { lifeDirectory(it.readLifeJson()) }
                            if (gardenId == null) return@withContext LifeDirectoryPage(session, catalog)
                            val target = catalog.singleOrNull { it.id == "shadow-garden" && it.id == gardenId && it.state == "configured" }?.url
                            val service = GardenPublic.fromDirectory(target ?: throw NoSuchElementException("这个 Garden 站点已停用。"))
                            if (service.origin != site) throw NoSuchElementException("Garden 站点已变更，请从项目目录重新打开。")
                            val posts = service.list()
                            val result = if (slug == null) LifeDirectoryPage(session, catalog, posts = posts) else {
                                val row = posts.singleOrNull { it.slug == slug && it.id == articleId } ?: throw NoSuchElementException("文章已撤回或编号变更。")
                                LifeDirectoryPage(session, catalog, article = service.read(row))
                            }
                            app.checkLifeAccount(session)
                            result
                        }
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (failure: Exception) {
                        ensureActive()
                        if (!validOwner || failure is NoSuchElementException ||
                            failure is LifeHttpFailure && failure.status in setOf(401, 403, 404, 410)) page = null
                        showError(failure.message ?: "暂时无法读取项目内容。")
                    } finally {
                        if (isActive) loading = false
                    }
                }
                onPauseOrDispose { load.cancel() }
            }
            val currentPage = page
            val directory = currentPage?.entries
            val posts = currentPage?.posts
            val article = currentPage?.article
            Scaffold(containerColor = MaterialTheme.colorScheme.background, topBar = {
                ShadowTopAppBar(title = { Text(when {
                    garden == null -> "关联项目"
                    postSlug != null -> "文章"
                    else -> "Garden 公开文章"
                }) }, navigationIcon = {
                    IconButton(onClick = ::back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回") }
                })
            }) { insets ->
                var query by rememberSaveable(garden){mutableStateOf("")}
                val retained=androidx.compose.runtime.saveable.rememberSaveableStateHolder()
                val paragraphs=remember(article){article?.let(::gardenParagraphs).orEmpty()}
                fun openLink(url:String){
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
                    } catch (_: android.content.ActivityNotFoundException) {
                        showError("当前设备没有可打开链接的应用。")
                    }
                }
                retained.SaveableStateProvider(garden.orEmpty()+"/"+postId) { LazyColumn(
                    Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets), contentPadding = PaddingValues(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    else currentPage?.error?.let { message ->
                        item {
                            JournalError(message) {
                                if (!loading) {
                                    loading = true
                                    reload++
                                }
                            }
                        }
                    }
                    if(garden==null) {
                        if(directory?.isEmpty()==true)item{ShadowEmptyState(Mark.Life, "生活服务尚未配置关联项目。")}
                        items(directory.orEmpty(),key={it.id}){ row->
                            val current=currentPage?.owner
                            com.shadow.app.ShadowCard(padding = 14.dp) {
                                val mark = when (row.id) {
                                    "shadow-foliant" -> Mark.Investment
                                    "shadow-garden", "shadow-novel" -> Mark.Library
                                    else -> Mark.Life
                                }
                                val status = when (row.state) { "disabled" -> "已停用"; "not_configured" -> "未配置"; else -> null }
                                com.shadow.app.ShadowRow(mark, row.title, row.subtitle, titleMaxLines = 3)
                                status?.let { DataCaption(it) }
                                if(row.id=="shadow-garden" && row.url!=null)OutlinedButton(onClick={
                                    origin=GardenPublic.fromDirectory(row.url).origin;garden=row.id
                                }){Text("阅读公开文章")}
                                val project=row.hostProject(available)
                                if(project!=null && gateway!=null && current!=null)OutlinedButton(onClick={
                                    scope.launch { try{
                                        val fresh=readLifeApi(app,current,"/api/project-links"){lifeDirectory(it.readLifeJson())}
                                        check(fresh.singleOrNull{it.id==row.id}==row){"项目目录已变化，请重新读取。"}
                                        val verified=requireNotNull(verifiedLifeCardScope(this@LifeProjectDirectoryActivity,current,gateway)){"当前助手连接与生活账号不一致。"}
                                        setResult(Activity.RESULT_OK,Intent().putExtra(LIFE_HOST_PROJECT,project).putExtra(LifeWorkspaceActivity.GATEWAY_SESSION,gateway)
                                            .putExtra(LifeWorkspaceActivity.CARD_SCOPE,verified));finish()
                                    } catch(c:CancellationException){throw c}catch(e:Exception){showError(e.message?:"无法打开此项目。")} }
                                }){Text("打开宿主中的项目")}
                                else if(row.id in lifeHostProjectIds && row.state=="configured")Text("连接提供该项目的助手后，可打开原生记录。",style=MaterialTheme.typography.bodySmall)
                            }
                        }
                    } else if(postSlug==null && posts!=null){
                        item{ShadowSearchBar(query, { query = it }, "搜索标题或标签")}
                        val filtered=posts.filter{query.isBlank()||it.title.contains(query,true)||it.tags.any{tag->tag.contains(query,true)}}
                        if(filtered.isEmpty())item{ShadowEmptyState(Mark.Library, if(query.isBlank())"还没有公开文章。" else "没有匹配的公开文章。")}
                        items(filtered,key={it.id}){ post->OutlinedCard(onClick={postId=post.id;postSlug=post.slug},modifier=Modifier.fillMaxWidth()){
                            Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                                Text(post.title,style=MaterialTheme.typography.titleMedium);Text((listOf(post.date.take(10))+post.tags).joinToString(" · "),style=MaterialTheme.typography.labelSmall)
                                if(post.summary.isNotBlank())Text(post.summary,maxLines=3)
                            }
                        }}
                    } else article?.let{read->
                        item {
                            Text(read.header.title, style = MaterialTheme.typography.headlineMedium)
                            Text(listOf(read.header.date.take(10), origin.orEmpty()).joinToString(" · "),
                                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        items(paragraphs,key={it.offset}){part->
                            Column {
                                SelectionContainer{Text(part.body,style=MaterialTheme.typography.bodyLarge)}
                                for ((label,url) in part.links) TextButton(onClick={openLink(url)}) { Text("打开链接 · $label") }
                            }
                        }
                        item { TextButton(onClick={
                            openLink(read.source)
                        }){Text("在浏览器查看原文")} }
                    }
                } }
            }
        } }
    }
}
