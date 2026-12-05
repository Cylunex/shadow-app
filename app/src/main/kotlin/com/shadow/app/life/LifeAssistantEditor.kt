package com.shadow.app.life

import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import com.shadow.app.ShadowDateField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType

import com.shadow.app.ShadowTextField
import com.shadow.app.ShadowSearchBar

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject

@Composable
internal fun AssistantEditor(m:LifeAssistantModel) {
    val f=m.form?:return
    val s=m.submission
    if(!m.known){LinearProgressIndicator(Modifier.fillMaxWidth());return}
    if(s!=null){
        Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text(if(m.verified)"已保存并核对助手资料" else s.message,style=MaterialTheme.typography.titleMedium)
            if(s.conflict)Text("记录版本或任务租约已变更，请读取最新资料。")
            if(m.verified || s.conflict || s.canCorrect)Button(onClick=m::cancelForm,enabled=!m.busy){Text("返回最新记录")}
            else OutlinedButton(onClick=m::retrySave,enabled=!m.busy){Text("核对原提交")}
        };return
    }
    Column(verticalArrangement=Arrangement.spacedBy(10.dp)){
        Text(if(f.has("id"))"编辑${assistantSections[m.section]}" else "新建${assistantSections[m.section]}",style=MaterialTheme.typography.titleLarge)
        ImportChoice("适用场景",f.getString("scope"),assistantScopes){m.field("scope",it)}
        when(m.section){
            "intentions" -> {
                AssistantEnum(m,f,"kind","意向类型",listOf("preference","constraint","goal"))
                AssistantField(m,f,"statement","我的目标、偏好或约束",2000)
                AssistantEnum(m,f,"category","所属类别",listOf("other","dietary","time_budget","travel","budget","goal"))
                if(f.optString("category")=="time_budget" || f.has("minutes"))AssistantField(m,f,"minutes","时间上限（分钟）",4)
                if(f.optString("category")=="budget" || f.has("amount") || f.has("currency")){
                    AssistantField(m,f,"amount","预算金额",25,next=true);AssistantField(m,f,"currency","币种，例如 CNY",3)
                }
                AssistantField(m,f,"valid_from","生效日期（选填）",10)
                AssistantField(m,f,"valid_to_exclusive","失效日期（自该日起）",10)
                if(f.optString("kind")=="goal" || f.has("goal_outcome")){
                    ImportChoice("目标结果",f.optString("goal_outcome"),mapOf("" to "尚未报告","completed" to "已完成","not_done" to "未完成")){
                        m.field("goal_outcome",if(it.isBlank())JSONObject.NULL else it)
                    }
                }
                f.optJSONObject("project_ref")?.let{Text("关联生活项目  ${it.getString("id")} · 版本 ${it.getInt("revision")}") }
                AssistantEnum(m,f,"state","状态",listOf("active","archived"))
            }
            "tasks" -> {
                AssistantField(m,f,"title","任务名称",300);AssistantEnum(m,f,"state","任务状态",listOf("open","running","waiting","completed","cancelled"))
                AssistantField(m,f,"current_step","当前步骤",1000);AssistantField(m,f,"next_step","下一步",1000)
                var missing by rememberSaveable(f.optString("id")){mutableStateOf(f.importStrings("missing").joinToString("\n"))}
                ShadowTextField(missing,{v->if(v.length<=6000){missing=v;m.field("missing",JSONArray(v.lines().map(String::trim).filter(String::isNotEmpty))) }},
                    Modifier.fillMaxWidth(),label={Text("缺少的材料（每行一项）")})
                AssistantEvidence(m,f)
            }
            "learning" -> {
                AssistantEnum(m,f,"kind","经验类型",listOf("observation","workflow_experience"))
                AssistantField(m,f,"statement","观察或做事经验",2000)
                AssistantField(m,f,"environment","适用环境",200,next=true);AssistantField(m,f,"workflow_revision","流程版本",200)
                AssistantEnum(m,f,"outcome","实际结果",listOf("observed","succeeded","failed"))
                AssistantField(m,f,"limitations","适用限制",1000);AssistantField(m,f,"valid_to_exclusive","失效日期（选填）",10)
                AssistantEvidence(m,f)
                AssistantEnum(m,f,"state","状态",listOf("active","archived"))
            }
        }
        if(f.has("id"))AssistantField(m,f,"reason","更改原因",500)
        Button(onClick=m::save,enabled=!m.busy){Text("保存${assistantSections[m.section]}")}
        TextButton(onClick=m::cancelForm,enabled=!m.busy){Text("返回列表")}
    }
}
@Composable private fun AssistantField(m:LifeAssistantModel,f:JSONObject,k:String,label:String,max:Int,next:Boolean=false) {
    val value = f.importText(k).orEmpty()
    val change: (String) -> Unit = { if (it.length <= max) m.field(k, it.takeIf(String::isNotEmpty)) }
    if (k in setOf("valid_from", "valid_to_exclusive")) ShadowDateField(value, label, !m.busy, change = change)
    else ShadowTextField(value, change, Modifier.fillMaxWidth(), label = { Text(label) },
        enabled = !m.busy, singleLine = k in setOf("title", "minutes", "amount", "currency", "environment", "workflow_revision"),
        imeAction = if (next) ImeAction.Next else ImeAction.Unspecified,
        keyboardOptions = KeyboardOptions(keyboardType = when (k) {
            "minutes" -> KeyboardType.Number
            "amount" -> KeyboardType.Decimal
            else -> KeyboardType.Text
        }, capitalization = if (k == "currency") KeyboardCapitalization.Characters else KeyboardCapitalization.Unspecified))
}
@Composable private fun AssistantEnum(m:LifeAssistantModel,f:JSONObject,k:String,label:String,choices:List<String>) {
    ImportChoice(label,f.optString(k),choices.associateWith{assistantLabels[it]?:it}){m.field(k,it)}
}
@Composable private fun AssistantEvidence(m:LifeAssistantModel,f:JSONObject) {
    var query by rememberSaveable{mutableStateOf("")}
    var execution by rememberSaveable{mutableStateOf("")}
    Text("依据与执行回执",style=MaterialTheme.typography.titleMedium)
    val refs=f.children("object_refs")
    refs.forEach { r->
        Text("来源  ${r.getString("kind")} · ${r.getString("id")} · 版本 ${r.getInt("revision")}")
        TextButton(onClick={m.field("object_refs",JSONArray(refs.filterNot{it===r}))}){Text("移除这条依据")}
    }
    ShadowSearchBar(query, { query = it.take(200) }, "查找已有的生活记录作为依据",
        submitEnabled = query.isNotBlank() && !m.busy, onSubmit = { m.search(query) })
    m.evidence.forEach { node->
        val ref=node.getJSONObject("ref");val has=refs.any { it.getString("kind")==ref.getString("kind") && it.getString("id")==ref.getString("id") }
        OutlinedButton(onClick={m.field("object_refs",JSONArray(refs+ref))},enabled=!has && refs.size<20){Text(node.getString("title"))}
    }
    val ids=f.importStrings("operation_ids")
    ids.forEach{id->Text("执行回执  $id");TextButton(onClick={m.field("operation_ids",JSONArray(ids.filterNot{it==id}))}){Text("移除这份回执")}}
    ShadowTextField(execution,{execution=it.take(128)},Modifier.fillMaxWidth(),label={Text("已提交的执行编号")},singleLine=true)
    TextButton(onClick={m.addOperation(execution)},enabled=execution.isNotBlank() && !m.busy && ids.size<30){Text("核对并添加回执")}
}
