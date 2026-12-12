package com.shadow.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.shadow.app.life.DataCaption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val homeNameFile = "home-name"

@Composable internal fun homeName(): String {
    val context = LocalContext.current.applicationContext
    val value by produceState("", context) {
        value = withContext(Dispatchers.IO) {
            runCatching { SecureStateStore(context).readPrivate(homeNameFile).orEmpty() }.getOrDefault("")
        }
    }
    return value
}

@Composable internal fun HomeNameSetting() {
    val context = LocalContext.current.applicationContext
    val saved = homeName()
    var updated by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf(false) }
    val name = updated ?: saved
    ShadowRow(Mark.Profile, "首页称呼", name.ifEmpty { "未设置" }, open = { editing = true })
    if (!editing) return
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf(name) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = { if (!busy) editing = false }, title = { Text("首页称呼") }, text = {
        Column {
            ShadowTextField(input, { if (it.codePointCount(0, it.length) <= 24) input = it },
                label = { Text("怎么称呼你") }, singleLine = true, modifier = Modifier.fillMaxWidth(), enabled = !busy)
            DataCaption("仅在这台设备的概览页显示，留空可清除。")
            if (failed) Text("未能保存称呼，请重试。", color = MaterialTheme.colorScheme.error)
        }
    }, confirmButton = {
        TextButton(enabled = !busy, onClick = {
            val value = input.trim()
            busy = true
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching { SecureStateStore(context).writePrivate(homeNameFile, value) }
                }
                busy = false
                failed = result.isFailure
                if (result.isSuccess) { updated = value; editing = false }
            }
        }) { Text("保存称呼") }
    }, dismissButton = { TextButton(enabled = !busy, onClick = { editing = false }) { Text("取消") } })
}
