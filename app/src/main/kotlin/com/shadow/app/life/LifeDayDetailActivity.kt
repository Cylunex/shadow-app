package com.shadow.app.life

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
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.shadow.app.BotTheme
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class LifeDayDetailActivity : ComponentActivity() {
    companion object {
        internal fun intent(context: Context, owner: ProductSession, target: DayRecordTarget): Intent {
            require(target.path != null)
            return Intent(context, LifeDayDetailActivity::class.java)
                .putExtra("owner", owner.accountId).putExtra("subject", owner.subjectId).putExtra("generation", owner.generation)
                .putExtra("domain", target.domain).putExtra("kind", target.kind).putExtra("id", target.id)
                .putExtra("parent", target.parentId)
        }
    }

    private var visibility by mutableIntStateOf(0)
    override fun onResume() { super.onResume(); visibility++ }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        val app = application as ShadowApp
        val target = DayRecordTarget(intent.getStringExtra("domain").orEmpty(), intent.getStringExtra("kind").orEmpty(),
            intent.getStringExtra("id").orEmpty(), intent.getStringExtra("parent"))
        setContent { BotTheme {
            var attempt by remember { mutableIntStateOf(0) }
            var detail by remember(visibility, attempt) { mutableStateOf<DayRecordDetail?>(null) }
            var error by remember(visibility, attempt) { mutableStateOf<String?>(null) }
            LaunchedEffect(visibility, attempt) {
                try {
                    val path = checkNotNull(target.path) { "记录链接无效。" }
                    val session = withContext(Dispatchers.IO) { app.sessions.active() }
                    check(session != null && session.accountId == intent.getStringExtra("owner") &&
                        session.subjectId == intent.getStringExtra("subject") && session.generation == intent.getLongExtra("generation", -1)) {
                        "生活账号已切换，请从当前账号重新打开记录。"
                    }
                    val value = readLifeApi(app, session, path) { target.readDetail(it.readLifeJson()) }
                    if (value.mealDate == null) detail = value
                    else {
                        startActivity(LifeWorkspaceActivity.mealIntent(this@LifeDayDetailActivity, value.mealDate, target.id, session))
                        finish()
                    }
                } catch (failed: Exception) {
                    if (failed is CancellationException) throw failed
                    error = (failed as? IllegalStateException)?.message ?: "暂时无法读取这条记录。"
                }
            }
            Scaffold(topBar = {
                TopAppBar(title = { Text("记录详情") }, navigationIcon = {
                    IconButton(onClick = ::finish) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回") }
                })
            }) { padding ->
                LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(20.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    error?.let { message -> item { JournalError(message) { attempt++ } } }
                    if (error == null && detail == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    detail?.let { record ->
                        item { Text(record.title, style = MaterialTheme.typography.headlineSmall) }
                        items(record.fields) { (label, value) ->
                            Column {
                                Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                SelectionContainer { Text(value, style = MaterialTheme.typography.bodyLarge) }
                            }
                        }
                    }
                }
            }
        } }
    }
}
