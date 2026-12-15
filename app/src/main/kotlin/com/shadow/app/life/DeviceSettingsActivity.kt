package com.shadow.app.life

import com.shadow.app.Mark

import com.shadow.app.ShadowCard

import com.shadow.app.ShadowTextField
import com.shadow.app.ShadowFilterChip

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.shadow.app.BotTheme
import com.shadow.life.DeviceSyncStatus
import com.shadow.life.HealthConnectScheduler
import com.shadow.life.HealthConnectSync
import com.shadow.life.LifeLocationService
import com.shadow.life.LifeLocationState
import com.shadow.life.LifeRecordingService
import com.shadow.life.LifeRecordingState
import com.shadow.life.ProductSession
import com.shadow.life.SamsungHealthBridge
import com.shadow.life.ScaleProfileSettings
import com.shadow.life.ScalePreferences
import com.shadow.life.ScaleScanProgress
import com.shadow.life.ScaleScanService
import com.shadow.life.ShadowApp
import com.shadow.life.recoverLocationCheckpoint
import com.shadow.life.recoverRecordingSegments
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class DeviceOwner(val id: String, val generation: Long, val subject: String)
internal enum class DeviceCapture { Scale, Recording, Location }

internal fun DeviceCapture.permissions(sdk: Int): List<String> = when (this) {
    DeviceCapture.Scale -> if (sdk >= 31) listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else listOf(Manifest.permission.ACCESS_FINE_LOCATION)
    DeviceCapture.Recording -> listOf(Manifest.permission.RECORD_AUDIO)
    DeviceCapture.Location -> listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
}

internal fun DeviceCapture.allowed(sdk: Int, granted: (String) -> Boolean) =
    if (this == DeviceCapture.Location) permissions(sdk).any(granted) else permissions(sdk).all(granted)

internal fun DeviceCapture.serviceIntent(context: Context, owner: DeviceOwner, stop: Boolean): Intent {
    val component = when (this) {
        DeviceCapture.Scale -> ScaleScanService::class.java
        DeviceCapture.Recording -> LifeRecordingService::class.java
        DeviceCapture.Location -> LifeLocationService::class.java
    }
    return Intent(context, component).apply {
        putExtra(ScaleScanService.EXTRA_ACCOUNT_ID, owner.id)
        putExtra("account_generation", owner.generation)
        putExtra("account_subject", owner.subject)
        if (stop) action = if (this@serviceIntent == DeviceCapture.Scale) ScaleScanService.ACTION_CANCEL else "stop"
    }
}

class DeviceSettingsActivity : ComponentActivity() {
    companion object {
        private const val HEALTH_SYNC = "com.shadow.app.life.HEALTH_SYNC"
        private const val MEASURE = "com.shadow.app.life.MEASURE_SCALE"

        internal fun healthSyncIntent(context: Context, owner: ProductSession) =
            Intent(context, DeviceSettingsActivity::class.java).setAction(HEALTH_SYNC)
                .putExtra("account_id", owner.accountId)
                .putExtra("account_generation", owner.generation)
                .putExtra("account_subject", owner.subjectId)

        internal fun measurementIntent(context: Context, owner: ProductSession, startScan: Boolean = true) =
            scaleDetailsIntent(context, DeviceOwner(owner.accountId, owner.generation, owner.subjectId)).putExtra("start_scan", startScan)

        internal fun scaleDetailsIntent(context: Context, owner: DeviceOwner) =
            Intent(context, DeviceSettingsActivity::class.java).setAction(MEASURE)
                .putExtra("start_scan", false)
                .putExtra("account_id", owner.id)
                .putExtra("account_generation", owner.generation)
                .putExtra("account_subject", owner.subject)
    }

    private val healthOnly get() = intent.action == HEALTH_SYNC
    private val measuring get() = intent.action == MEASURE
    private var startOnResume = false
    private var scaleRequest by mutableLongStateOf(0)
    private val boundOwner: DeviceOwner? get() {
        val account = intent.getStringExtra("account_id") ?: return null
        val subject = intent.getStringExtra("account_subject") ?: return null
        return DeviceOwner(account, intent.getLongExtra("account_generation", -1), subject)
    }
    private val app get() = application as ShadowApp
    private var owner by mutableStateOf<DeviceOwner?>(null)
    private var notice by mutableStateOf<String?>(null)
    private var pendingOwner: DeviceOwner? = null
    private var pendingCapture: DeviceCapture? = null
    private var healthOwner: DeviceOwner? = null
    private var hasScaleKey by mutableStateOf<Boolean?>(null)
    private var bodyProfile by mutableStateOf<ScaleProfileSettings?>(null)
    private var recovering by mutableStateOf(false)

    private val devicePermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val capture = pendingCapture
        val expected = pendingOwner
        pendingCapture = null
        pendingOwner = null
        if (capture == null || expected == null || !matches(expected)) return@registerForActivityResult
        if (capture.allowed(Build.VERSION.SDK_INT, ::granted)) control(capture, expected, false)
        else notice = "系统权限未开启。可再次授权，或在系统应用设置中修改。"
    }
    private val healthPermission = registerForActivityResult(PermissionController.createRequestPermissionResultContract()) {
        val expected = healthOwner
        healthOwner = null
        if (expected != null && matches(expected)) scheduleHealth(expected, requestMissing = false)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        startOnResume = measuring && (savedInstanceState?.getBoolean("start-measure") ?: intent.getBooleanExtra("start_scan", true))
        pendingOwner = savedInstanceState?.getString("permission-owner")?.let {
            val subject = savedInstanceState.getString("permission-subject")
            subject?.let { sub -> DeviceOwner(it, savedInstanceState.getLong("permission-generation"), sub) }
        }
        pendingCapture = savedInstanceState?.getString("capture")?.let { name -> DeviceCapture.entries.find { it.name == name } }
        healthOwner = savedInstanceState?.getString("health-owner")?.let {
            val subject = savedInstanceState.getString("health-subject")
            subject?.let { sub -> DeviceOwner(it, savedInstanceState.getLong("health-generation"), sub) }
        }
        setContent {
            BotTheme { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                WatchLifeBrowseOwner(app) { refreshOwner() }
                val current = owner
                if (current == null) Column(Modifier.safeDrawingPadding()) {
                    LifePageHeading(if (measuring) "小米体脂秤" else if (healthOnly) "健康同步" else "设备与采集", ::finish, "返回生活")
                    Box(Modifier.padding(horizontal = 16.dp)) {
                        JournalError(notice ?: "请在生活工作区登录后打开设备。", ::refreshOwner)
                    }
                } else key(current) {
                    var syncDetails by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
                    if (syncDetails) {
                        androidx.activity.compose.BackHandler { syncDetails = false }
                        DeviceSyncDetails(app, current, onOwnerChanged = ::refreshOwner) { syncDetails = false }
                    } else {
                        val flow = remember(current) {
                            kotlinx.coroutines.flow.flow {
                                app.deviceSync.observe(current.id).collect { emit(it) }
                            }.catch {
                                notice = "暂时无法读取本机设备状态，请返回后重试。"
                            }
                        }
                        val devices by flow.collectAsStateWithLifecycle(initialValue = DeviceSyncStatus())
                        val live by ScaleScanService.progress.collectAsStateWithLifecycle()
                        val progress = live?.takeIf {
                            it.accountId == current.id && it.subjectId == current.subject && it.generation == current.generation
                        }
                        if (measuring) {
                            MeasurementContent(current, devices, progress, openQueue = { syncDetails = true })
                        } else {
                            val launch = rememberLifeChildLauncher(this@DeviceSettingsActivity)
                            DevicePanel(current, devices, healthOnly, progress, hasScaleKey, bodyProfile, notice, ::finish,
                                captureSettings = { LifeCaptureDeviceControls(current, app, onNotice = { notice = it }, open = { session ->
                                    launch(LifeCaptureActivity.intent(this@DeviceSettingsActivity, session))
                                }) },
                                onSyncDetails = { syncDetails = true },
                                onScaleDetails = { if (matches(current)) launch(scaleDetailsIntent(this@DeviceSettingsActivity, current)) },
                                onRecordingPause = { paused ->
                                    if (matches(current)) runCatching { changeRecordingPause(this, current, paused) }
                                        .onFailure { notice = "录音状态已变化，请检查权限和当前录音。" }
                                },
                                onProfile = { profile -> saveBodyProfile(current, profile) },
                                recovering = recovering, onRecover = { capture -> recover(current, capture) },
                                onControl = { capture, stop ->
                                    if (stop) control(capture, current, true) else start(capture, current)
                                },
                                onKey = { key -> saveKey(current, key) },
                                healthAvailable = HealthConnectSync.enabled() && !(devices.samsungConnected && SamsungHealthBridge.available()),
                                onHealth = { scheduleHealth(current, requestMissing = true) },
                                samsungAvailable = SamsungHealthBridge.available(),
                                onSamsung = { resume ->
                                    if (matches(current)) {
                                        val result = if (resume) SamsungHealthBridge.startIfAuthorized(this, current.id)
                                            else SamsungHealthBridge.enable(this, current.id)
                                        notice = if (result.isFailure) "Samsung Health 无法处理请求，请检查设备、授权和服务方登记。" else null
                                        result.isSuccess
                                    } else false
                                })
                        }
                    }
                }
            } }
        }
    }

    @Composable private fun MeasurementContent(current: DeviceOwner, devices: DeviceSyncStatus, progress: ScaleScanProgress?, openQueue: () -> Unit) {
        LaunchedEffect(scaleRequest, progress, devices.scaleUpdatedAt) {
            val requested = scaleRequest
            if (requested != 0L) {
                if (progress == null && devices.scaleUpdatedAt < requested) {
                    delay(4000)
                    notice = "暂未收到扫描状态，可以重新开始。"
                }
                scaleRequest = 0
            }
        }
        ScaleMeasurementPanel(current, devices, progress, scaleRequest > 0L, notice, ::finish,
            reading = latestScaleReading(app, current, devices), profileConfigured = bodyProfile?.hasBodyProfile,
            openQueue = openQueue,
            healthHistory = {
                val session = app.sessions.active()
                if (session != null && matches(current)) startActivity(LifeHealthInsightsActivity.intent(this, session))
            },
            start = { start(DeviceCapture.Scale, current) },
            stop = { control(DeviceCapture.Scale, current, true) },
            bluetoothSettings = ::openBluetoothSettings,
            scaleSetup = {
                DeviceSection("秤设置") { ScaleKeySettings(hasScaleKey) { saveKey(current, it) } }
                DeviceSection("体成分档案") {
                    val profile = bodyProfile
                    if (profile == null) Text("暂时无法读取本账号的本机档案。")
                    else ScaleProfileEditor(profile) { saveBodyProfile(current, it) }
                }
            })
    }

    override fun onResume() {
        super.onResume()
        refreshOwner()
        if (startOnResume) {
            startOnResume = false
            owner?.let { start(DeviceCapture.Scale, it) }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("start-measure",startOnResume)
        pendingOwner?.let { outState.putString("permission-owner", it.id); outState.putLong("permission-generation", it.generation); outState.putString("permission-subject", it.subject) }
        outState.putString("capture", pendingCapture?.name)
        healthOwner?.let { outState.putString("health-owner", it.id); outState.putLong("health-generation", it.generation); outState.putString("health-subject", it.subject) }
    }

    private fun refreshOwner() {
        val result = runCatching { app.sessions.active() }
        val session = result.getOrNull()
        if (result.isFailure) {
            owner = null
            bodyProfile = null
            hasScaleKey = null
            notice = "无法读取生活账号，请解锁设备后重试。"
            return
        }
        val current = session?.let { DeviceOwner(it.accountId, it.generation, it.subjectId) }
        if ((measuring || healthOnly) && (current == null || current != boundOwner)) {
            owner = null
            bodyProfile = null
            hasScaleKey = null
            scaleRequest = 0
            notice = if (healthOnly) "生活账号已变化，请从当前账号重新进入健康同步。" else "生活账号已变化，请从当前账号重新进入称重。"
            return
        }
        if (owner != current) notice = if (owner != null && current != null) "生活账号已变化，请在当前账号重新操作。" else null
        owner = current
        val preferences = if (session == null) null else runCatching { ScalePreferences(this) }.getOrNull()
        hasScaleKey = preferences?.let { runCatching { !it.s400Bindkey().isNullOrEmpty() }.getOrNull() }
        bodyProfile = if (session != null && preferences != null) runCatching { preferences.bodyProfile(session) }.getOrNull() else null
    }

    private fun matches(expected: DeviceOwner): Boolean {
        val active = runCatching { app.sessions.active() }.getOrNull()
        if (active?.accountId == expected.id && active.generation == expected.generation && active.subjectId == expected.subject) return true
        refreshOwner()
        notice = "生活账号已变化，请在当前账号重新操作。"
        return false
    }

    private fun granted(permission: String) = ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun start(capture: DeviceCapture, current: DeviceOwner) {
        if (!matches(current)) return
        notice = null
        if (capture.allowed(Build.VERSION.SDK_INT, ::granted)) return control(capture, current, false)
        pendingCapture = capture
        pendingOwner = current
        try { devicePermission.launch(capture.permissions(Build.VERSION.SDK_INT).toTypedArray()) }
        catch (_: RuntimeException) {
            pendingOwner = null
            pendingCapture = null
            notice = "无法打开系统权限页，请在应用设置中授权后重试。"
        }
    }

    private fun control(capture: DeviceCapture, current: DeviceOwner, stop: Boolean) {
        if (!matches(current)) return
        try {
            val intent = capture.serviceIntent(this, current, stop)
            if (stop) startService(intent) else {
                if (measuring) scaleRequest = System.currentTimeMillis()
                ContextCompat.startForegroundService(this, intent)
            }
            notice = if (measuring) null else if (stop) "已请求停止。" else "已请求启动，请查看设备状态。"
        } catch (_: RuntimeException) {
            scaleRequest = 0
            notice = "系统未能启动或停止服务，请确认权限后重试。"
        }
    }

    private fun openBluetoothSettings() {
        runCatching { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
            .onFailure { notice = "无法打开蓝牙设置，请在系统设置中开启蓝牙。" }
    }

    private fun saveKey(current: DeviceOwner, input: String): Boolean {
        if (!matches(current)) return false
        if (!input.matches(Regex("(?i)[0-9a-f]{32}"))) {
            notice = "S400 配对密钥需要 32 位十六进制字符。"
            return false
        }
        return try {
            val preferences = ScalePreferences(this)
            preferences.saveS400Bindkey(input)
            hasScaleKey = true
            notice = "本机的 S400 配对密钥已保存。"
            true
        } catch (_: Exception) {
            notice = "无法保存配对密钥，请解锁设备后重试。"
            false
        }
    }

    private fun saveBodyProfile(current: DeviceOwner, value: ScaleProfileSettings): Boolean {
        if (!matches(current)) return false
        val session = runCatching { app.sessions.active() }.getOrNull()
        if (session == null || session.accountId != current.id || session.generation != current.generation || session.subjectId != current.subject) {
            refreshOwner()
            return false
        }
        return try {
            val prefs = ScalePreferences(this)
            prefs.saveBodyProfile(session, value)
            bodyProfile = prefs.bodyProfile(session)
            notice = if (value.sex.isEmpty()) "已清除本账号的体成分档案。" else "已保存本账号的体成分档案。"
            true
        } catch (_: IllegalArgumentException) {
            notice = "请选择性别，填写有效生日和 50 到 250 厘米之间的身高。"
            false
        } catch (_: Exception) {
            notice = "无法保存本机档案，请解锁设备后重试。"
            false
        }
    }

    private fun recover(current: DeviceOwner, capture: DeviceCapture) {
        if (recovering || !matches(current)) return
        val session = runCatching { app.sessions.active() }.getOrNull() ?: return
        if (session.accountId != current.id || session.subjectId != current.subject || session.generation != current.generation) {
            refreshOwner()
            return
        }
        recovering = true
        lifecycleScope.launch {
            try {
                val message = when (capture) {
                    DeviceCapture.Recording -> recoverRecordingSegments(this@DeviceSettingsActivity, app, session)
                    DeviceCapture.Location -> recoverLocationCheckpoint(this@DeviceSettingsActivity, app, session)
                    DeviceCapture.Scale -> return@launch
                }
                if (matches(current)) notice = message
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { if (matches(current)) notice = "暂时无法恢复本账号的采集记录，请重试。" }
            finally { recovering = false }
        }
    }

    private fun scheduleHealth(current: DeviceOwner, requestMissing: Boolean) {
        if (!matches(current)) return
        if (!runCatching { HealthConnectSync.available(this) }.getOrDefault(false)) {
            notice = "此设备当前无法连接 Health Connect。"
            return
        }
        lifecycleScope.launch {
            try {
                if (!withContext(Dispatchers.IO) { HealthConnectSync.selected(app, current.id) }) {
                    notice = "当前使用 Samsung Health 同步。"
                    return@launch
                }
                val client = HealthConnectClient.getOrCreate(this@DeviceSettingsActivity)
                val granted = client.permissionController.getGrantedPermissions()
                if (!matches(current)) return@launch
                val missing = HealthConnectSync.requestedPermissions(client) - granted
                if (requestMissing && missing.isNotEmpty()) {
                    healthOwner = current
                    healthPermission.launch(missing)
                } else if (HealthConnectSync.hasAnySupportedPermission(granted)) {
                    HealthConnectScheduler.schedule(this@DeviceSettingsActivity, current.id)
                    notice = "已安排同步获准读取的健康数据，可在联网后完成。"
                } else notice = "尚未授予可用的健康数据读取权限。"
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { notice = "Health Connect 暂时不可用，请检查健康数据权限。" }
        }
    }
}

@Composable internal fun SamsungHealthSection(devices: DeviceSyncStatus, request: (resume: Boolean) -> Boolean) {
    // Scheduling can return before WorkManager starts reading. Only the device store confirms a result.
    var pending by remember(devices.samsungUpdatedAt) { mutableStateOf(false) }
    var delayed by remember(devices.samsungUpdatedAt) { mutableStateOf(false) }
    LaunchedEffect(pending) {
        if (pending) {
            delay(15_000)
            pending = false
            delayed = true
        }
    }
    val enabled = !devices.samsungReading && !pending
    val connected = devices.samsungConnected
    fun start(resume: Boolean) {
        delayed = false
        pending = request(resume)
    }
    DeviceSection("Samsung Health", Mark.Health) {
        Text(when {
            pending -> "已请求同步，等待 Samsung Health 响应…"
            delayed -> "暂未收到新状态，请检查网络和 Samsung Health 权限。"
            else -> devices.samsungMessage
        })
        if (connected || devices.samsungLastReadAt > 0 || devices.samsungLastUploadedAt > 0) {
            Text("最近读取  ${com.shadow.app.time(devices.samsungLastReadAt).ifEmpty { "暂无记录" }}",
                style = MaterialTheme.typography.bodyMedium)
            Text("最近上传  ${com.shadow.app.time(devices.samsungLastUploadedAt).ifEmpty { "暂无记录" }}",
                style = MaterialTheme.typography.bodyMedium)
        }
        OutlinedButton(onClick = { start(connected) }, enabled = enabled) {
            Text(if (connected) "立即同步" else "连接 Samsung Health")
        }
        TextButton(onClick = { start(!connected) }, enabled = enabled) {
            Text(if (connected) "申请全部读取权限" else "恢复已授权的同步")
        }
    }
}

@Composable private fun DevicePanel(
    owner: DeviceOwner, devices: DeviceSyncStatus, healthOnly: Boolean, scale: ScaleScanProgress?, hasScaleKey: Boolean?, bodyProfile: ScaleProfileSettings?, notice: String?, onBack: () -> Unit,
    onSyncDetails: () -> Unit, onScaleDetails: () -> Unit, onRecordingPause: (Boolean) -> Unit,
    onProfile: (ScaleProfileSettings) -> Boolean, recovering: Boolean, onRecover: (DeviceCapture) -> Unit,
    onControl: (DeviceCapture, Boolean) -> Unit, onKey: (String) -> Boolean, healthAvailable: Boolean, onHealth: () -> Unit,
    samsungAvailable: Boolean, onSamsung: (Boolean) -> Boolean, captureSettings: @Composable () -> Unit,
) {
    val recording = owner.hasRecording()
    val recordState = if (recording) LifeRecordingState.status else "idle"
    val locationOwner = owner.hasLocation()
    val locationRunning = LifeLocationState.running && locationOwner
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        LifePageHeading(if (healthOnly) "健康同步" else "设备与采集", onBack, if (healthOnly) "返回健康" else "返回生活")
        if (notice != null) Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
            Text(notice, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
        }
        LazyColumn(
            Modifier.imePadding(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                ShadowCard(padding = 12.dp) {
                    com.shadow.app.ShadowRow(Mark.Library, "同步状态与离线队列", titleMaxLines = 2, open = onSyncDetails)
                }
            }
            if (!healthOnly) item {
                DeviceSection("蓝牙体脂秤", Mark.Scale) {
                    Text(scale?.message ?: if (devices.scaleActive) "上次测量已中断，可重新开始。" else devices.scaleMessage)
                    if (devices.scaleMeasurementSubject == owner.subject) devices.scaleLastWeight?.let { Text("上次读数  ${it.healthNumberText()} kg") }
                    if (scale != null) OutlinedButton(onClick = { onControl(DeviceCapture.Scale, true) }, enabled = scale.stage != "reading") { Text("停止扫描") }
                    else Button(onClick = { onControl(DeviceCapture.Scale, false) }) { Text("开始称重") }
                    TextButton(onClick = onScaleDetails) { Text("查看测量详情") }
                    ScaleKeySettings(hasScaleKey, onKey)
                }
            }
            if (!healthOnly) item("body-profile") {
                DeviceSection("体成分档案") {
                    if (bodyProfile == null) Text("暂时无法读取本账号的本机档案。")
                    else ScaleProfileEditor(bodyProfile, onProfile)
                }
            }
            if (samsungAvailable) item {
                SamsungHealthSection(devices, onSamsung)
            }
            if (healthAvailable) item {
                DeviceSection("Health Connect", Mark.Health) {
                    HealthConnectStatus(owner, devices)
                    OutlinedButton(onClick = onHealth) { Text("授权并同步") }
                }
            }
            if (healthOnly) {
                if (!samsungAvailable && !healthAvailable) item { Text("当前版本未启用健康数据同步。") }
                return@LazyColumn
            }
            item {
                DeviceSection("录音", Mark.Library) {
                    if (recording && LifeRecordingState.message.isNotBlank()) Text(LifeRecordingState.message)
                    if (recordState == "recording" || recordState == "paused") {
                        Button(onClick = { onRecordingPause(recordState == "recording") }) {
                            Text(if (recordState == "recording") "暂停录音" else "继续录音")
                        }
                        OutlinedButton(onClick = { onControl(DeviceCapture.Recording, true) }) { Text("结束录音") }
                    } else {
                        val idle = LifeRecordingState.status !in listOf("recording", "paused", "finishing")
                        Button(onClick = { onControl(DeviceCapture.Recording, false) }, enabled = idle && !recovering) { Text("开始录音") }
                        TextButton(onClick = { onRecover(DeviceCapture.Recording) }, enabled = idle && !recovering) { Text("恢复中断的录音") }
                    }
                }
            }
            item {
                DeviceSection("停留地点", Mark.Travel) {
                    if (locationOwner && LifeLocationState.message.isNotBlank()) Text(LifeLocationState.message)
                    if (locationRunning) OutlinedButton(onClick = { onControl(DeviceCapture.Location, true) }) { Text("结束地点记录") }
                    else {
                        Button(onClick = { onControl(DeviceCapture.Location, false) }, enabled = !LifeLocationState.running && !recovering) { Text("开始地点记录") }
                        TextButton(onClick = { onRecover(DeviceCapture.Location) }, enabled = !LifeLocationState.running && !recovering) {
                            Text("恢复中断的地点记录")
                        }
                    }
                }
            }
            item { DeviceSection("应用与付款采集") { captureSettings() } }
        }
    }
}

internal fun DeviceSyncStatus.healthUploadFor(owner: DeviceOwner): Long? =
    healthConnectUploadedAt.takeIf { healthConnectSubject == owner.subject && it > 0 }

@Composable private fun HealthConnectStatus(owner: DeviceOwner, devices: DeviceSyncStatus) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(owner) {
        refresh++
        onPauseOrDispose { }
    }
    val label by produceState("正在读取授权状态…", owner, refresh) {
        value = try {
            if (!HealthConnectSync.available(context)) "当前设备无法连接 Health Connect"
            else {
                val granted = HealthConnectClient.getOrCreate(context).permissionController.getGrantedPermissions()
                val permissions = HealthConnectSync.permissions
                val count = permissions.count { it in granted }
                if (count == 0) "尚未授权读取健康数据" else "已授权读取 $count / ${permissions.size} 类数据"
            }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { "暂时无法读取授权状态" }
    }
    Text(label)
    val last = devices.healthUploadFor(owner)
    Text("最近上传  " + (last?.let { com.shadow.app.time(it) } ?: "暂无记录"), style = MaterialTheme.typography.bodyMedium)
}

@Composable private fun ScaleKeySettings(hasScaleKey: Boolean?, onKey: (String) -> Boolean) {
    var editingKey by remember { mutableStateOf(false) }
    var keyInput by remember { mutableStateOf("") }
    var reveal by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        onPauseOrDispose { reveal = false }
    }
    if (hasScaleKey != null) {
        TextButton(onClick = { editingKey = !editingKey; keyInput = ""; reveal = false }) {
            Text(if (hasScaleKey) "更换 S400 配对密钥" else "设置 S400 配对密钥")
        }
        if (editingKey) {
            val valid = keyInput.matches(Regex("(?i)[0-9a-f]{32}"))
            val invalid = keyInput.length > 32 || keyInput.any { it !in "0123456789abcdefABCDEF" }
            ShadowTextField(value = keyInput, onValueChange = { keyInput = it.trim() },
                isError = invalid,
                supportingText = { Text(if (invalid) "需要 32 位十六进制字符 · ${keyInput.length} / 32" else "${keyInput.length} / 32") },
                trailingIcon = {
                    TextButton(onClick = { reveal = !reveal }) { Text(if (reveal) "隐藏" else "显示") }
                },
                modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("S400 配对密钥") },
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                    keyboardType = androidx.compose.ui.text.input.KeyboardType.Password, autoCorrectEnabled = false),
                visualTransformation = if (reveal) androidx.compose.ui.text.input.VisualTransformation.None else PasswordVisualTransformation())
            OutlinedButton(enabled = valid, onClick = { if (onKey(keyInput)) { keyInput = ""; editingKey = false; reveal = false } }) { Text("保存密钥") }
        }
    } else Text("暂时无法读取本机秤档案。")
}

private val birthdayDashes = Regex("[‐‑‒–—―−]")

private fun scaleBirthdayIso(input: String): String {
    val text = java.text.Normalizer.normalize(input, java.text.Normalizer.Form.NFKC).trim().replace(birthdayDashes, "-")
    return if (text.length == 8 && text.all { it in '0'..'9' }) {
        "${text.substring(0, 4)}-${text.substring(4, 6)}-${text.substring(6)}"
    } else text
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun ScaleProfileEditor(profile: ScaleProfileSettings, onSave: (ScaleProfileSettings) -> Boolean) {
    var editing by rememberSaveable(profile.sex, profile.birthDate, profile.heightCm) { mutableStateOf(false) }
    var sex by rememberSaveable(profile.sex, profile.birthDate, profile.heightCm, editing) { mutableStateOf(profile.sex) }
    var birthday by rememberSaveable(profile.sex, profile.birthDate, profile.heightCm, editing) { mutableStateOf(profile.birthDate) }
    var height by rememberSaveable(profile.sex, profile.birthDate, profile.heightCm, editing) { mutableStateOf(profile.heightCm) }
    var confirmClear by remember(profile, editing) { mutableStateOf(false) }
    var saveRejected by remember(profile, editing) { mutableStateOf(false) }
    val configured = profile.sex.isNotBlank()
    if (!editing) {
        Text(if (configured) "本账号已设置，可在秤返回阻抗时估算体成分。" else "未设置时仍可记录体重和秤返回的原始阻抗。")
        TextButton(onClick = { editing = true }) { Text(if (configured) "编辑本账号档案" else "设置本账号档案") }
    } else {
        Text("用于估算体成分的性别", style = MaterialTheme.typography.labelMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ShadowFilterChip(selected = sex == "female", onClick = { sex = "female" }, label = { Text("女") })
            ShadowFilterChip(selected = sex == "male", onClick = { sex = "male" }, label = { Text("男") })
        }
        val iso = scaleBirthdayIso(birthday)
        val birthdayError = if (saveRejected) {
            val parsed = runCatching { java.time.LocalDate.parse(iso) }.getOrNull()
            when {
                parsed == null -> "请输入有效的出生日期。"
                parsed.isAfter(java.time.LocalDate.now()) -> "出生日期不能晚于今天。"
                else -> null
            }
        } else null
        ShadowTextField(birthday, { birthday = it }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("出生日期") }, placeholder = { Text("19930705") },
            supportingText = { Text(birthdayError ?: "可输入 8 位数字，如 19930705，或粘贴 1993-07-05。") },
            isError = birthdayError != null,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
                imeAction = androidx.compose.ui.text.input.ImeAction.Next))

        val heightError = height.isNotBlank() && height.trim().toDoubleOrNull()?.let { it in 50.0..250.0 } != true
        ShadowTextField(height, { height = normalizeLifeAmountInput(it).take(8) }, Modifier.fillMaxWidth(), singleLine = true,
            isError = heightError, supportingText = if (heightError) ({ Text("身高应在 50 至 250 厘米之间。") }) else null,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal),
            label = { Text("身高（厘米）") })
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = sex.isNotBlank() && birthday.isNotBlank() && height.isNotBlank() && !heightError, onClick = {
                if (onSave(ScaleProfileSettings(sex, iso, height.trim()))) editing = false else saveRejected = true
            }) { Text("保存档案") }
            TextButton(onClick = { editing = false }) { Text("取消") }
        }
        if (configured && !confirmClear) TextButton(onClick = { confirmClear = true }) { Text("清除本账号档案", color = MaterialTheme.colorScheme.error) }
        if (confirmClear) {
            Text("清除本机档案后，之后称重将跳过体成分估算。")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { if (onSave(ScaleProfileSettings())) editing = false }) { Text("确认清除", color = MaterialTheme.colorScheme.error) }
                TextButton(onClick = { confirmClear = false }) { Text("保留档案") }
            }
        }
    }
}

@Composable internal fun DeviceSection(title: String, mark: Mark? = null, content: @Composable ColumnScope.() -> Unit) {
    ShadowCard(padding = 0.dp) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                mark?.let { com.shadow.app.MarkTile(it, 32.dp) }
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            content()
        }
    }
}
