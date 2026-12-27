package com.shadow.app.life

import com.shadow.app.ShadowFilterChip

import android.content.Context
import androidx.core.content.edit
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import java.security.MessageDigest

internal enum class HomeSection(val title:String,val legacy:String?,val compactable:Boolean=false) {
    Summary("当天概览","focus"), Entries("快速记录","quick_capture"), Browse("时间线与搜索","records"),
    Meals("当天饮食","meals",true), Money("当天消费","money",true), Body("身体分析","body",true),
    Health("健康总览","health",true), Sleep("睡眠","sleep",true), Activity("当天运动","activity",true),
    Training("训练安排","training"), Agenda("到期账单","agenda"), Travel("当前行程","travel"),
    Capture("采集与回顾","capture_overview"), Items("物品","items"), Plans("生活项目","plans"),
    Library("当天资料","library"), Scale("体脂秤最近读数","scale"), TravelMap("地图与到访","travel_map"),
    Devices("其他数据源","device_sync"), Tools("生活功能",null)
}
internal data class HomeTile(val section:HomeSection,val visible:Boolean,val compact:Boolean=false)
private val defaultVisibleHomeTiles = listOf(
    HomeTile(HomeSection.Summary, visible = true),
    HomeTile(HomeSection.Entries, visible = true),
    HomeTile(HomeSection.Meals, visible = true),
    HomeTile(HomeSection.Money, visible = true, compact = true),
    HomeTile(HomeSection.Health, visible = true, compact = true),
    HomeTile(HomeSection.Agenda, visible = true),
)
private val defaultHomeTiles = defaultVisibleHomeTiles +
    HomeSection.entries.filter { section -> defaultVisibleHomeTiles.none { it.section == section } }
        .map { HomeTile(it, visible = false) }

internal class LifeHomeLayout(context:Context,account:String,subject:String) {
    private val prefs=context.getSharedPreferences("life_home_layout",Context.MODE_PRIVATE)
    private val key=MessageDigest.getInstance("SHA-256").digest(JSONArray(listOf(account,subject)).toString().toByteArray())
        .joinToString(""){"%02x".format(it)}
    fun read():List<HomeTile> {
        val stored=prefs.getString(key,null).orEmpty().split(',').mapNotNull{token->
            val section=HomeSection.entries.find{it.name==token.trimStart('-','~')} ?: return@mapNotNull null
            HomeTile(section,!token.startsWith("-"),section.compactable && '~' in token)
        }.distinctBy(HomeTile::section)
        return stored + defaultHomeTiles.filter { tile -> stored.none { it.section == tile.section } }
    }
    fun save(tiles:List<HomeTile>){
        require(tiles.map{it.section}.toSet()==HomeSection.entries.toSet() && tiles.size==HomeSection.entries.size)
        val layout = tiles.joinToString(",") {
            (if (it.visible) "" else "-") + (if (it.compact && it.section.compactable) "~" else "") + it.section.name
        }
        prefs.edit { putString(key, layout) }
    }
    fun applyLegacy(cards:String?,compact:String?,replace:Boolean=false):Boolean {
        if(cards==null && compact==null || !replace && prefs.contains(key))return false
        val compactKeys=compact.orEmpty().split(',').toSet()
        val shown=cards?.split(',')?.mapNotNull{k->HomeSection.entries.find{it.legacy==k}}?.distinct()
        val sections=shown.orEmpty()+HomeSection.entries.filter{it !in shown.orEmpty()}
        save(sections.map{HomeTile(it,shown==null || it in shown || it.legacy==null,it.compactable && it.legacy in compactKeys)})
        return true
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun HomeLayoutEditor(tiles:List<HomeTile>, update:(List<HomeTile>)->Unit, close:()->Unit) {
    ModalBottomSheet(onDismissRequest = close) {
        Text("自定义生活首页",Modifier.padding(horizontal=16.dp),style=MaterialTheme.typography.titleLarge)
        LazyColumn(Modifier.weight(1f,fill=false)) {
            itemsIndexed(tiles,key={ _,tile -> tile.section.name }) { index,tile ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(tile.section.title, style = MaterialTheme.typography.titleSmall)
                        if(tile.section.compactable) ShadowFilterChip(selected=tile.compact,onClick={
                            update(tiles.toMutableList().apply { set(index,tile.copy(compact=!tile.compact)) })
                        }, label = { Text("紧凑") }, compact = true)
                    }
                    fun move(delta:Int) { update(tiles.toMutableList().apply { add(index+delta,removeAt(index)) }) }
                    IconButton(onClick = { move(-1) }, enabled = index > 0) { Icon(Icons.Outlined.KeyboardArrowUp, "上移${tile.section.title}") }
                    IconButton(onClick = { move(1) }, enabled = index < tiles.lastIndex) { Icon(Icons.Outlined.KeyboardArrowDown, "下移${tile.section.title}") }
                    Switch(checked = tile.visible, modifier = Modifier.semantics { contentDescription = "显示${tile.section.title}" }, onCheckedChange = { visible ->
                        update(tiles.toMutableList().apply { set(index,tile.copy(visible=visible)) })
                    })
                }
            }
        }
        TextButton(onClick=close,modifier=Modifier.align(Alignment.End).padding(12.dp)) { Text("完成") }
    }
}
