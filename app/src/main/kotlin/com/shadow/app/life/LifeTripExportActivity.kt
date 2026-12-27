package com.shadow.app.life

import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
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
import kotlinx.coroutines.withContext

class LifeTripExportActivity : ComponentActivity() {
    companion object {
        internal fun intent(context: Context, owner: ProductSession, tripId: String) =
            Intent(context, LifeTripExportActivity::class.java).putExtra("owner",owner.accountId)
                .putExtra("subject",owner.subjectId).putExtra("generation",owner.generation).putExtra("id",tripId)
    }
    private var resumes by mutableIntStateOf(0)
    override fun onResume() { super.onResume(); resumes++ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        val app = application as ShadowApp
        val tripId = intent.getStringExtra("id").orEmpty()
        setContent { BotTheme {
            var selected by rememberSaveable { mutableStateOf<String?>(null) }
            var targetUri by rememberSaveable { mutableStateOf<String?>(null) }
            var status by rememberSaveable { mutableStateOf<String?>(null) }
            var owner by remember(resumes) { mutableStateOf<ProductSession?>(null) }
            var accountError by remember(resumes) { mutableStateOf(false) }
            LaunchedEffect(resumes) {
                val active = withContext(Dispatchers.IO) { app.sessions.active() }
                if (active != null && active.accountId == intent.getStringExtra("owner") && active.subjectId == intent.getStringExtra("subject") &&
                    active.generation == intent.getLongExtra("generation",-1) && tripId.matches(Regex("[a-z][a-z0-9_]{7,127}"))) owner = active
                else { accountError = true; selected = null; targetUri = null; status = null }
            }
            // One stable registry entry covers every MIME type, including recreation while the picker is open.
            val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                val uri = result.data?.data
                if (result.resultCode == RESULT_OK && uri?.scheme == "content") targetUri = uri.toString()
                else { targetUri = null; selected = null }
            }
            val active = owner
            val target = targetUri
            val format = TripFile.entries.find { it.name == selected }
            LaunchedEffect(active, target, format) {
                if (active == null || target == null || format == null) return@LaunchedEffect
                try {
                    writeTripExport(app, active, tripId, format, target.toUri())
                    status = "已保存并回读核对${format.title}。"
                } catch (cancel: CancellationException) { throw cancel }
                catch (error: IllegalStateException) { status = error.message ?: "导出未完成，请重试。" }
                catch (_: Exception) { status = "无法完整写入并核对所选文件，请重新导出。" }
                targetUri = null
                selected = null
            }
            Surface(Modifier.fillMaxSize()) {
                Column(Modifier.safeDrawingPadding().fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    TextButton(onClick = ::finish) { Text("返回旅程") }
                    Text("导出旅程", style = MaterialTheme.typography.headlineMedium)
                    when {
                        accountError -> Text("生活账号已切换，请重新打开旅程。", color = MaterialTheme.colorScheme.error)
                        active == null || target != null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        else -> {
                            for (kind in TripFile.entries) OutlinedButton(enabled = selected == null, onClick = {
                                status = null
                                selected = kind.name
                                val document = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                                    .setType(kind.mime).putExtra(Intent.EXTRA_TITLE,"$tripId.${kind.ext}")
                                try { picker.launch(document) } catch (_: android.content.ActivityNotFoundException) {
                                    selected = null; status = "没有可用于保存文件的系统应用。"
                                }
                            }) { Text(kind.title) }
                            status?.let { Text(it) }
                        }
                    }
                }
            }
        } }
    }
}
