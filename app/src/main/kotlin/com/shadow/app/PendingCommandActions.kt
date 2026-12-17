package com.shadow.app

import androidx.compose.foundation.layout.*
import android.content.ClipData
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import kotlinx.coroutines.launch
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import com.shadow.bot.PendingCommand
import com.shadow.bot.supportedBy

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun PendingCommandActions(
    command: PendingCommand, state: ScreenState, vm: BotViewModel,
    retryLabel: String = "重试", removeLabel: String = "移除记录", retryEnabled: Boolean = true,
) {
    var removing by remember(command.id, command.entryId) { mutableStateOf(false) }
    val enabled = !state.connecting && !state.bot.busy
    Column {
        if (removing) {
            Text("移除后无法在本机重试，也不会撤回已接收的操作。", style = MaterialTheme.typography.bodySmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (command.text.isNotBlank()) {
                    val clipboard = LocalClipboard.current
                    val scope = rememberCoroutineScope()
                    var copied by remember(command.id) { mutableStateOf(false) }
                    TextButton(onClick = {
                        scope.launch {
                            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("待发消息", command.text)))
                            copied = true
                        }
                    }) { Text(if (copied) "已复制" else "复制内容") }
                }
                TextButton(onClick = { removing = false }) { Text("保留记录") }
                TextButton(onClick = { removing = false; vm.removePending(command.id) }, enabled = enabled,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                    Text("确认移除本机记录")
                }
            }
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (command.versionConflict && command.workId == null) Text("原操作已失效，请查看最新状态后重新提交。")
                if (!command.versionConflict) TextButton(onClick = { vm.retry(command.id) }, enabled = enabled && retryEnabled &&
                    !state.bot.needsLogin && command.supportedBy(state.bot.capabilities, state.directGateway)) { Text(retryLabel) }
                TextButton(onClick = { removing = true }, enabled = enabled) { Text(removeLabel) }
            }
        }
    }
}
