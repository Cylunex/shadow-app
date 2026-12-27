package com.shadow.app

import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.layout.ContentScale

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.shadow.bot.*

internal val BotState.currentBrowserPage: BrowserView?
    get() = browser.view?.takeIf { "browserHandoff" in capabilities && it.entryId == selected }

@Composable internal fun BrowserPageTextAction(page: BrowserView) {
    if (page.text.isBlank()) return
    var open by remember(page.sessionId, page.version) { mutableStateOf(false) }
    IconButton(onClick = { open = true }, modifier = Modifier.semantics { contentDescription = "查看页面文字" }) {
        MarkIcon(Mark.List, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (open) AlertDialog(onDismissRequest = { open = false }, title = { Text("页面文字") }, text = {
        SelectionContainer {
            Text(page.text, Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()), style = MaterialTheme.typography.bodyMedium)
        }
    }, confirmButton = { TextButton(onClick = { open = false }) { Text("完成") } })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun BrowserScreen(state: ScreenState, vm: BotViewModel) {
    val data = state.bot.browser
    val supported = "browserHandoff" in state.bot.capabilities
    val view = state.bot.currentBrowserPage
    val enabled = !state.bot.busy && !state.bot.needsLogin && !state.connecting && !data.loading
    val list = rememberLazyListState()
    LaunchedEffect(view?.sessionId) { list.scrollToItem(0) }
    val refreshEnabled = view == null && supported && enabled
    val browserItems: LazyListScope.() -> Unit = {
        if (!supported) item { Text("当前服务尚未开放手机浏览器接手。") }
        else {
            if (view == null) item {
                Text("手机输入，操作伙伴设备上的浏览器。仅可填写、点击当前网页控件，交回后在原事项继续。", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (data.loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            data.notice?.let { item { Text(it) } }
            if (view == null) data.followupWorkId?.let { id -> item { TextButton(onClick = { vm.openWork(id) }, enabled = enabled) { Text("打开原事项") } } }
            data.error?.let { item {
                Text(it, color = MaterialTheme.colorScheme.error)
                if (view == null) TextButton(onClick = vm::reloadBrowser, enabled = enabled) { Text("重试") }
            } }
            if (view == null && data.loaded && data.error == null && data.sessions.isEmpty()) item {
                ShadowEmptyState(Mark.Assistant, "当前伙伴没有等待接手的页面。")
            }
            if (view == null) items(data.sessions, key = { it.id }) { session ->
                ShadowCard(padding = 16.dp) {
                    Text(session.goal.ifBlank { "等待你接手的网页" }, style = MaterialTheme.typography.titleMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(onClick = { vm.inspectBrowser(session) }, enabled = enabled) { Text("查看并接手") }
                        AssistantAction("打开原事项", { vm.openWork(session.workId) }, enabled = enabled)
                    }
                }
            }
            else {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(view.title.ifBlank { "浏览器页面" }, style = MaterialTheme.typography.titleLarge)
                        Text("控件变化后请重新查看页面。填写内容仅用于本次操作，离开后清除。",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (view.screenshot.isNotBlank()) item {
                    key(view.sessionId, view.version, view.screenshot) {
                        val preview by produceState<Pair<ImageBitmap?, Boolean>>(null to false) {
                            val bitmap = withContext(Dispatchers.Default) {
                                runCatching {
                                    require(view.screenshot.length <= 6_000_000)
                                    val bytes = Base64.decode(view.screenshot, Base64.DEFAULT)
                                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                                }.getOrNull()
                            }
                            value = bitmap to true
                        }
                        val (bitmap, complete) = preview
                        val shape = MaterialTheme.shapes.medium
                        when {
                            bitmap != null -> Box(Modifier.fillMaxWidth().clip(shape).border(shadowCardBorder(), shape)) {
                                Image(bitmap, "读取时的浏览器页面",
                                    Modifier.fillMaxWidth().previewZoom(bitmap), contentScale = ContentScale.FillWidth)
                            }
                            complete -> Text("截图未能显示，可重新查看页面。")
                            else -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                    }
                }
                item { ShadowCard(padding = 16.dp) { BrowserControls(view, enabled, vm) } }
                item {
                    val session = data.sessions.find { it.id == view.sessionId }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        AssistantAction("重新查看页面", { session?.let(vm::inspectBrowser) }, enabled = enabled && session != null)
                        AssistantAction("打开原事项", { vm.openWork(view.workId) }, enabled = enabled)
                    }
                }
            }
        }
    }
    if (view == null) ShadowRefresh(data.loading, vm::reloadBrowser, "刷新接手列表", Modifier.fillMaxSize(), enabled = refreshEnabled) {
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp), content = browserItems)
    } else Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f), state = list, contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp), content = browserItems)
        Surface(color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxWidth()) {
                HorizontalDivider(thickness = .5.dp)
                Text(if (enabled) "现在由你操作 · 手机输入 → 伙伴浏览器" else "正在核对控制权", Modifier.padding(horizontal = 20.dp))
                key(view.sessionId, view.version) {
                    Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                        InlineConfirmation("关闭浏览器页面", "确认关闭页面", enabled = enabled,
                            run = { vm.actBrowser(view, "close") })
                    }
                }
                Button(onClick = { vm.actBrowser(view, "resume") }, enabled = enabled,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) { Text("交回伙伴") }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun BrowserControls(view: BrowserView, enabled: Boolean, vm: BotViewModel) {
    // Intentionally not rememberSaveable: passwords and verification codes must
    // not enter saved instance state, ViewModel drafts or disk persistence.
    var selected by remember(view.sessionId, view.version) { mutableStateOf<String?>(null) }
    var value by remember(view.sessionId, view.version, selected) { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        var choosing by remember(view.sessionId, view.version) { mutableStateOf(false) }
        Box {
            OutlinedButton(onClick = { choosing = true }, enabled = enabled && view.controls.any { !it.disabled }, modifier = Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(view.controls.find { it.ref == selected }?.displayLabel() ?: "选择页面控件",
                        Modifier.weight(1f, fill = false))
                    Icon(Icons.Outlined.ArrowDropDown, contentDescription = null, modifier = Modifier.size(18.dp))
                }
            }
            DropdownMenu(expanded = choosing, onDismissRequest = { choosing = false }) {
                view.controls.forEach { control ->
                    DropdownMenuItem(text = { Text(control.displayLabel() + if (control.disabled) "（不可用）" else "") },
                        enabled = !control.disabled, onClick = { selected = control.ref; choosing = false })
                }
            }
        }
        val keyboardController = LocalSoftwareKeyboardController.current
        view.controls.find { it.ref == selected }?.let { control ->
            val fill = {
                if (enabled) {
                    keyboardController?.hide()
                    val text = value
                    value = ""
                    vm.actBrowser(view, "fill", control.ref, text)
                }
            }
            if (control.fillable) {
                val type = control.type.lowercase()
                val masked = type == "password"
                val keyboard = when (type) {
                    "password" -> KeyboardType.Password
                    "email" -> KeyboardType.Email
                    "tel" -> KeyboardType.Phone
                    "number" -> KeyboardType.Decimal
                    "url" -> KeyboardType.Uri
                    else -> KeyboardType.Text
                }
                ShadowTextField(value, { if (it.length <= 10000) value = it }, enabled = enabled, modifier = Modifier.fillMaxWidth(),
                    label = { Text("填写内容（不保存）") },
                    visualTransformation = if (masked) PasswordVisualTransformation() else VisualTransformation.None,
                    keyboardOptions = KeyboardOptions(keyboardType = keyboard, autoCorrectEnabled = false),
                    singleLine = control.tag.equals("input", ignoreCase = true),
                    imeAction = if (control.tag.equals("input", ignoreCase = true)) ImeAction.Send else ImeAction.Default,
                    keyboardActions = KeyboardActions(onSend = { fill() }))
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val actionPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                OutlinedButton(onClick = { value = ""; vm.actBrowser(view, "click", control.ref) }, enabled = enabled,
                    contentPadding = actionPadding) { Text("点击选中控件") }
                if (control.fillable) Button(onClick = fill,
                    enabled = enabled, contentPadding = actionPadding) { Text("填写选中控件") }
            }
        }
        if (view.controls.isEmpty()) Text("当前可见区域没有可操作控件。")
    }
}

private fun com.shadow.bot.BrowserControl.displayLabel() = label.ifBlank {
    when (tag.lowercase()) {
        "input" -> when (type.lowercase()) {
            "checkbox" -> "复选框"
            "radio" -> "单选项"
            "password" -> "密码输入框"
            "submit", "button", "reset" -> "按钮"
            else -> "输入框"
        }
        "button" -> "按钮"
        "a" -> "链接"
        "select" -> "下拉选项"
        "textarea" -> "多行输入框"
        else -> "页面控件"
    }
}
