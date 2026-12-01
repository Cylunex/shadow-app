package com.shadow.app.life

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.shadow.app.BotTheme
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

class LifeFeatureDirectoryActivity:ComponentActivity(){
    companion object {
        internal fun intent(context:Context,owner:ProductSession)=Intent(context,LifeFeatureDirectoryActivity::class.java)
            .putExtra("owner",owner.accountId).putExtra("subject",owner.subjectId).putExtra("generation",owner.generation)
    }
    private var visible by mutableIntStateOf(0)
    override fun onResume(){super.onResume();visible=kotlin.math.abs(visible)+1}
    override fun onPause(){visible=-kotlin.math.abs(visible);super.onPause()}
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState);enableEdgeToEdge();window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val app=application as ShadowApp
        val services=app.assets.open("life-personal-records.json").bufferedReader().use{lifeFeatures(personalGroups(it.readText()))}
        setContent{BotTheme{
            val launch=rememberLifeChildLauncher(this)
            val retained=androidx.compose.runtime.saveable.rememberSaveableStateHolder()
            var owner by remember(visible){mutableStateOf<ProductSession?>(null)}
            var authError by remember(visible){mutableStateOf<String?>(null)}
            LaunchedEffect(visible){
                if(visible<=0)return@LaunchedEffect
                try{
                    val active=withContext(Dispatchers.IO){app.sessions.active()}
                    check(active!=null && active.accountId==intent.getStringExtra("owner") && active.subjectId==intent.getStringExtra("subject")
                        && active.generation==intent.getLongExtra("generation",-1)){"生活账号已经切换，请从当前账号打开全部功能。"}
                    owner=active
                }catch(c:CancellationException){throw c}catch(e:Exception){authError=e.message}
            }
            Surface(Modifier.fillMaxSize()){
                val session=owner
                if(session==null)Column(Modifier.safeDrawingPadding().padding(16.dp)){
                    TextButton(onClick=::finish){Text("返回生活")}
                    if(authError!=null)Text(authError.orEmpty()) else LinearProgressIndicator(Modifier.fillMaxWidth())
                }else retained.SaveableStateProvider(libraryOwnerKey(session,"features")) { FeatureSearch(services,session,::finish,load={term,cursor->
                    readLifeApi(app,session,LifeCollection.Search.path(term,cursor)){LifeCollection.Search.page(it.readLifeJson(),term)}
                },open={route->
                    try{app.checkLifeAccount(session);launch(route)}catch(_:IllegalStateException){authError="生活账号已经切换。";owner=null}
                }) }
            }
        }}
    }
}
@Composable internal fun FeatureSearch(services:List<LifeFeature>,session:ProductSession,back:()->Unit,
    load:suspend (String,String?)->CollectionPage,open:(Intent)->Unit){
    val context=androidx.compose.ui.platform.LocalContext.current
    var input by rememberSaveable {mutableStateOf("")}
    var expanded by rememberSaveable {mutableStateOf("")}
    val query=input.trim()
    val matching=remember(services,query){services.filter{it.matches(query)}}
    var rows by remember(session,query){mutableStateOf(emptyList<CollectionRow>())}
    var after by remember(session,query){mutableStateOf<String?>(null)}
    var next by remember(session,query){mutableStateOf<String?>(null)}
    var error by remember(session,query){mutableStateOf<String?>(null)}
    var busy by remember(session,query){mutableStateOf(query.isNotBlank())}
    var retry by remember(session,query){mutableIntStateOf(0)}
    val visited=remember(session,query){mutableSetOf<String>()}
    LaunchedEffect(session,query,after,retry){
        if(query.isEmpty())return@LaunchedEffect
        busy=true;error=null
        try{
            if(after==null)delay(250)
            val page=load(query,after)
            check(page.next==null || page.next!=after && page.next !in visited){"记录分页未能继续。"}
            rows=(rows+page.rows).distinctBy{it.key};after?.let(visited::add);next=page.next
        }catch(c:CancellationException){throw c}catch(e:Exception){error=e.message?:"记录搜索暂时不可用。"}finally{busy=false}
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding()){
        Row(Modifier.fillMaxWidth().padding(12.dp),horizontalArrangement=Arrangement.spacedBy(12.dp)){
            TextButton(onClick=back){Text("返回生活")};Text("全部功能",style=MaterialTheme.typography.headlineSmall)
        }
        OutlinedTextField(input,{input=it.take(200)},Modifier.fillMaxWidth().padding(horizontal=16.dp),singleLine=true,label={Text("搜索功能或记录")})
        key(query){LazyColumn(contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
            if(query.isNotEmpty()){
                item{Text("业务记录",style=MaterialTheme.typography.titleMedium)}
                items(rows,key={"record/${it.key}"}){r->
                    val navigable=r.library || r.target!=null
                    ListItem(headlineContent={Text(r.title)},supportingContent={Text(r.subtitle,maxLines=2)},
                        modifier=if(!navigable)Modifier else Modifier.clickable{
                            if(r.library)open(LifeReferenceActivity.forAccount(context,r.id,session.accountId,session.subjectId))
                            else r.target?.let{open(LifeDayDetailActivity.intent(context,session,it))}
                        })
                }
                item{when{
                    error!=null->JournalError(error.orEmpty()){retry++}
                    busy->LinearProgressIndicator(Modifier.fillMaxWidth())
                    next!=null->TextButton(onClick={after=next}){Text("更多业务记录")}
                    rows.isEmpty()->Text("没有匹配的记录。")
                }}
                item{Text("功能入口",style=MaterialTheme.typography.titleMedium)}
                if(matching.isEmpty())item{Text("没有匹配的功能。")}
            }
            for((group,entries)in matching.groupBy{it.group}){
                item(key="group/$group"){
                    if(query.isNotEmpty())Text(group,style=MaterialTheme.typography.labelLarge)
                    else ListItem(headlineContent={Text(group)},trailingContent={Text(if(expanded==group)"收起" else "展开")},
                        modifier=Modifier.clickable{expanded=if(expanded==group)"" else group})
                }
                if(query.isNotEmpty() || expanded==group)items(entries,key={it.key}){feature->
                    ListItem(headlineContent={Text(feature.title)},modifier=Modifier.clickable{open(feature.route(context,session,LocalDate.now()))})
                }
            }
        }}
    }
}
