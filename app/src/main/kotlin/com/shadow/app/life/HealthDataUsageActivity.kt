package com.shadow.app.life

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.shadow.app.BotTheme

class HealthDataUsageActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { BotTheme { Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("健康数据的使用", style = MaterialTheme.typography.headlineMedium)
                Text("启用 Health Connect 同步后，Shadow 会读取你授权的体重、步数、睡眠和锻炼数据，供生活工作区展示趋势和历史。")
                Text("数据去向", style = MaterialTheme.typography.titleMedium)
                Text("设备上的队列加密保存待上传的记录。同步将它们写入当前登录的生活账号。首次同步读取最近 30 天，之后读取变更。")
                Text("管理访问", style = MaterialTheme.typography.titleMedium)
                Text("可在系统 Health Connect 设置里撤回任一项读取权限。后台同步另外需要后台读取权限。")
                Button(onClick = { finish() }) { Text("完成") }
            }
        } } }
    }
}
