package com.shadow.app.life

import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import com.shadow.app.Mark
import com.shadow.app.ShadowCard
import com.shadow.app.ShadowRow

import com.shadow.app.ShadowTextField

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class LifeHomeHealthSettingsActivity:ComponentActivity(){
    companion object{
        internal fun intent(context:Context,owner:ProductSession,metric:String?=null,unit:String?=null)=Intent(context,LifeHomeHealthSettingsActivity::class.java)
            .putExtra("owner",owner.accountId).putExtra("subject",owner.subjectId).putExtra("generation",owner.generation)
            .putExtra("metric",metric).putExtra("unit",unit)
    }
    private var visit by mutableIntStateOf(0)
    override fun onResume(){super.onResume();visit++}
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState);enableEdgeToEdge();window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val app=application as ShadowApp
        setContent{BotTheme{
            var store by remember{mutableStateOf<HomeHealthPreferences?>(null)}
            var setting by remember{mutableStateOf<HomeHealthSettings?>(null)}
            var choice by rememberSaveable{mutableStateOf(intent.getStringExtra("metric"))}
            var error by remember{mutableStateOf<String?>(null)}
            var saving by remember{mutableStateOf(false)}
            val scope=rememberCoroutineScope()
            WatchLifeBrowseOwner(app) {
                store = null
                setting = null
                visit++
            }
            LaunchedEffect(visit){if(visit<=0)return@LaunchedEffect
                try{
                    error = null
                    val session=withContext(Dispatchers.IO){app.sessions.active()}
                    check(session!=null && session.accountId==intent.getStringExtra("owner") && session.subjectId==intent.getStringExtra("subject") && session.generation==intent.getLongExtra("generation",-1)){"生活账号已变化，请重新打开设置。"}
                    val prefs=HomeHealthPreferences(app,session)
                    val data=withContext(Dispatchers.IO) { prefs.read().also { app.checkLifeAccount(session) } }
                    setting=data;store=prefs
                }catch(c:CancellationException){throw c}catch(e:Exception){store = null; setting = null; error=e.message ?: "无法读取健康展示偏好。"}
            }
            var dirty by remember(choice, store != null) { mutableStateOf(false) }
            val back = com.shadow.app.rememberDraftBack(store != null && dirty, saving) {
                if (choice != null) choice = null else finish()
            }
            androidx.activity.compose.BackHandler(choice != null, back)
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(16.dp)){
                LifePageHeading("健康指标与参考目标", back)
                error?.let { JournalError(it) { visit++ } }
                val data=setting;val prefs=store
                if(data==null || prefs==null){if(error==null)LinearProgressIndicator(Modifier.fillMaxWidth())}
                else key(choice){
                    val metric=choice
                    if(metric==null){
                        var custom by rememberSaveable{mutableStateOf("")}
                        val all=(bodyMetrics.keys+homeMetricUnits.keys+data.hidden+data.custom.keys).distinct()
                        LazyColumn(verticalArrangement=Arrangement.spacedBy(6.dp)){
                            items(all, key = { it }) { metricKey ->
                                val hidden = metricKey in data.hidden
                                val mark = if (hidden) Mark.More else Mark.Health
                                ShadowCard(padding = 8.dp) {
                                    ShadowRow(mark, homeMetricLabel(metricKey), status = if (hidden) "已隐藏" else "显示",
                                        titleMaxLines = 2, open = { choice = metricKey })
                                }
                            }
                            item{ShadowTextField(custom,{custom=it},Modifier.fillMaxWidth(),label={Text("其他指标编号")},singleLine=true)
                                TextButton(onClick={choice=custom.trim()},enabled=HomeHealthPreferences.metric.matches(custom.trim())){Text("设置此指标")}}
                        }
                    }else{
                        val base=data.reference(metric);val own=data.custom[metric]
                        val initialVisible = metric !in data.hidden
                        val initialLow = own?.low?.toString().orEmpty()
                        val initialHigh = own?.high?.toString().orEmpty()
                        val initialUnit = own?.unit ?: intent.getStringExtra("unit").takeIf { intent.getStringExtra("metric") == metric }
                            ?: base?.unit ?: homeMetricUnits[metric].orEmpty()
                        var visible by rememberSaveable { mutableStateOf(initialVisible) }
                        var low by rememberSaveable { mutableStateOf(initialLow) }
                        var high by rememberSaveable { mutableStateOf(initialHigh) }
                        var unit by rememberSaveable { mutableStateOf(initialUnit) }
                        SideEffect { dirty = visible != initialVisible || low != initialLow || high != initialHigh || unit != initialUnit }
                        val goal=metric in homeGoals
                        LazyColumn(verticalArrangement=Arrangement.spacedBy(8.dp)){
                            item{Text(homeMetricLabel(metric),style=MaterialTheme.typography.titleLarge)}
                            item{Row{Checkbox(visible,{visible=it});Text("在健康概览与趋势列表中显示",Modifier.padding(top=12.dp))}}
                            base?.let { range -> item {
                                ShadowCard(padding = 14.dp) {
                                    Text("当前参考 · " + range.description(), style = MaterialTheme.typography.titleMedium)
                                    data.scale(metric)?.let { HealthStatusLegend(it.labels()) }
                                }
                            } }
                            item{ShadowTextField(low,{low=it},Modifier.fillMaxWidth(),label={Text(if(goal)"个人目标" else "下限（可留空）")},singleLine=true, imeAction=ImeAction.Next,
                                keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal))}
                            if(!goal)item{ShadowTextField(high,{high=it},Modifier.fillMaxWidth(),label={Text("上限（可留空）")},singleLine=true, imeAction=ImeAction.Next,
                                keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal))}
                            item{ShadowTextField(unit,{unit=it},Modifier.fillMaxWidth(),label={Text("原记录使用的单位")},singleLine=true)}
                            item{
                                fun apply(range:HomeHealthRange?){
                                    if(saving)return
                                    saving=true
                                    scope.launch{try{
                                        val revised=withContext(Dispatchers.IO){prefs.update(metric,data,visible,range)}
                                        setting=revised;error=null;choice=null
                                    }catch(c:CancellationException){throw c}catch(e:Exception){error=e.message}finally{saving=false}}
                                }
                                Button(onClick={try{
                                    val lower=low.trim().takeIf(String::isNotBlank)?.toDouble()
                                    val upper=if(goal)null else high.trim().takeIf(String::isNotBlank)?.toDouble()
                                    apply(if(lower==null && upper==null)null else HomeHealthRange(lower,upper,unit.trim(),if(goal)"自定目标" else "自定参考"))
                                }catch(_:Exception){error="请检查数字、上下限与单位。"}},enabled=!saving){Text("保存")}
                                TextButton(onClick={apply(null)},enabled=!saving){Text("恢复默认参考")}
                            }
                        }
                    }
                }
            }
        }}
    }
}
