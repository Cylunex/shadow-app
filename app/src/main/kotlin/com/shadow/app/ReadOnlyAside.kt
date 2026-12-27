package com.shadow.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.shadow.bot.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

// Deliberately not saveable. Closing the dialog drops all turns and cancels its scope.
@Composable internal fun ReadOnlyAside(read: suspend (AsideRequest) -> AsideResponse, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    var turns by remember { mutableStateOf(emptyList<AsideTurn>()) }
    var branch by remember { mutableStateOf(emptyList<AsideTurn>()) }
    var selection by remember { mutableStateOf("") }
    var page by remember { mutableStateOf<AsideResponse?>(null) }
    var mode by remember { mutableStateOf("") }
    var question by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    fun run(query: AsideRequest) {
        if (busy) return
        busy = true
        error = ""
        scope.launch {
            try {
                val result = read(query)
                if (result.turn != null) {
                    turns = turns + requireNotNull(result.turn)
                    question = ""
                    page = null
                } else {
                    mode = query.mode
                    page = result
                    scroll.scrollTo(0)
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                page = null
                if ((failure as? ApiFailure)?.status == 409) {
                    turns = emptyList()
                    branch = emptyList()
                    selection = ""
                    question = ""
                }
                error = if (failure is ApiFailure) failure.message.orEmpty() else "暂时无法读取，请重试。"
            } finally { busy = false }
        }
    }
    LaunchedEffect(turns.size) { if (turns.isNotEmpty()) scroll.scrollTo(scroll.maxValue) }
    AlertDialog(onDismissRequest = close, title = { Text("只读追问") }, text = {
        Column(Modifier.verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("最多三轮，关闭即清空，不写入主聊天。", style = MaterialTheme.typography.bodySmall)
            Row {
                listOf("original" to "原提问", "evidence" to "依据", "answerPage" to "回答").forEach { (key, title) ->
                    TextButton(enabled = !busy, onClick = { run(AsideRequest(mode = key)) }) { Text(title) }
                }
            }
            page?.let { item ->
                if (mode == "evidence") Text("当时检索或关联的资料，未必全部采纳。")
                if (item.sources.size > 1) item.sources.forEachIndexed { index, id ->
                    TextButton(enabled = !busy, onClick = { run(AsideRequest(mode, sourceId = id)) }) { Text("原话 ${index + 1}") }
                }
                if (item.offset > 0) TextButton(enabled = !busy,
                    onClick = { run(AsideRequest(mode, sourceId = item.sourceId, offset = 0)) }) { Text("从头阅读") }
                if (mode == "answerPage") {
                    var value by remember(item) { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(item.text)) }
                    OutlinedTextField(value, { value = it }, readOnly = true, enabled = !busy)
                    val range = value.selection
                    TextButton(enabled = !busy && turns.isEmpty() && range.length in 1..2000, onClick = {
                        selection = item.text.substring(range.min, range.max)
                    }) { Text("引用选中部分") }
                } else Text(item.text)
                item.next?.let { offset ->
                    TextButton(enabled = !busy, onClick = { run(AsideRequest(mode, sourceId = item.sourceId, offset = offset)) }) { Text("下一段") }
                }
            }
            if (selection.isNotBlank()) TextButton(enabled = !busy && turns.isEmpty(), onClick = { selection = "" }) {
                Text("移除选区 · " + selection.take(80))
            }
            if (branch.isNotEmpty()) {
                Text("上一个分支", style = MaterialTheme.typography.labelLarge)
                branch.forEach { Text(it.question); Text(it.text) }
                Text("当前分支", style = MaterialTheme.typography.labelLarge)
            }
            if (turns.isNotEmpty()) TextButton(enabled = !busy, onClick = {
                branch = turns
                selection = ""
                turns = emptyList()
                question = ""
            }) { Text("保留对照，从原回答另问") }
            if (turns.size < 3) TextButton(enabled = !busy, onClick = {
                question = "仅改写选区或原回答的文字，保留事实和不确定性，不执行任何操作。"
            }) { Text("起草改写") }
            turns.forEach { Text(it.question, color = MaterialTheme.colorScheme.primary); Text(it.text) }
            if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
            if (turns.size < 3) OutlinedTextField(question, { question = it.take(1000) }, enabled = !busy, label = { Text("追问内容") })
        }
    }, confirmButton = {
        if (turns.size < 3) TextButton(enabled = !busy && question.isNotBlank(),
            onClick = { run(AsideRequest(question = question, history = turns, selection = selection.takeIf { it.isNotBlank() })) }) { Text(if (busy) "读取中…" else "追问") }
    }, dismissButton = { TextButton(onClick = close) { Text("关闭") } })
}
