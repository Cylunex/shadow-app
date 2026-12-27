package com.shadow.app.life

import com.shadow.app.previewPan
import com.shadow.app.ShadowCard
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize

import com.shadow.app.ShadowTopAppBar

import com.shadow.app.ShadowEmptyState
import com.shadow.app.Mark

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.core.graphics.createBitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.shadow.app.BotTheme
import com.shadow.app.recordAmountText
import com.shadow.bot.ResourceRef
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.math.roundToInt

internal fun amountEvidenceRows(body:JSONObject,parent:String,id:String?):List<JSONObject> {
    val rows=body.diningRows("items")
    if(id!=null) require(body.diningText("record_id")==parent && rows.singleOrNull()?.diningText("id")==id) { "这条金额依据已不可用。" }
    val sources=body.diningRows("sources").associateBy { it.getString("id") }
    rows.forEach { row ->
        val source=requireNotNull(sources[row.getString("source_id")]) { "金额依据的来源不一致。" }
        require(row.isNull("asset_version_id") || row.getString("asset_version_id")==source.diningText("asset_version_id")) { "金额依据的原件不一致。" }
    }
    return rows
}

class LifeAmountEvidenceActivity : ComponentActivity() {
    companion object {
        internal fun intent(context:Context,owner:ProductSession,record:String,id:String?=null):Intent {
            val valid=Regex("[a-z][a-z0-9_]{7,127}")
            require(valid.matches(record) && (id==null || id!=record && valid.matches(id)))
            return Intent(context,LifeAmountEvidenceActivity::class.java).putExtra("owner",owner.accountId).putExtra("subject",owner.subjectId)
                .putExtra("generation",owner.generation).putExtra("record",record).putExtra("id",id)
        }
    }
    private var revision by mutableIntStateOf(0)
    override fun onResume(){super.onResume();revision++}
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState);enableEdgeToEdge();window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val app=application as ShadowApp
        val parent=requireNotNull(intent.getStringExtra("record"));val id=intent.getStringExtra("id")
        setContent { BotTheme {
            val launch=rememberLifeChildLauncher(this)
            var owner by remember { mutableStateOf<ProductSession?>(null) }
            var rows by remember { mutableStateOf<List<JSONObject>?>(null) }
            var failure by remember { mutableStateOf<String?>(null) }
            var loading by remember { mutableStateOf(true) }
            WatchLifeBrowseOwner(app) {
                owner = null
                rows = null
                failure = null
                loading = true
                revision++
            }
            LaunchedEffect(revision) {
                loading = rows == null || failure != null
                try {
                    val active = withContext(Dispatchers.IO) { app.sessions.active() }
                    if (active == null || active.accountId != intent.getStringExtra("owner") ||
                        active.subjectId != intent.getStringExtra("subject") || active.generation != intent.getLongExtra("generation", -1)) {
                        owner = null
                        rows = null
                        error("生活账号已切换。")
                    }
                    val path="/api/life/amount-evidence?record_id="+parent+(id?.let{"&id=$it"} ?: "")
                    rows=readLifeApi(app,active,path){amountEvidenceRows(it.readLifeJson(),parent,id)}
                    owner = active
                    failure = null
                } catch (cancel: CancellationException) { throw cancel }
                catch (e: Exception) {
                    if (e is LifeHttpFailure && e.status in setOf(401, 403, 404, 410)) {
                        owner = null
                        rows = null
                    }
                    failure = e.message ?: "无法读取金额依据。"
                } finally {
                    if (isActive) loading = false
                }
            }
            val scroll = TopAppBarDefaults.pinnedScrollBehavior()
            Scaffold(Modifier.nestedScroll(scroll.nestedScrollConnection), topBar = {
                ShadowTopAppBar(title = { Text("金额依据") }, navigationIcon = {
                    IconButton(onClick = ::finish) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回") }
                }, scrollBehavior = scroll)
            }) { pad ->
                LazyColumn(Modifier.padding(pad),contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
                    if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    else failure?.let { message ->
                        item {
                            JournalError(message) {
                                if (!loading) {
                                    loading = true
                                    revision++
                                }
                            }
                        }
                    }
                    if(rows?.isEmpty()==true)item{ShadowEmptyState(Mark.Money, "这笔消费没有可核对的金额依据。")}
                    val active=owner ?: return@LazyColumn
                    items(rows.orEmpty()){row->
                        ShadowCard(padding = 14.dp) {
                            Text((mapOf("paid" to "实付","discount" to "优惠","delivery" to "配送费")[row.diningText("field")] ?: "金额")+"　"+
                                recordAmountText(row.getString("amount"), row.diningText("currency")),
                                style=MaterialTheme.typography.titleMedium)
                            row.diningText("quote").takeIf(String::isNotEmpty)?.let{Text(it)}
                            if(!row.isNull("page")) Text("原件第 ${row.getInt("page")} 页")
                            (row.opt("id") as? String)?.let { key->
                                if(id==null) TextButton(onClick={launch(intent(this@LifeAmountEvidenceActivity,active,parent,key))}){Text("打开这条依据")}
                                LifeRecordDiscussion(this@LifeAmountEvidenceActivity,active,ResourceRef("life.amount_evidence",key,parentId=parent))
                            }
                            (row.opt("asset_version_id") as? String)?.let{asset->AmountOriginal(app,active,asset,row)}
                        }
                    }
                }
            }
        }}
    }
}
private fun renderEvidence(file:OriginalFile,page:Int):Bitmap {
    val opts=BitmapFactory.Options().apply{inJustDecodeBounds=true}
    BitmapFactory.decodeFileDescriptor(file.contents.fd,null,opts)
    file.rewind()
    if(opts.outWidth>0 && opts.outHeight>0){
        var sample=1
        while(maxOf(opts.outWidth,opts.outHeight)/sample>2048) sample*=2
        return requireNotNull(BitmapFactory.decodeFileDescriptor(file.contents.fd,null,BitmapFactory.Options().apply { inSampleSize=sample }))
    }
    PdfRenderer(ParcelFileDescriptor.dup(file.contents.fd)).use{pdf->
        require(page in 1..pdf.pageCount){"来源页码已失效。"}
        pdf.openPage(page-1).use{p->
            val scale=1600f/maxOf(p.width,p.height).coerceAtLeast(1)
            return createBitmap((p.width * scale).roundToInt().coerceAtLeast(1), (p.height * scale).roundToInt().coerceAtLeast(1))
                .also{it.eraseColor(Color.WHITE);p.render(it,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)}
        }
    }
}
@Composable private fun AmountOriginal(app:ShadowApp,owner:ProductSession,asset:String,row:JSONObject){
    var show by rememberSaveable(asset){mutableStateOf(false)}
    OutlinedButton(onClick={show=!show}){Text(if(show)"收起原件" else "查看原件与选区")}
    if(!show)return
    var bitmap by remember(asset,row){mutableStateOf<Bitmap?>(null)}
    var issue by remember(asset,row){mutableStateOf<String?>(null)}
    LaunchedEffect(asset,row){try {bitmap=useLifeOriginal(app,owner,asset,64L*1024*1024){renderEvidence(it,row.optInt("page",1))}}
        catch(cancel:CancellationException){throw cancel}catch(_:Exception){issue="无法读取或预览此原件。"}}
    issue?.let{Text(it)}
    val image = bitmap ?: run {
        if (issue == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    val outline = MaterialTheme.colorScheme.error
    var zoom by remember(image) { mutableFloatStateOf(1f) }
    var pan by remember(image) { mutableStateOf(Offset.Zero) }
    var viewport by remember(image) { mutableStateOf(IntSize.Zero) }
    val gestures = rememberTransformableState { centroid, factor, movement, _ ->
        val next = (zoom * factor).coerceIn(1f, 6f)
        pan = pan.previewPan(centroid, movement, viewport.width.toFloat(), viewport.height.toFloat(), zoom, next)
        zoom = next
    }
    Box(Modifier.fillMaxWidth().aspectRatio(image.width.toFloat() / image.height).clipToBounds()
        .onSizeChanged { viewport = it }.transformable(gestures, canPan = { zoom > 1f })) {
        Box(Modifier.fillMaxSize().graphicsLayer{scaleX=zoom;scaleY=zoom;translationX=pan.x;translationY=pan.y}){
            Image(image.asImageBitmap(),"金额来源原件",modifier=Modifier.fillMaxSize())
            row.optJSONObject("region")?.let{r->
                val w=r.getInt("image_width");val h=r.getInt("image_height")
                if(w>0 && h>0)Canvas(Modifier.fillMaxSize()){
                    val sx=size.width/w;val sy=size.height/h
                    val origin = Offset(r.getInt("x") * sx, r.getInt("y") * sy)
                    val region = Size(r.getInt("width") * sx, r.getInt("height") * sy)
                    drawRect(outline.copy(alpha = .14f), origin, region)
                    drawRect(outline, origin, region, style = Stroke(2.dp.toPx()))
                }
            }
        }
    }
}
