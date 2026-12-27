package com.shadow.app

import android.app.Application
import android.os.Bundle
import android.content.Intent
import androidx.lifecycle.SavedStateHandle
import com.shadow.app.life.LifeReturn
import com.shadow.app.life.LifeShellDestination
import com.shadow.app.life.LifeWorkspaceActivity
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.shadow.bot.*
import com.shadow.app.life.cardScope
import com.shadow.app.life.checkLifeAccount
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import java.util.UUID

sealed interface Destination {
    data object Investments : Destination
    data class InvestmentTrade(val id: Long, val ledger: String, val origin: Destination = Ecosystem) : Destination
    data class InvestmentHolding(val code: String, val ledger: String, val origin: Destination = Ecosystem, val fund: Boolean = false) : Destination
    data class InvestmentSearch(val section: String, val query: String, val ledger: String, val origin: Destination = OverviewSearch) : Destination {
        init { require(section in setOf("stocks", "funds", "trades")) }
    }
    data class Module(val module: ShadowModule, val fromSearch: Boolean = false) : Destination
    data object Ecosystem : Destination
    data object OverviewSearch : Destination
    data object Profile : Destination
    data object ResourcePicker : Destination
    data class Project(val id: String, val picking: Boolean = false, val origin: Destination = Ecosystem) : Destination
    data class Resource(val ref: ResourceRef, val origin: Destination) : Destination
    data object Library : Destination
    data object Conversations : Destination
    data object Settings : Destination
    data object CreateRole : Destination
    data object Chat : Destination
    data object Search : Destination
    data object MessageContext : Destination
    data object WorkDetail : Destination
    data object ArtifactPreview : Destination
    data object Progress : Destination
    data object Memories : Destination
    data object Browser : Destination
    data object Agenda : Destination
    data object Commitments : Destination
    data object Growth : Destination
    data object Persona : Destination
    data object AttachmentPreview : Destination
}
internal val Destination.isHomeTab: Boolean
    get() = this == Destination.Ecosystem || this == Destination.Profile || this == Destination.Conversations
internal val Destination.clearsChatSelection: Boolean
    get() = isHomeTab || this == Destination.OverviewSearch || this is Destination.Module
typealias AttachmentDraft = com.shadow.bot.AttachmentDraft
data class ReplyWait(val entryId: String, val lastReplyId: String?, val delayed: Boolean = false, val commandId: String? = null)
private val tripConfirmationCommand = Regex("""确认发送\s+[a-f0-9]{12}""")

data class ScreenState(val bot: BotState = BotState(), val destination: Destination = Destination.Ecosystem,
    val baseUrl: String = "", val loginName: String? = null, val directGateway: Boolean = false, val connecting: Boolean = false, val notice: String? = null,
    val shadowAssistant: Boolean = false,
    val materials: Map<String, ChatMaterial> = emptyMap(), val temporaryAnswer: Pair<String, String>? = null,
    val drafts: Map<String, String> = emptyMap(), val workDrafts: Map<String, String> = emptyMap(), val sharedText: String? = null, val viewedWorkId: String? = null, val viewedArtifactId: String? = null,
    val commitmentDrafts: Map<String, String> = emptyMap(), val workOrigin: Destination = Destination.Progress,
    val persona: PersonaSettings? = null, val personaDraft: PersonaSettings? = null, val storageError: Boolean = false,
    val attachmentDrafts: Map<String, List<AttachmentDraft>> = emptyMap(), val sharedUris: List<String> = emptyList(),
    val attachmentPreview: AttachmentPreviewData? = null, val attachmentLoading: Boolean = false, val speechPhase: SpeechPhase = SpeechPhase.Idle,
    val speakingMessageId: String? = null, val attachmentOrigin: Destination = Destination.Chat,
    val devices: List<BotDevice> = emptyList(), val deviceManaged: Boolean = false, val deviceBusy: Boolean = false, val deviceLoading: Boolean = false,
    val investmentOrigin: Destination = Destination.Ecosystem, val chatOrigin: Destination = Destination.Conversations, val settingsOrigin: Destination = Destination.Ecosystem, val libraryIncomingText: String? = null, val systemShare: Boolean = false,
    val confirmingDraftRemoval: Boolean = false, val resourceDrafts: Map<String, ResourceDraft> = emptyMap(),
    val sharedResource: ResourceDraft? = null, val libraryOrigin: Destination = Destination.Profile, val libraryNoteId: String? = null,
    val libraryQuery: String = "",
    val replyWait: ReplyWait? = null, val messageContextOrigin: Destination = Destination.Search,
    val artifactOrigin: Destination = Destination.WorkDetail,
    val searchOrigin: Destination = Destination.Ecosystem, val toolOrigin: Destination = Destination.Chat,
    val contactsOrigin: Destination = Destination.Ecosystem, val investmentStart: String = "overview",
    val agendaCommitmentId: String? = null, val agendaOpened: Boolean = false, val librarySites: Boolean = false) {
    val assistantOnline: Boolean
        get() = bot.connected && !connecting && !bot.needsLogin && !bot.offline && bot.syncIssue == null
    internal val hasShare: Boolean
        get() = sharedText != null || sharedUris.isNotEmpty() || sharedResource != null

    internal fun canQuote(message: Message): Boolean =
        destination == Destination.Chat && assistantOnline && bot.selected != null &&
            (!directGateway || "chat" in bot.capabilities) && "scopedMaterial" in bot.capabilities &&
            message.projectId == null && message.version != null && message.text.isNotBlank() &&
            (message.role == "user" || message.role == "assistant")

    internal fun canConfirmTrip(entry: String, message: Message): Boolean =
        destination == Destination.Chat && assistantOnline && bot.selected == entry && !bot.busy &&
            (!directGateway || "chat" in bot.capabilities) && message.role == "assistant" &&
            message.projectId == null && (message.tripConfirmation?.until ?: 0L) > System.currentTimeMillis() &&
            drafts[entry].isNullOrEmpty() && materials[entry] == null && attachmentDrafts[entry].isNullOrEmpty() &&
            resourceDrafts[entry] == null && bot.pending.none { it.entryId == entry }

    internal fun acceptShare(entry: String, added: List<AttachmentDraft>): ScreenState {
        require(!directGateway || "chat" in bot.capabilities) { "当前助手网关没有提供聊天功能。" }
        require(sharedResource == null || "nativeResources" in bot.capabilities) { "当前服务尚未支持项目卡片。" }
        require(added.map { it.uri } == sharedUris) { "分享的附件已变化，请重新选择。" }
        val existing = attachmentDrafts[entry].orEmpty()
        require(added.isEmpty() || "attachments" in bot.capabilities && existing.size + added.size <= 8) {
            "当前服务未启用附件，或此对话草稿已超过 8 个附件。"
        }
        return copy(
            materials = sharedText?.let {
                require("scopedMaterial" in bot.capabilities) { "请升级助手服务后重新分享，原文未加入草稿。" }
                require(it.isNotBlank() && it.length <= 4000) { "请分享 1–4000 字的文字。" }
                require(entry !in materials) { "请先处理这个伙伴已有的材料。" }
                materials + (entry to ChatMaterial(it))
            } ?: materials,
            resourceDrafts = sharedResource?.let { resourceDrafts + (entry to it) } ?: resourceDrafts,
            attachmentDrafts = if (added.isEmpty()) attachmentDrafts else attachmentDrafts + (entry to existing + added),
            sharedText = null, sharedResource = null, sharedUris = emptyList(), systemShare = false,
        )
    }
}

class BotViewModel(application: Application, private val savedNavigation: SavedStateHandle) : AndroidViewModel(application) {
    internal val holdingMemory = FoliantMemory()
    internal val overviewMemory = OverviewMemory()
    private val lifeResultKey = "life.workspace.return"
    private var restoringLife = savedNavigation.contains(lifeResultKey)
    private var lifeJob: Job? = null
    private var navigationEpoch = 0L

    private val store = SecureStateStore(application)
    private val textBuffer = DraftTextBuffer(store)
    private val textSaves = mutableMapOf<String, Job>()
    private val mutable = MutableStateFlow(ScreenState())
    val state = mutable.asStateFlow()
    private var repository: BotRepository? = null
    private var attachedSession: Session? = null
    private var collector: Job? = null
    private var polling: Job? = null
    private var attachRead: Job? = null
    private var foregroundRead: Job? = null
    private var foreground = false
    private var shadowConnection: Job? = null
    private var triedAutomaticConnection = false
    private var lastSelectedEntry: String? = null
    private val connectivity = application.getSystemService(android.net.ConnectivityManager::class.java)
    private var monitoringNetwork = false
    private val networkCallback = object : android.net.ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: android.net.Network) {
            viewModelScope.launch {
                if (foreground && !mutable.value.connecting && (mutable.value.bot.offline || mutable.value.bot.syncIssue != null)) {
                    repository?.refresh(silent = true)
                    startPolling()
                }
            }
        }
    }
    private var detailLoad: Job? = null
    private var mutation: Job? = null
    private var artifactExport: Job? = null
    private var artifactPicker: Pair<String, WorkArtifactTarget>? = null
    private var replyTimeout: Job? = null
    private var personaEditorEpoch = 0L
    private var personaImportTarget: Triple<Long, String, String>? = null
    private var personaExportTarget: Pair<Long, PersonaCard>? = null
    private var speech: DeviceSpeech? = null
    private var companionPlayback: CompanionPlayback? = null
    private var spokenMessage: String? = null
    private var spokenText: String? = null
    private var dictationEntry: String? = null
    private var dictationServer: String? = null
    private val novelProgressLock = Mutex()

    private fun novelProgressKey(directory: ProjectDirectory, book: ResourceRef): String? {
        if (mutable.value.bot.projectDirectory != directory || mutable.value.bot.needsLogin ||
            "novelReader" !in mutable.value.bot.capabilities) return null
        val session = attachedSession ?: return null
        val identity = session.oidc?.let { "${it.issuer}\u0000${it.subject}" } ?: session.gateway?.accountId ?: session.id
        return java.security.MessageDigest.getInstance("SHA-256")
            .digest(listOf(session.baseUrl, identity, book.id).joinToString("\u0000").toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    internal suspend fun novelPosition(directory: ProjectDirectory, book: ResourceRef): NovelReadingPosition? {
        val key = novelProgressKey(directory, book) ?: return null
        val value = novelProgressLock.withLock {
            withContext(Dispatchers.IO) {
                runCatching { store.readPrivate("novel-progress")?.let(::JSONObject)?.optJSONObject(key)
                    ?.let(NovelReadingPosition::read) }.getOrNull()
            }
        }
        return value.takeIf { key == novelProgressKey(directory, book) }
    }

    internal fun saveNovelPosition(directory: ProjectDirectory, book: ResourceRef, position: NovelReadingPosition) =
        editNovelPosition(directory, book) { position.json() }

    internal fun forgetNovelPosition(directory: ProjectDirectory, book: ResourceRef, edition: String) =
        editNovelPosition(directory, book) { current -> current?.takeUnless { it.optString("version") == edition } }

    private fun editNovelPosition(directory: ProjectDirectory, book: ResourceRef, edit: (JSONObject?) -> JSONObject?) {
        val key = novelProgressKey(directory, book) ?: return
        viewModelScope.launch {
            novelProgressLock.withLock {
                if (key != novelProgressKey(directory, book)) return@withLock
                withContext(Dispatchers.IO) {
                    bestEffort("Save reading progress") {
                        val all = store.readPrivate("novel-progress")?.let(::JSONObject) ?: JSONObject()
                        val previous = all.optJSONObject(key)
                        val next = edit(previous)
                        if (previous?.toString() == next?.toString()) return@bestEffort
                        all.remove(key)
                        val oldKeys = all.keys().asSequence().toList()
                        for (old in oldKeys.take((oldKeys.size - 127).coerceAtLeast(0))) all.remove(old)
                        if (next != null) all.put(key, next)
                        store.writePrivate("novel-progress", all.toString())
                    }
                }
            }
        }
    }
    internal suspend fun novelContents(directory: ProjectDirectory, book: ResourceRef, version: String?, offset: Int): com.shadow.bot.NovelContents {
        val repo = checkNotNull(repository)
        return repo.novelContents(directory, book, version, offset).also { check(repo === repository && !mutable.value.connecting) }
    }
    internal suspend fun novelText(directory: ProjectDirectory, book: ResourceRef, version: String, chapter: String, part: Int, hash: String?): com.shadow.bot.NovelText {
        val repo = checkNotNull(repository)
        return repo.novelText(directory, book, version, chapter, part, hash).also { check(repo === repository && !mutable.value.connecting) }
    }

    private var recentDirectory: ProjectDirectory? = null
    private val summaries = mutableMapOf<String, RecentReading<List<ProjectRecord>>>()
    internal fun projectSummary(directory: ProjectDirectory, project: EcosystemProject): RecentReading<List<ProjectRecord>> {
        if (recentDirectory != directory) { summaries.clear(); recentDirectory = directory }
        return summaries.getOrPut(project.id) { RecentReading() }
    }
    private var directRevision: Pair<Long, Int>? = null
    private var directTrades = RecentReading<List<OverviewRow>>()
    internal fun directTradeSummary(revision: Pair<Long, Int>): RecentReading<List<OverviewRow>> {
        if (directRevision != revision) { directTrades = RecentReading(); directRevision = revision }
        return directTrades
    }
    internal fun invalidateRecentRecords() {
        summaries.values.forEach { it.invalidate() }
        directTrades.invalidate()
    }

    internal suspend fun readProjectPreview(directory: ProjectDirectory, project: EcosystemProject): ProjectPreview {
        val repo = checkNotNull(repository) { "请先连接助手服务。" }
        return repo.readProjectPreview(directory, project).also {
            check(repository === repo && !mutable.value.connecting) { "助手连接已变化，请重新读取。" }
        }
    }
    internal suspend fun readResourceList(directory: ProjectDirectory, project: EcosystemProject, cursor: String?): ResourceListPage {
        val repo = checkNotNull(repository) { "请先连接助手服务。" }
        return repo.readResourceList(directory, project, cursor).also {
            check(repository === repo && !mutable.value.connecting) { "助手连接已变化，请重新读取。" }
        }
    }
    internal suspend fun readProjectActivity(directory: ProjectDirectory, project: EcosystemProject): ProjectActivity {
        val repo = checkNotNull(repository) { "请先连接助手服务。" }
        return repo.readProjectActivity(directory, project).also {
            check(repository === repo && !mutable.value.connecting) { "助手连接已变化，请重新读取。" }
        }
    }
    internal suspend fun readResource(directory: ProjectDirectory, ref: ResourceRef): ResourcePage {
        val repo = checkNotNull(repository) { "请先连接助手服务。" }
        return repo.readResource(directory, ref).also {
            check(repository === repo && !mutable.value.connecting) { "助手连接已变化，请重新读取。" }
        }
    }
    internal val activeGatewayId get() = attachedSession?.id

    internal suspend fun matchedLifeOwner(directory: ProjectDirectory): com.shadow.life.ProductSession {
        val repo = checkNotNull(repository)
        val app = getApplication<com.shadow.life.ShadowApp>()
        val owner = withContext(Dispatchers.IO) { app.sessions.active() } ?: error("请先登录生活账号。")
        val scope = repo.readLifeSource(directory)
        check(scope == owner.cardScope()) { "助手和生活工作区使用了不同的数据来源。" }
        withContext(Dispatchers.IO) { app.checkLifeAccount(owner) }
        check(repository === repo && state.value.bot.projectDirectory == directory && !state.value.connecting)
        return owner
    }

    internal fun beginLife(direct: Boolean): Boolean {
        if (LifeReturn.read(savedNavigation[lifeResultKey]) != null) return false
        val ticket = LifeReturn.launch(state.value, activeGatewayId, direct)
        if (ticket.requiresEntry && ticket.entry == null) { shareError("请先重新打开原聊天。"); return false }
        savedNavigation[lifeResultKey] = ticket.bundle()
        restoringLife = false
        return true
    }

    internal fun cancelLifeLaunch() {
        savedNavigation.remove<Bundle>(lifeResultKey)
        shareError("无法打开生活工作区，请重新打开。")
    }

    internal fun switchFromLife(destination: LifeShellDestination) {
        if (LifeReturn.read(savedNavigation[lifeResultKey]) == null) return
        savedNavigation.remove<Bundle>(lifeResultKey)
        restoringLife = false
        when (destination) {
            LifeShellDestination.Overview -> navigate(Destination.Ecosystem)
            LifeShellDestination.Assistant -> {
                if (state.value.destination != Destination.Chat) enterAssistant()
            }
        }
    }

    internal fun finishLife(hasCard: Boolean, data: Intent?) {
        val ticket = LifeReturn.read(savedNavigation[lifeResultKey])
        if (ticket == null) { if (hasCard) shareError("无法恢复原会话，请从生活页重新选择资料卡。"); return }
        val project = data?.getStringExtra(com.shadow.app.life.LIFE_HOST_PROJECT).takeIf { hasCard }
        val result = runCatching {
            if (!hasCard) null else {
                require(ticket.gateway != null && data?.getStringExtra(LifeWorkspaceActivity.GATEWAY_SESSION) == ticket.gateway)
                if (project != null) {
                    require(com.shadow.app.life.lifeHostProjectIds.containsValue(project) && !data.hasExtra(LifeWorkspaceActivity.CARD_KIND))
                    require(!data.getStringExtra(LifeWorkspaceActivity.CARD_SCOPE).isNullOrBlank())
                    null
                } else ResourceRef(requireNotNull(data.getStringExtra(LifeWorkspaceActivity.CARD_KIND)),
                    requireNotNull(data.getStringExtra(LifeWorkspaceActivity.CARD_ID)),
                    requireNotNull(data.getStringExtra(LifeWorkspaceActivity.CARD_SCOPE)), data.getStringExtra(LifeWorkspaceActivity.CARD_PARENT))
            }
        }
        if (result.isFailure) {
            savedNavigation.remove<Bundle>(lifeResultKey)
            shareError("生活资料来源已变化，请重新打开。")
            return
        }
        val returned = ticket.copy(returned = true, card = result.getOrNull(), project = project, projectScope = data?.getStringExtra(LifeWorkspaceActivity.CARD_SCOPE).takeIf { project != null })
        savedNavigation[lifeResultKey] = returned.bundle()
        consumeLife(returned)
    }

    private fun consumeLife(ticket: LifeReturn) {
        if (!ticket.returned || lifeJob?.isActive == true) return
        val restored = restoringLife
        val startingEpoch = navigationEpoch
        lifeJob = viewModelScope.launch {
            try {
                check(activeGatewayId == ticket.gateway)
                if (restored) check(startingEpoch == 0L || ticket.accepts(state.value, ticket.from))
                if (restored && ticket.gateway != null) {
                    val repo = requireNotNull(repository)
                    val ready = withTimeoutOrNull(30_000) {
                        repo.state.first { it.connected || it.needsLogin || it.offline || it.error != null || it.syncIssue != null }
                    }
                    check(ready?.connected == true && !ready.offline && !ready.needsLogin && ready.syncIssue == null &&
                        repo === repository && activeGatewayId == ticket.gateway && navigationEpoch == startingEpoch)
                    ticket.entry?.let { entry ->
                        check(ready.roles.any { it.id == entry })
                        if (repo.state.value.selected != entry) repo.select(entry)
                        check(repo.state.value.selected == entry && navigationEpoch == startingEpoch)
                        if (ticket.query != null) repo.searchMessages(ticket.query)
                        ticket.anchor?.let { repo.openMessageContext(it) }
                        check(repo === repository && repo.state.value.selected == entry && navigationEpoch == startingEpoch)
                    }
                    mutable.value = mutable.value.copy(bot = repo.state.value)
                } else if (!restored) {
                    check(ticket.accepts(state.value, ticket.from))
                }
                check(navigationEpoch == startingEpoch && activeGatewayId == ticket.gateway)
                if (state.value.destination != ticket.back) navigate(ticket.back)
                ticket.project?.let { id ->
                    val current=state.value
                    val directory=requireNotNull(current.bot.projectDirectory)
                    check(current.assistantOnline)
                    check(directory.nativeResources && directory.projects.any { it.id==id && (it.preview!=null || it.weightTrend) })
                    val epoch=navigationEpoch
                    val owner=matchedLifeOwner(directory)
                    check(owner.cardScope()==ticket.projectScope && activeGatewayId==ticket.gateway && state.value.bot.projectDirectory==directory &&
                        navigationEpoch==epoch && ticket.accepts(state.value,ticket.back))
                    navigate(Destination.Project(id, picking = ticket.entry != null, origin = ticket.back as? Destination.Module ?: Destination.Ecosystem))
                    return@launch
                }
                val card = ticket.card ?: return@launch
                val directory = requireNotNull(state.value.bot.projectDirectory)
                val returnEpoch = navigationEpoch
                val owner = matchedLifeOwner(directory)
                check(owner.cardScope() == card.lifeSourceScope)
                check(card.supportsLifeCard(state.value.bot.capabilities))
                val page = readResource(directory, card)
                withContext(Dispatchers.IO) { getApplication<com.shadow.life.ShadowApp>().checkLifeAccount(owner) }
                check(activeGatewayId == ticket.gateway && navigationEpoch == returnEpoch && ticket.accepts(state.value, ticket.back))
                if (ticket.entry != null) {
                    val latest = state.value
                    check(canDiscuss() && latest.bot.projectDirectory == directory && "lifeSource" in latest.bot.capabilities)
                    val updated = latest.resourceDrafts + (ticket.entry to ResourceDraft(card, page.title.take(160)))
                    if (saveDrafts(latest.copy(resourceDrafts = updated))) {
                        navigate(Destination.Chat)
                    }
                } else shareResource(card, page.title)
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { shareError("原聊天、生活账号或助手连接已变化。请从原聊天重新打开资料卡。") }
            finally {
                if (isActive) { savedNavigation.remove<Bundle>(lifeResultKey); restoringLife = false }
            }
        }
    }

    fun openProjectResource(directory: ProjectDirectory, ref: ResourceRef) {
        val current=state.value
        if(current.connecting || current.bot.projectDirectory!=directory)return
        if(ref!=ResourceRef.weightTrend || DATED_WEIGHT_TREND !in current.bot.capabilities) {
            openResource(ref)
            return
        }
        val epoch=navigationEpoch
        val through=java.time.LocalDate.now()
        val repo=repository ?: return
        viewModelScope.launch {
            try {
                val scope=repo.readLifeSource(directory)
                val target=ResourceRef.weightTrendEnding(through).copy(lifeSourceScope=scope)
                if(repository===repo && navigationEpoch==epoch && !state.value.connecting &&
                    state.value.bot.projectDirectory==directory && target.supportsLifeCard(state.value.bot.capabilities))
                    openResource(target)
            } catch(cancel:CancellationException){throw cancel}
            catch(_:Exception){if(navigationEpoch==epoch)shareError("无法核对体重趋势的生活账号，请重新读取。")}
        }
    }
    fun openResource(ref: ResourceRef) {
        val origin = mutable.value.destination
        if (origin !is Destination.Resource) navigate(Destination.Resource(ref, origin))
    }
    fun shareResource(ref: ResourceRef, title: String = "") {
        val state = mutable.value
        if (state.connecting || state.bot.needsLogin || !canDiscuss()) return
        if ("nativeResources" !in state.bot.capabilities) { shareError("当前服务尚未支持项目卡片。"); return }
        if (!ref.supportsLifeCard(state.bot.capabilities)) { shareError("当前连接无法核对这张生活卡片。"); return }
        val card = ResourceDraft(ref, title.take(160))
        val origin = (state.destination as? Destination.Resource)?.origin ?: state.destination
        val fromChat = origin == Destination.ResourcePicker || origin is Destination.Project && origin.picking ||
            origin in setOf(Destination.Chat, Destination.MessageContext, Destination.Search)
        if (fromChat) {
            val entry = state.bot.selected ?: return
            if (saveDrafts(state.copy(resourceDrafts = state.resourceDrafts + (entry to card)))) navigate(Destination.Chat)
        } else {
            mutable.value = state.copy(sharedResource = card, sharedText = null, sharedUris = emptyList(), systemShare = false)
            navigate(Destination.Conversations)
        }
    }
    fun removeResourceDraft() {
        val state = mutable.value
        val entry = state.bot.selected ?: return
        saveDrafts(state.copy(resourceDrafts = state.resourceDrafts - entry))
    }
    fun beginDictation() { stopSpeaking(); dictationEntry = mutable.value.bot.selected; dictationServer = mutable.value.baseUrl }
    private fun speechStatus(phase: SpeechPhase, error: String?) {
        mutable.value = mutable.value.copy(speechPhase = phase,
            speakingMessageId = spokenMessage.takeUnless { phase == SpeechPhase.Idle }, notice = error ?: mutable.value.notice)
    }

    fun speak(text: String, messageId: String? = null) {
        if (text.isBlank()) return
        stopSpeaking()
        if (speech?.failed == true) {
            speech?.close()
            speech = null
        }
        if (speech == null) speech = DeviceSpeech(getApplication()) { active, error ->
            if (spokenText != null) speechStatus(active, error)
        }
        spokenMessage = messageId
        spokenText = text
        speech?.speak(text)
    }
    fun companionVoice(messageId: String) {
        val entry = mutable.value.bot.selected ?: return
        val session = store.read().session ?: return
        val grant = session.device ?: run { shareError("请重新连接，以启用设备会话和伙伴音色。"); return }
        stopSpeaking(); spokenMessage = messageId
        companionPlayback = CompanionPlayback(getApplication(), authenticatedApi(getApplication(), store, session), grant, viewModelScope) { active, error ->
            if (spokenMessage == messageId && spokenText == null) speechStatus(active, error)
        }.also { it.play(entry, messageId) }
    }
    fun stopSpeaking() {
        spokenText = null
        spokenMessage = null
        speech?.stop()
        companionPlayback?.stop()
        companionPlayback = null
        if (mutable.value.speechPhase != SpeechPhase.Idle) speechStatus(SpeechPhase.Idle, null)
    }
    fun interruptCompanionVoice() {
        val entry = mutable.value.bot.selected ?: return
        val session = store.read().session ?: return
        stopSpeaking()
        viewModelScope.launch { try {
            val api = authenticatedApi(getApplication(), store, session)
            val playback = api.playback(entry)
            if (playback.state in setOf("playing", "preparing")) api.playbackCommand(playback, "interrupt")
            if (store.read().session?.id == session.id) shareError("伙伴语音已停止。")
        } catch (_: Exception) { if (store.read().session?.id == session.id) shareError("未能确认其他设备的播放状态，请稍后重试。") } }
    }
    fun loadDevices() {
        if (mutable.value.deviceBusy || mutable.value.deviceLoading) return
        val session = store.read().session ?: return
        mutable.value = mutable.value.copy(deviceLoading = true)
        viewModelScope.launch {
            try {
                val devices = authenticatedApi(getApplication(), store, session).devices()
                if (store.read().session?.id == session.id) mutable.value = mutable.value.copy(devices = devices)
            } catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) {
                if (store.read().session?.id == session.id) shareError((error as? ApiFailure)?.message ?: "暂时无法读取设备，下拉重试。")
            } finally {
                if (store.read().session?.id == session.id) mutable.value = mutable.value.copy(deviceLoading = false)
            }
        }
    }
    fun revokeDevice(device: BotDevice) {
        if (mutable.value.deviceBusy || mutable.value.deviceLoading || mutable.value.connecting) return
        val session = store.read().session ?: return
        mutable.value = mutable.value.copy(deviceBusy = true)
        viewModelScope.launch { try {
            authenticatedApi(getApplication(), store, session).revokeDevice(device)
            if (store.read().session?.id == session.id) {
                if (device.current) { stopSpeaking(); RealtimePush.disable(getApplication()); store.clearCache(); repository?.refresh() }
                shareError(if (device.current) "本机设备会话已撤销，请重新登录。草稿与待发记录已保留。" else "已撤销该设备的 Bot 会话。")
            }
        } catch (cancel: CancellationException) { throw cancel } catch (error: Exception) { if (store.read().session?.id == session.id) shareError((error as? ApiFailure)?.message ?: "撤销结果未确认，请刷新设备列表核对。") }
        finally { mutable.value = mutable.value.copy(deviceBusy = false) }
        if (store.read().session?.id == session.id && !device.current) loadDevices()
        }
    }
    fun enableRealtimePush(activity: android.app.Activity) {
        val session = store.read().session ?: return
        viewModelScope.launch { try {
            val config = authenticatedApi(getApplication(), store, session).pushConfig()
            if (store.read().session?.id == session.id) RealtimePush.enable(activity, session, config, ::shareError)
        } catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { shareError("实时通知尚不可用，请检查设备会话和服务设置。") } }
    }
    fun dictate(text: String) {
        val entry = dictationEntry; dictationEntry = null
        if (entry == null || mutable.value.bot.selected != entry || dictationServer != mutable.value.baseUrl) { shareError("聊天已切换，请在原聊天重新输入语音。"); return }
        try { draft(SharedText.append(mutable.value.drafts[entry].orEmpty(), text)) }
        catch (_: IllegalArgumentException) { shareError("识别内容过长，请分段输入。"); }
    }
    override fun onCleared() {
        if (monitoringNetwork) {
            try { connectivity.unregisterNetworkCallback(networkCallback) } catch (_: IllegalArgumentException) { }
        }
        mutable.value.attachmentPreview?.close()
        attachedSession?.let { session ->
            try { textBuffer.flush(session) } catch (_: Exception) { /* Continue releasing playback resources. */ }
        }
        companionPlayback?.stop()
        speech?.close()
    }
    private val uploads = mutableMapOf<String, Job>()
    private val uploadLimit = Semaphore(1)
    private val imageReads = Semaphore(2)
    private val thumbnails = android.util.LruCache<Attachment, android.graphics.Bitmap>(32)
    init {
        restoreConnection(coldStart = true)
        LifeReturn.read(savedNavigation[lifeResultKey])?.let(::consumeLife)
    }
    private fun clearAttachedConnection() {
        thumbnails.evictAll()
        mutable.value.attachmentPreview?.close()
        collector?.cancel()
        attachRead?.cancel()
        foregroundRead?.cancel()
        detailLoad?.cancel()
        polling?.cancel()
        mutation?.cancel()
        artifactExport?.cancel()
        artifactPicker = null
        uploads.values.forEach { it.cancel() }
        uploads.clear()
        summaries.clear()
        repository = null
        attachedSession = null
        lastSelectedEntry = null
        dictationEntry = null
        personaEditorEpoch++
        personaImportTarget = null
        personaExportTarget = null
        bestEffort("Stop playback") { stopSpeaking() }
    }
    private fun restoreConnection(coldStart: Boolean = false, cleanupIncomplete: Boolean = false, reconnecting: Boolean = false) {
        try {
            val saved = store.read()
            val session = saved.session
            if (session == null || session.usesShadowAccount() && !session.belongsTo(getApplication<Application>().shadowAccount())) {
                clearAttachedConnection()
                mutable.value = ScreenState()
            } else attach(saved, coldStart, reconnecting)
            if (cleanupIncomplete) mutable.value = mutable.value.copy(notice = "当前连接已保存，部分旧缓存未能清理。")
            if (coldStart) pruneAttachments()
        } catch (_: Exception) {
            clearAttachedConnection()
            mutable.value = ScreenState(destination = Destination.Settings, storageError = true, notice = "无法读取已保存的连接。请点刷新重新读取本机资料。")
        }
    }
    private fun attach(saved: SavedState, coldStart: Boolean, reconnecting: Boolean) {
        thumbnails.evictAll()
        stopSpeaking()
        val session = requireNotNull(saved.session)
        val api = authenticatedApi(getApplication(), store, session)
        val keepShare = attachedSession?.canKeepData(session) != false
        val previous = mutable.value
        val sameOwner = reconnecting && attachedSession?.let {
            runCatching { it.onShadowLosnaBase(session.baseUrl).canKeepData(session) }.getOrDefault(false)
        } == true
        val keepPage = sameOwner || reconnecting && (previous.destination.clearsChatSelection ||
            previous.destination in setOf(Destination.Library, Destination.Investments, Destination.Settings) ||
            previous.destination is Destination.InvestmentTrade || previous.destination is Destination.InvestmentHolding ||
            previous.destination is Destination.InvestmentSearch)
        bestEffort("Schedule background checks") { BackgroundChecks.bind(getApplication(), attachedSession, session, coldStart) }
        mutable.value.attachmentPreview?.close()
        artifactPicker = null
        attachedSession = session
        attachRead?.cancel()
        detailLoad?.cancel()
        dictationEntry = null
        personaEditorEpoch++
        personaImportTarget = null
        personaExportTarget = null
        bestEffort("Reconnect push") { RealtimePush.reconnect(getApplication()) }
        uploads.values.forEach { it.cancel() }; uploads.clear()
        polling?.cancel(); collector?.cancel(); repository?.clearMemories(close = true); repository?.clearWorks(close = true)
        repository?.clearBrowser(close = true); repository?.clearCommitments(close = true)
        repository?.clearGrowth(close = true)
        summaries.clear()
        val restoredPage = previous.reconnectPage()
        val restoreWork = sameOwner && restoredPage in setOf(Destination.WorkDetail, Destination.ArtifactPreview)
        val entry = (previous.bot.selected ?: lastSelectedEntry).takeIf { sameOwner && !restoredPage.clearsChatSelection }
        lastSelectedEntry = entry
        val repo = BotRepository(api, store, entry,
            previous.viewedWorkId.takeIf { restoreWork },
            previous.viewedArtifactId.takeIf { restoreWork && restoredPage == Destination.ArtifactPreview })
        repository = repo
        mutable.value = ScreenState(bot = repo.state.value, deviceManaged = session.device != null, baseUrl = session.baseUrl, loginName = session.oidc?.name,
            directGateway = session.gateway != null, shadowAssistant = session.usesShadowAccount(),
            destination = if (keepPage) restoredPage else if (coldStart) Destination.Ecosystem else Destination.Conversations,
            connecting = reconnecting,
            viewedWorkId = previous.viewedWorkId.takeIf { sameOwner }, viewedArtifactId = previous.viewedArtifactId.takeIf { sameOwner },
            workOrigin = if (sameOwner) previous.workOrigin else Destination.Progress,
            artifactOrigin = if (sameOwner) previous.artifactOrigin else Destination.WorkDetail,
            messageContextOrigin = if (sameOwner) previous.messageContextOrigin else Destination.Search,
            persona = previous.persona.takeIf { sameOwner }, personaDraft = previous.personaDraft.takeIf { sameOwner },
            searchOrigin = if (keepPage) previous.searchOrigin else Destination.Ecosystem,
            contactsOrigin = if (keepPage) previous.contactsOrigin else Destination.Ecosystem,
            agendaOpened = previous.agendaOpened,
            agendaCommitmentId = previous.agendaCommitmentId.takeIf { sameOwner },
            toolOrigin = if (sameOwner) previous.toolOrigin else Destination.Chat,
            investmentStart = if (keepPage) previous.investmentStart else "overview",
            librarySites = previous.librarySites && keepPage,
            investmentOrigin = if (keepPage) previous.investmentOrigin else Destination.Ecosystem,
            chatOrigin = if (sameOwner) previous.chatOrigin else Destination.Conversations,
            settingsOrigin = if (keepPage) previous.settingsOrigin else Destination.Ecosystem,
            libraryOrigin = if (sameOwner || previous.libraryOrigin.isHomeTab) previous.libraryOrigin else Destination.Profile,
            libraryIncomingText = previous.libraryIncomingText.takeIf { keepShare },
            sharedText = mutable.value.sharedText.takeIf { keepShare }, sharedUris = if (keepShare) mutable.value.sharedUris else emptyList(),
            sharedResource = mutable.value.sharedResource.takeIf { keepShare }, resourceDrafts = saved.resourceDrafts,
            systemShare = keepShare && mutable.value.systemShare,
            drafts = saved.drafts, workDrafts = saved.workDrafts, commitmentDrafts = saved.commitmentDrafts,
            attachmentDrafts = saved.attachmentDrafts,
            attachmentPreview = null)
        collector = viewModelScope.launch { repo.state.collect { bot ->
            if (!bot.needsLogin && !mutable.value.destination.clearsChatSelection) lastSelectedEntry = bot.selected
            if (bot.needsLogin || bot.projectDirectory != recentDirectory) summaries.clear()
            if (bot.needsLogin || mutable.value.bot.selected != bot.selected || "attachments" !in bot.capabilities) thumbnails.evictAll()
            if (bot.needsLogin || spokenText != null && bot.messages.none { it.text == spokenText } || spokenMessage != null && bot.messages.none { it.id == spokenMessage && it.role == "assistant" }) stopSpeaking()
            val prior = mutable.value.bot
            val reference = mutable.value.materials[bot.selected]
            if (bot.needsLogin || prior.asideScope != bot.asideScope || prior.selected != bot.selected ||
                reference?.id != null && bot.messages.none {
                    it.id == reference.id && it.role == reference.role && it.version == reference.version &&
                        it.projectId == null
                })
                mutable.value = mutable.value.copy(materials = emptyMap(), temporaryAnswer = null)
            val current = if (bot.needsLogin) mutable.value.copy(bot = bot, devices = emptyList(), persona = null, personaDraft = null)
                else mutable.value.copy(bot = bot)
            val preview = current.attachmentPreview?.takeIf { it.source.visible(current, it.attachment) }
            if (preview == null) current.attachmentPreview?.close()
            val waiting = current.replyWait?.takeUnless { request ->
                bot.needsLogin || bot.selected == request.entryId &&
                    (bot.liveReply != null || bot.latestAssistantReplyId()?.let { it != request.lastReplyId } == true)
            }
            mutable.value = current.copy(replyWait = waiting, attachmentPreview = preview)
        } }
        val epoch = navigationEpoch
        attachRead = viewModelScope.launch {
            repo.refresh()
            if (!sameOwner || repository !== repo || epoch != navigationEpoch || !repo.state.value.connected ||
                repo.state.value.offline || repo.state.value.needsLogin) return@launch
            when (mutable.value.destination) {
                Destination.Persona -> if (mutable.value.persona == null) loadPersona()
                Destination.Progress -> openWorks()
                Destination.Memories -> searchMemories(previous.bot.memoryBrowser.query, previous.bot.memoryBrowser.kind)
                Destination.Browser -> openBrowser()
                Destination.Commitments -> openCommitments()
                Destination.Growth -> openGrowth()
                Destination.MessageContext -> previous.bot.messageContext
                    ?.takeIf { it.entryId == repo.state.value.selected }
                    ?.let { repo.openMessageContext(it.anchor) }
                Destination.Settings -> if ("deviceSessions" in repo.state.value.capabilities) loadDevices()
                else -> Unit
            }
        }
        startPolling()
    }

    internal fun connectShadowAssistant() { startShadowConnection() }

    private fun recoverShadowConnection(): Boolean {
        if (triedAutomaticConnection || !startShadowConnection()) return false
        triedAutomaticConnection = true
        return true
    }

    private fun startShadowConnection(): Boolean {
        if (!shadowAccountConfigured || shadowConnection?.isActive == true || mutable.value.connecting ||
            mutable.value.storageError || mutable.value.bot.busy || mutation?.isActive == true) return false
        val app = getApplication<Application>()
        val owner = app.shadowAccount() ?: return false
        val previous = runCatching { store.read() }.getOrElse { return false }.session
        val rejected = mutable.value.bot.needsLogin && previous?.usesShadowAccount() == true
        if (previous?.gateway != null || previous?.usesShadowAccount() == true && previous.belongsTo(owner) &&
            requireNotNull(previous.device).expiresAt > System.currentTimeMillis() && !rejected) return false
        val origin = mutable.value.destination
        val oldRepo = repository
        mutable.value = mutable.value.copy(connecting = true, notice = null)
        attachRead?.cancel()
        foregroundRead?.cancel()
        polling?.cancel()
        detailLoad?.cancel()
        shadowConnection = viewModelScope.launch {
            try {
                attachedSession?.let { check(flushText(it)) }
                val cleaned = withContext(Dispatchers.IO) {
                    val next = connectShadowLosna(app, store, owner, previous, replaceDevice = rejected)
                    val migrated = previous?.onShadowLosnaBase(next.baseUrl)
                    store.update { current ->
                        owner.requireCurrent(app)
                        check(current.session == previous) { "助手连接已切换。" }
                        current.copy(session = migrated).withConnection(next)
                    }
                    val keepData = migrated?.canKeepData(next) == true
                    runCatching { store.cleanConnectionFiles(app.cacheDir, changedAccount = !keepData) }.getOrDefault(false)
                }
                restoreConnection(coldStart = true, cleanupIncomplete = !cleaned, reconnecting = true)
            } catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) {
                mutable.value = mutable.value.copy(notice = error.message ?: "暂时无法用 Shadow 登录连接助手。")
            } finally {
                mutable.value = mutable.value.copy(connecting = false)
                if (repository === oldRepo && mutable.value.destination != origin && oldRepo != null) {
                    val destination = mutable.value.destination
                    val epoch = navigationEpoch
                    if (destination.clearsChatSelection && oldRepo.state.value.selected != null) {
                        viewModelScope.launch { oldRepo.select(null, stillRequested = { repository === oldRepo && epoch == navigationEpoch }) }
                    }
                    if (foreground && !oldRepo.state.value.needsLogin) refreshVisibleBrowser(destination)
                }
                startPolling()
            }
        }
        return true
    }
    fun beginUnifiedLogin(address: String): String? {
        if (mutable.value.connecting || mutable.value.storageError || mutable.value.bot.busy || mutation?.isActive == true) return null
        return try {
            val base = HttpProductApi.normalizeBase(address)
            val saved = store.read()
            require(saved.pending.isEmpty() || saved.session?.let { it.baseUrl == base && it.gateway == null } == true) { "请先处理原服务的待发记录。" }
            attachRead?.cancel(); foregroundRead?.cancel(); polling?.cancel(); detailLoad?.cancel()
            uploads.values.forEach { it.cancel() }; uploads.clear()
            mutable.value = mutable.value.copy(connecting = true, notice = null)
            base
        } catch (error: Exception) { mutable.value = mutable.value.copy(notice = error.message ?: "无法开始登录。"); null }
    }
    fun finishUnifiedLogin(success: Boolean, cleanupIncomplete: Boolean = false) {
        mutable.value = mutable.value.copy(connecting = false)
        val unchanged = runCatching {
            val saved = store.read().session
            if (saved == null) attachedSession == null else saved.sameConnection(attachedSession)
        }.getOrDefault(false)
        if (success || !unchanged) restoreConnection(cleanupIncomplete = cleanupIncomplete)
        else mutable.value = mutable.value.copy(notice = "登录未完成。")
        startPolling()
    }
    fun connect(address: String, token: String, directGateway: Boolean = false) {
        if (mutable.value.connecting || mutable.value.storageError || mutable.value.bot.busy || mutation?.isActive == true) return
        mutable.value = mutable.value.copy(connecting = true, notice = null)
        polling?.cancel()
        viewModelScope.launch {
            try {
                val base = HttpProductApi.normalizeBase(address)
                val previous = store.read()
                require(previous.pending.isEmpty() || previous.session?.let {
                    it.baseUrl == base && (it.gateway != null) == directGateway && it.oidc == null
                } == true) { "请先处理原连接的待发消息，再更换连接。" }
                val session = if (directGateway) {
                    val api = HttpProductApi.from(Session(base, emptyList(), gateway = GatewayAccess(token.trim())))
                    api.verifyGateway()
                } else {
                    val api = HttpProductApi.from(Session(base, emptyList()))
                    api.login(token)
                    val signedIn = api.session()
                    previous.withConnection(signedIn)
                    enrollMobile(api, signedIn)
                }
                var keepData = false
                store.update { current ->
                    require(current.session?.id == previous.session?.id) { "连接已变更，请重试。" }
                    keepData = current.session?.canKeepData(session) == true
                    current.withConnection(session)
                }
                val cleaned = runCatching { store.cleanConnectionFiles(getApplication<Application>().cacheDir, changedAccount = !keepData) }.getOrDefault(false)
                restoreConnection(cleanupIncomplete = !cleaned)
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) { mutable.value = mutable.value.copy(notice = when(error) {
                is ApiFailure, is IllegalArgumentException -> error.message
                else -> if (directGateway) "连接未成功，请检查 Product API 地址和网关访问令牌。" else "连接未成功，请检查网络、DSH 地址和启动口令。"
            }) } finally { mutable.value = mutable.value.copy(connecting = false); startPolling() }
        }
    }
    fun signOutAll() {
        if (mutable.value.connecting || mutable.value.storageError) return
        val app = getApplication<Application>()
        mutable.value = mutable.value.copy(connecting = true)
        viewModelScope.launch {
            try {
                attachedSession?.let { check(flushText(it)) }
                withContext(Dispatchers.IO) {
                    store.update(SavedState::parkForLogout)
                    com.shadow.auth.BrowserLogin.invalidate(app)
                    store.writePrivate("oidc-login", "{}")
                    store.writePrivate(shadowDeviceAttempt, "{}")
                    FoliantClient.logout(store)
                    (app as? com.shadow.life.ShadowApp)?.let { life ->
                        val owner = life.sessions.active()
                        life.sessions.logoutAll()
                        owner?.let { com.shadow.life.NotificationSyncScheduler.cancel(life, it.accountId) }
                        life.stopService(Intent(life, com.shadow.life.ScaleScanService::class.java))
                    }
                    RealtimePush.disable(app)
                    BackgroundChecks.configure(app, false)
                    check(store.cleanConnectionFiles(app.cacheDir, changedAccount = true))
                }
                holdingMemory.select(null)
                overviewMemory.clear()
                clearAttachedConnection()
                mutable.value = ScreenState(notice = "已退出本机统一账号。")
            } catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) { restoreConnection(); shareError(error.message ?: "退出未完成，请重试。") }
        }
    }

    fun cancelDisconnect() { mutable.value = mutable.value.copy(confirmingDraftRemoval = false) }
    fun disconnect(discardDrafts: Boolean = false) {
        attachedSession?.let { owner -> if (runCatching { textBuffer.flush(owner) }.isFailure) { shareError("请先保存当前草稿。"); return } }
        if (mutable.value.connecting || mutable.value.bot.busy || mutable.value.storageError || mutation?.isActive == true) return
        try {
            val saved = store.read()
            if (saved.pending.isNotEmpty()) {
                mutable.value = mutable.value.copy(notice = "请先处理待发记录，再断开本机连接。")
                return
            }
            if (saved.hasAssistantDrafts && !(discardDrafts && mutable.value.confirmingDraftRemoval)) {
                mutable.value = mutable.value.copy(confirmingDraftRemoval = true)
                return
            }
            store.update { current ->
                require(current == saved) { "助手资料已变化，请重新断开。" }
                SavedState(parked = current.parked)
            }
            clearAttachedConnection()
            mutable.value = ScreenState()
            val resetPush = runCatching { RealtimePush.disable(getApplication()) }.isSuccess
            val resetBackground = runCatching { BackgroundChecks.configure(getApplication(), false) }.isSuccess
            val resetLogin = runCatching { store.writePrivate("oidc-login", "{}") }.isSuccess
            val cleaned = runCatching { store.cleanConnectionFiles(getApplication<Application>().cacheDir, changedAccount = true) }.getOrDefault(false)
            if (!cleaned || !resetPush || !resetBackground || !resetLogin) mutable.value = mutable.value.copy(notice = "已断开连接，部分本机缓存或提醒未能清理。")
        } catch (_: Exception) { mutable.value = mutable.value.copy(notice = "未能清除本地会话，请稍后重试。") }
    }
    fun foreground(active: Boolean) {
        if (foreground == active) return
        foreground = active
        BackgroundChecks.visibility(getApplication(), active)
        if (!active) {
            attachedSession?.let { owner -> viewModelScope.launch { flushText(owner) } }
            stopSpeaking()
            repository?.clearLiveReply()
            polling?.cancel()
            polling = null
            foregroundRead?.cancel()
            detailLoad?.cancel()
            if (monitoringNetwork) bestEffort("Unregister network callback") { connectivity.unregisterNetworkCallback(networkCallback) }
            monitoringNetwork = false
            return
        }
        monitoringNetwork = runCatching { connectivity.registerDefaultNetworkCallback(networkCallback) }.isSuccess
        triedAutomaticConnection = false
        val owner = getApplication<Application>().shadowAccount()
        FoliantClient.observeShadowAccount(owner)
        if (mutable.value.connecting) return
        if (attachedSession?.let { it.usesShadowAccount() && !it.belongsTo(owner) } == true)
            restoreConnection(coldStart = true)
        if (recoverShadowConnection()) return
        bestEffort("Reconnect push") { RealtimePush.reconnect(getApplication()) }
        val repo = repository
        foregroundRead = viewModelScope.launch {
            val initialRead = attachRead?.takeIf { it.isActive }
            if (initialRead != null) initialRead.join() else repo?.refresh(silent = true)
            if (!foreground || repository !== repo || mutable.value.connecting) return@launch
            if (repo?.state?.value?.needsLogin == true && recoverShadowConnection()) return@launch
            refreshVisibleBrowser(mutable.value.destination)
            startPolling()
        }
    }
    private fun refreshVisibleBrowser(destination: Destination) {
        when (destination) {
            Destination.Memories -> {
                val browser = repository?.state?.value?.memoryBrowser
                if (browser?.detail != null) return
                if (browser != null && !browser.active) repository?.beginMemories(browser.query, browser.kind)
                viewModelScope.launch { repository?.loadMemories(silent = true) }
            }
            Destination.Progress -> openWorks()
            Destination.Browser -> openBrowser()
            Destination.Commitments -> openCommitments()
            Destination.Growth -> openGrowth()
            Destination.Persona -> if (mutable.value.persona == null) loadPersona()
            Destination.Settings -> if ("deviceSessions" in mutable.value.bot.capabilities) loadDevices()
            else -> Unit
        }
    }
    private fun startPolling() {
        polling?.cancel()
        if (!foreground || mutable.value.connecting) return
        polling = viewModelScope.launch {
            var failures = 0
            while (isActive) {
                val ui = mutable.value
                val streaming = ui.destination == Destination.Chat && "liveReplies" in ui.bot.capabilities &&
                    (ui.bot.liveReply != null || ui.replyWait?.let { !it.delayed && it.entryId == ui.bot.selected && ui.bot.pending.none { pending -> pending.entryId == ui.bot.selected } } == true)
                val interval = when {
                    failures > 0 -> minOf(60_000L, 4_000L shl minOf(failures, 4))
                    streaming -> 1_000L
                    ui.destination == Destination.Chat -> 5_000L
                    else -> 15_000L
                }
                delay(interval)
                if (mutable.value.bot.needsLogin && recoverShadowConnection()) return@launch
                if (!mutable.value.bot.needsLogin) {
                    repository?.poll()
                    if (mutable.value.bot.needsLogin && recoverShadowConnection()) return@launch
                    failures = if (mutable.value.bot.syncIssue == null && !mutable.value.bot.offline) 0 else failures + 1
                    if (mutable.value.destination == Destination.Memories && mutable.value.bot.memoryBrowser.detail == null)
                        repository?.loadMemories(silent = true)
                    if (mutable.value.destination == Destination.Progress) repository?.loadWorks(silent = true)
                    if (mutable.value.destination == Destination.Browser) repository?.loadBrowser(silent = true)
                    if (mutable.value.destination == Destination.Commitments) repository?.loadCommitments(silent = true)
                    if (mutable.value.destination == Destination.Growth) repository?.loadGrowth(silent = true)
                }
            }
        }
    }
    fun loadHistory() { viewModelScope.launch { repository?.loadHistory() } }
    internal suspend fun aside(scope: String, entry: String, message: Message, query: com.shadow.bot.AsideRequest) =
        checkNotNull(repository).aside(scope, entry, message, query)
    fun openMessageContext(message: Message) = openMessageContext(MessageRef(message.id, message.role))
    private fun openMessageContext(ref: MessageRef) {
        if (mutable.value.connecting) return
        mutable.value = mutable.value.copy(messageContextOrigin = mutable.value.destination)
        navigate(Destination.MessageContext)
        viewModelScope.launch { repository?.openMessageContext(ref) }
    }
    fun moreMessageContext(older: Boolean) { viewModelScope.launch { repository?.moreMessageContext(older) } }
    fun resetMessageContext() {
        val anchor = mutable.value.bot.messageContext?.anchor ?: return
        viewModelScope.launch { repository?.openMessageContext(anchor) }
    }
    fun clearMessageSearch() { repository?.clearMessageSearch() }
    fun searchMessages(query: String, more: Boolean = false) { viewModelScope.launch { repository?.searchMessages(query.trim(), more) } }
    fun refresh() {
        if (mutable.value.connecting) return
        if ((repository == null || mutable.value.bot.needsLogin) && startShadowConnection()) return
        if (mutable.value.storageError) restoreConnection() else viewModelScope.launch { repository?.refresh() }
    }
    internal fun refreshAssistantOnOpen() {
        val current = repository ?: return
        if (mutable.value.connecting || attachRead?.isActive == true || foregroundRead?.isActive == true) return
        val bot = mutable.value.bot
        if (bot.connected && !bot.needsLogin && !bot.busy) viewModelScope.launch { current.refresh(silent = true) }
    }
    fun openNotification(entry: String, sessionId: String?) {
        if (mutable.value.connecting || sessionId == null || attachedSession?.id != sessionId) return
        if (mutable.value.hasShare) return
        val epoch = ++navigationEpoch
        viewModelScope.launch {
            val repo = repository ?: return@launch
            repo.refresh(silent = true)
            if (repository !== repo || epoch != navigationEpoch || mutable.value.hasShare) return@launch
            repo.state.value.roles.find { it.id == entry }?.let(::open)
        }
    }
    fun enterAssistant(prompt: String? = null) {
        val current = mutable.value
        if (current.connecting) {
            if (prompt == null) navigate(Destination.Conversations)
            return
        }
        if (current.directGateway && current.bot.connected && "chat" !in current.bot.capabilities) {
            if (prompt == null) navigate(Destination.Conversations) else canDiscuss()
            return
        }
        val single = current.bot.roles.filterNot { it.archived }.singleOrNull()
        if (prompt != null) discussInAssistant(prompt)
        else if (single != null && current.bot.connected && !current.bot.needsLogin) open(single, current.destination)
        else navigate(Destination.Conversations)
        connectShadowAssistant()
    }

    fun open(role: BotRole) = open(role, Destination.Conversations)

    private fun open(role: BotRole, origin: Destination) {
        val request = mutable.value
        if (request.connecting) return
        val repo = repository ?: return
        val added = request.sharedUris.map { AttachmentDraft(UUID.randomUUID().toString(), it) }
        val epoch = ++navigationEpoch
        viewModelScope.launch {
            repo.select(role.id, stillRequested = {
                val now = mutable.value
                repository === repo && navigationEpoch == epoch && !now.connecting &&
                    now.sharedText == request.sharedText && now.sharedUris == request.sharedUris && now.sharedResource == request.sharedResource
            }, beforeSelect = { bot ->
                // Persist attachments only for the winning selection. Temporary material stays in memory.
                if (!request.hasShare) true else {
                    require(!bot.needsLogin && bot.roles.any { it.id == role.id && it.conversationId == role.conversationId }) {
                        "对话已变化，请重新选择伙伴。"
                    }
                    saveDrafts(mutable.value.copy(bot = bot).acceptShare(role.id, added))
                }
            }) {
                mutable.value = mutable.value.copy(bot = repo.state.value, chatOrigin = origin, temporaryAnswer = null,
                    materials = mutable.value.materials.filterKeys { it == role.id })
                navigate(Destination.Chat)
                added.forEach { uploadAttachment(role.id, it) }
            }
        }
    }
    fun receiveShare(text: String?, uris: List<Uri> = emptyList()) {
        val files = uris.distinct()
        if (files.size > 8 || files.any { it.scheme != "content" || it.authority.isNullOrBlank() }) {
            shareError("一次最多分享 8 个可读取的附件。")
            return
        }
        if (text == null && files.isEmpty()) return
        mutable.value = mutable.value.copy(sharedText = text, sharedUris = files.map(Uri::toString),
            sharedResource = null, systemShare = true, notice = null)
        navigate(Destination.Conversations)
    }
    fun discussInAssistant(text: String) {
        if (mutable.value.connecting || text.isBlank() || !canDiscuss()) return
        if (text.length > 4000) { shareError("每次可带入 4000 字，请缩短这条资料后再试。"); return }
        mutable.value = mutable.value.copy(sharedText = text, sharedUris = emptyList(), sharedResource = null, systemShare = false)
        val current = mutable.value
        val single = current.bot.roles.filterNot { it.archived }.singleOrNull()
        if (single != null && current.bot.connected && !current.bot.needsLogin) {
            val origin = if (current.destination == Destination.Library && current.libraryOrigin == Destination.Chat ||
                current.destination == Destination.Chat) current.chatOrigin else current.destination
            open(single, origin)
        } else navigate(Destination.Conversations)
    }
    private fun canDiscuss(): Boolean {
        val state = mutable.value
        if (!state.directGateway || !state.bot.connected || "chat" in state.bot.capabilities) return true
        shareError("当前助手网关没有提供聊天功能。")
        return false
    }
    fun collectSharedText() = collectSharedText(false)
    fun collectSharedText(includeTextFromFiles: Boolean) {
        val state = mutable.value
        if (state.connecting || !state.systemShare || (!includeTextFromFiles && state.sharedUris.isNotEmpty())) return
        val text = state.sharedText ?: return
        if (state.sharedUris.isEmpty()) dismissShare() else mutable.value = state.copy(sharedText = null)
        collectReference(text)
    }
    fun collectReference(text: String) {
        if (text.isBlank() || mutable.value.connecting) return
        navigate(Destination.Library)
        mutable.value = mutable.value.copy(libraryIncomingText = text)
    }
    fun openSites() {
        navigate(Destination.Library)
        mutable.value = mutable.value.copy(librarySites = true)
    }
    fun newLocalNote() {
        navigate(Destination.Library)
        mutable.value = mutable.value.copy(libraryIncomingText = "", libraryNoteId = null, libraryQuery = "")
    }
    fun openLocalNote(id: String) {
        navigate(Destination.Library)
        mutable.value = mutable.value.copy(libraryNoteId = id, libraryQuery = "")
    }
    fun openLocalNotes(query: String) {
        navigate(Destination.Library)
        mutable.value = mutable.value.copy(libraryNoteId = null, libraryQuery = query)
    }
    internal fun redraftMessage(entry: String, message: Message) {
        val state = mutable.value
        if (!state.canRedraft(entry, message) || message !in state.bot.messages) return
        draft(message.text)
    }

    internal fun quoteMessage(messageId: String, own: Boolean) {
        val state = mutable.value
        val entry = state.bot.selected ?: return
        if (state.destination != Destination.Chat || state.connecting || state.bot.needsLogin || !canDiscuss()) return
        val message = state.bot.messages.find { it.id == messageId && (it.role == "user") == own } ?: return
        if (!state.canQuote(message)) {
            shareError(if (message.projectId != null) "项目消息不能引用到普通对话。" else "请联网刷新后再引用。")
            return
        }
        val reference = ChatMaterial(message.text, id = message.id, role = message.role, version = message.version)
        mutable.value = state.copy(materials = state.materials + (entry to reference), temporaryAnswer = null)
    }

    fun collectMessage(messageId: String, own: Boolean) {
        val state = mutable.value
        if (state.destination != Destination.Chat || state.connecting || state.bot.needsLogin) return
        val message = state.bot.messages.find { it.id == messageId && (it.role == "user") == own } ?: return
        collectReference(message.text)
    }
    fun libraryTextHandled(text: String) {
        if (mutable.value.libraryIncomingText == text) mutable.value = mutable.value.copy(libraryIncomingText = null)
    }
    fun shareError(message: String) { mutable.value = mutable.value.copy(notice = message) }
    internal fun dismissNotice(message: String) {
        if (mutable.value.notice == message) mutable.value = mutable.value.copy(notice = null)
        else if (mutable.value.notice == null) repository?.dismissError(message)
    }
    fun dismissShare() { mutable.value = mutable.value.copy(sharedText = null, sharedUris = emptyList(), sharedResource = null, systemShare = false) }
    internal val features by lazy { moduleFeatures(getApplication()) }
    internal val overviewSessionKey get() = attachedSession?.id.orEmpty()
    internal suspend fun overviewWorks(query: String, partner: BotRole?) = checkNotNull(repository).overviewWorks(query, partner)
    internal fun openOverviewWorks(partner: BotRole, query: String, work: Work? = null) {
        if (work != null && work.entryId != partner.id) return
        withAssistantPartner(partner) { repo, bot, origin ->
            if ("workBrowse" !in bot.capabilities) shareError("当前助手服务未提供事项搜索。")
            else if (work != null && "workDetails" in bot.capabilities) openWork(work.id)
            else {
                repo.beginWorks(query)
                mutable.value = mutable.value.copy(bot = repo.state.value, toolOrigin = origin)
                navigate(Destination.Progress)
            }
        }
    }

    // Switching contacts resets browser requests during refresh. Open the tool only after
    // that refresh, and only for the last tap still on the original screen.
    private fun withAssistantPartner(partner: BotRole, open: (BotRepository, BotState, Destination) -> Unit) {
        val repo = repository ?: return
        val origin = mutable.value.destination
        val epoch = ++navigationEpoch
        fun requested() = repository === repo && epoch == navigationEpoch &&
            !mutable.value.connecting && mutable.value.destination == origin
        fun available(bot: BotState) = bot.connected && !bot.offline && !bot.needsLogin && bot.syncIssue == null &&
            bot.roles.any { !it.archived && it.id == partner.id && it.conversationId == partner.conversationId }
        // Queue the selection so a newer tap or navigation in this turn can invalidate it,
        // even when the repository completes its refresh without suspending.
        viewModelScope.launch(Dispatchers.Main) {
            if (!requested()) return@launch
            repo.select(partner.id, stillRequested = ::requested, beforeSelect = { bot ->
                require(available(bot)) { "伙伴或连接已变化，请重新选择。" }
                true
            })
            if (!requested()) return@launch
            val bot = repo.state.value
            mutable.value = mutable.value.copy(bot = bot)
            if (bot.error != null || bot.needsLogin) return@launch
            if (available(bot) && bot.selected == partner.id) open(repo, bot, origin)
            else shareError("伙伴或连接已变化，请重新选择。")
        }
    }
    internal fun openProjectMessage(message: ProjectMessage) = fromProjectActivity(message.entryId, "messageContext") {
        openMessageContext(MessageRef(message.id, message.role))
    }
    internal fun openProjectWork(work: ProjectWork) = fromProjectActivity(work.entryId, "workDetails") { openWork(work.id) }

    private fun fromProjectActivity(entry: String, capability: String, open: () -> Unit) {
        val repo = repository ?: return
        val origin = mutable.value.destination as? Destination.Project ?: return
        val directory = repo.state.value.projectDirectory ?: return
        val epoch = navigationEpoch
        viewModelScope.launch {
            if (repo.state.value.selected != entry) repo.select(entry)
            val bot = repo.state.value
            if (repository === repo && epoch == navigationEpoch && mutable.value.destination == origin &&
                bot.projectDirectory == directory && bot.selected == entry && bot.connected &&
                !bot.offline && !bot.needsLogin && bot.syncIssue == null && capability in bot.capabilities) open()
        }
    }
    fun openWork(id: String) {
        if (mutable.value.connecting) return
        mutable.value = mutable.value.copy(viewedWorkId = id, viewedArtifactId = null, workOrigin = when (val origin = mutable.value.destination) {
            Destination.Ecosystem, Destination.OverviewSearch, Destination.Agenda, Destination.Commitments, Destination.Browser, is Destination.Project, is Destination.Module -> origin
            else -> Destination.Progress
        })
        navigate(Destination.WorkDetail)
        viewModelScope.launch { repository?.openWork(id) }
    }
    fun previewArtifact(id: String) {
        if (mutable.value.connecting) return
        mutable.value = mutable.value.copy(viewedArtifactId = id, artifactOrigin = Destination.WorkDetail)
        navigate(Destination.ArtifactPreview)
        viewModelScope.launch { repository?.previewArtifact(id) }
    }
    internal fun reloadWorkDetail() {
        val current = mutable.value
        val work = current.viewedWorkId ?: return
        val artifact = if (current.destination == Destination.ArtifactPreview) current.viewedArtifactId ?: return else null
        val repo = repository ?: return
        load { repo.openWork(work, artifact) }
    }
    suspend fun markVisible(entry: String, messageId: String) {
        if (foreground && mutable.value.destination == Destination.Chat) repository?.markVisible(entry, messageId)
    }

    fun recoverWorkDraft(command: com.shadow.bot.PendingCommand) {
        val owner = attachedSession ?: return
        val repo = repository ?: return
        val state = mutable.value
        val id = state.bot.workDetail?.work?.id ?: return
        if (command.workId != id || !command.versionConflict || command.action != "work.resume" ||
            command !in state.bot.pending || state.workDrafts[id].orEmpty().isNotBlank() ||
            state.connecting || mutation?.isActive == true) return
        workDraft(command.text)
        mutation = viewModelScope.launch {
            if (flushText(owner) && owner === attachedSession && repo === repository &&
                mutable.value.workDrafts[id] == command.text) repo.removePending(command.id)
        }
    }

    fun workDraft(value: String) {
        val id = mutable.value.bot.workDetail?.work?.id ?: return
        bufferText(DraftField.Work, id, value, mutable.value.copy(workDrafts = mutable.value.workDrafts + (id to value)))
    }
    internal fun openMessageArtifact(message: Message) {
        val repo = repository ?: return
        val epoch = navigationEpoch
        if (mutable.value.destination != Destination.Chat || mutable.value.bot.busy || mutable.value.connecting) return
        viewModelScope.launch {
            val preview = repo.openMessageArtifact(message) ?: return@launch
            if (repository === repo && epoch == navigationEpoch && mutable.value.destination == Destination.Chat) {
                mutable.value = mutable.value.copy(viewedWorkId = preview.workId, viewedArtifactId = preview.id,
                    workOrigin = Destination.Chat, artifactOrigin = Destination.Chat)
                navigate(Destination.ArtifactPreview)
            }
        }
    }
    suspend fun reviewWork(work: com.shadow.bot.Work): String {
        val repo = requireNotNull(repository)
        val nav = navigationEpoch
        return repo.reviewWork(work).also { require(repository === repo && nav == navigationEpoch) }
    }
    fun submitWork(action: String) {
        if (mutable.value.connecting || mutation?.isActive == true) return
        val work = mutable.value.bot.workDetail?.work ?: return
        val id = work.id
        val text = mutable.value.workDrafts[id].orEmpty()
        mutation = viewModelScope.launch {
            val owner = attachedSession ?: return@launch
            if (!flushText(owner) || attachedSession !== owner || mutable.value.bot.workDetail?.work?.id != id) return@launch
            if (repository?.submitWork(action, text, work) == true && attachedSession === owner &&
                action == "work.resume" && mutable.value.workDrafts[id] == text)
                mutable.value = mutable.value.copy(workDrafts = mutable.value.workDrafts - id)
        }
    }
    internal fun openInvestment(start: String) {
        navigate(Destination.Investments)
        mutable.value = mutable.value.copy(investmentStart = start)
    }

    internal fun openAssistantTool(entry: String, key: String) {
        val partner = mutable.value.bot.roles.find { it.id == entry } ?: return
        val tool = assistantTools.getValue(key)
        withAssistantPartner(partner) { _, bot, origin ->
            if (tool.second in bot.capabilities || key == "work" && !mutable.value.directGateway) {
                mutable.value = mutable.value.copy(toolOrigin = origin)
                navigate(tool.first)
            } else shareError("助手连接已变化，请重新打开。")
        }
    }

    fun navigate(destination: Destination) {
        navigationEpoch++
        stopSpeaking()
        val current = mutable.value
        if (current.destination in setOf(Destination.Search, Destination.MessageContext) && destination == Destination.Chat) clearMessageSearch()
        // Saving a reference keeps the underlying conversation and resource context open.
        if (destination == Destination.Library) {
            if (current.destination != Destination.Library) {
                if (!current.systemShare) dismissShare()
                val origin = if (current.destination == Destination.Chat && current.chatOrigin == Destination.Library)
                    current.libraryOrigin else current.destination
                mutable.value = mutable.value.copy(destination = Destination.Library, libraryOrigin = origin,
                    confirmingDraftRemoval = false, notice = null)
            }
            return
        }
        if (current.destination == Destination.Library) {
            mutable.value = current.copy(libraryIncomingText = null, libraryNoteId = null, libraryQuery = "", librarySites = false)
            if (destination == current.libraryOrigin) {
                mutable.value = mutable.value.copy(destination = destination, notice = null)
                return
            }
        }
        // Returning from a result must not replace the original search entry point.
        if (destination == Destination.OverviewSearch && (current.destination == Destination.Ecosystem ||
                current.destination is Destination.Module && !current.destination.fromSearch))
            mutable.value = mutable.value.copy(searchOrigin = current.destination)
        if (destination == Destination.Conversations && current.destination.clearsChatSelection)
            mutable.value = mutable.value.copy(contactsOrigin = if (current.destination.isHomeTab) Destination.Ecosystem else current.destination)
        if (destination == Destination.Chat) mutable.value = mutable.value.copy(toolOrigin = Destination.Chat)
        if (destination == Destination.Investments && current.destination.clearsChatSelection)
            mutable.value = mutable.value.copy(investmentOrigin = current.destination, investmentStart = "overview")
        if (destination == Destination.Settings && current.destination.clearsChatSelection)
            mutable.value = mutable.value.copy(settingsOrigin = mutable.value.destination)
        if (!mutable.value.systemShare && destination == Destination.Ecosystem) dismissShare()
        detailLoad?.cancel()
        personaEditorEpoch++
        mutable.value.attachmentPreview?.close()
        mutable.value = mutable.value.copy(destination = destination,
            agendaCommitmentId = current.agendaCommitmentId.takeIf { destination in setOf(Destination.Commitments, Destination.WorkDetail, Destination.ArtifactPreview) },
            attachmentOrigin = if (destination == Destination.AttachmentPreview && current.destination == Destination.MessageContext)
                Destination.MessageContext else Destination.Chat,
            confirmingDraftRemoval = false, notice = null, persona = null, personaDraft = null, attachmentPreview = null, attachmentLoading = false)
        if (destination.clearsChatSelection) lastSelectedEntry = null
        if (current.connecting) return
        val activeRepo = repository
        if (destination != Destination.MessageContext && (destination as? Destination.Resource)?.origin != Destination.MessageContext &&
            !(destination == Destination.AttachmentPreview && current.destination == Destination.MessageContext)) activeRepo?.clearMessageContext()
        if (destination == Destination.WorkDetail) viewModelScope.launch { activeRepo?.closeArtifact() }
        if (destination !in listOf(Destination.WorkDetail, Destination.ArtifactPreview)) viewModelScope.launch { activeRepo?.closeWork() }
        if (destination == Destination.Settings && "deviceSessions" in mutable.value.bot.capabilities) loadDevices()
        if (destination.clearsChatSelection && mutable.value.bot.selected != null) {
            val repo = repository
            val epoch = navigationEpoch
            viewModelScope.launch { repo?.select(null, stillRequested = { repository === repo && navigationEpoch == epoch }) }
        }
        repository?.clearMemories(close = true)
        if (destination == Destination.Memories) searchMemories("", "")
        if (destination == Destination.Progress) openWorks()
        else if (destination !in listOf(Destination.WorkDetail, Destination.ArtifactPreview)) repository?.clearWorks(close = true)
        if (destination == Destination.Browser) openBrowser()
        else if (destination !in listOf(Destination.WorkDetail, Destination.ArtifactPreview) || mutable.value.workOrigin != Destination.Browser) {
            repository?.clearBrowser(close = true)
        }
        if (destination == Destination.Commitments) openCommitments()
        else if (destination !in listOf(Destination.WorkDetail, Destination.ArtifactPreview)) repository?.clearCommitments(close = true)
        if (destination == Destination.Growth) openGrowth() else repository?.clearGrowth(close = true)
        if (destination == Destination.Persona) loadPersona()
    }
    private fun loadPersona() {
        val repo = repository ?: return
        val id = mutable.value.bot.selected ?: return
        load {
            val value = repo.persona(id)
            if (repository === repo && mutable.value.destination == Destination.Persona && mutable.value.bot.selected == id)
                mutable.value = mutable.value.copy(persona = value, personaDraft = value)
        }
    }
    fun inspectMemory(id: String) { viewModelScope.launch { repository?.inspectMemory(id) } }
    private fun openBrowser() {
        if (repository?.state?.value?.browser?.active != true) repository?.beginBrowser()
        viewModelScope.launch { repository?.loadBrowser() }
    }
    fun closeBrowserPage() { repository?.closeBrowserPage() }
    fun reloadBrowser() { viewModelScope.launch { repository?.loadBrowser() } }
    fun inspectBrowser(session: BrowserSession) { viewModelScope.launch { repository?.inspectBrowser(session) } }
    fun actBrowser(view: BrowserView, action: String, ref: String? = null, text: String? = null) {
        viewModelScope.launch { repository?.actBrowser(view, action, ref, text); repository?.loadBrowser() }
    }
    // The module preview and the dedicated page share one live, non-persistent read.
    private var agendaWatch = 0L

    internal suspend fun watchAgenda(entry: String) {
        val repo = repository ?: return
        val watch = ++agendaWatch
        fun current() = watch == agendaWatch && repository === repo && repo.state.value.canReadAgenda(entry)
        if (!current()) return
        repo.clearAgenda(entry)
        try {
            while (current() && repo.state.value.agenda.entryId == entry) {
                repo.loadAgenda(entry, silent = repo.state.value.agenda.page != null)
                if (!current()) break
                if (repo.state.value.agenda == AgendaState(entry)) {
                    // Selection or session replacement may have invalidated an in-flight read.
                    delay(1000)
                    continue
                }
                val now = System.currentTimeMillis()
                val midnight = AgendaPage.day(now).plusDays(1).atStartOfDay(AgendaPage.zone).toInstant().toEpochMilli()
                val next = repo.state.value.agenda.page?.items?.firstOrNull { it.nextAt > now }?.nextAt ?: midnight
                // A changed service or memory epoch invalidates this page even without a timer tick.
                withTimeoutOrNull(minOf(60_000L, minOf(next, midnight) - now + 250L)) {
                    repo.state.first { it.agenda.entryId != entry || it.agenda == AgendaState(entry) }
                }
            }
        } finally {
            if (watch == agendaWatch && repo.state.value.agenda.entryId == entry) repo.clearAgenda()
        }
    }
    internal fun refreshAgenda() {
        val repo = repository ?: return
        val entry = repo.state.value.agenda.entryId ?: return
        if (!repo.state.value.agenda.loading) viewModelScope.launch { repo.loadAgenda(entry) }
    }
    internal fun openAgendaItem(page: AgendaPage, item: AgendaItem, followUp: Boolean) {
        val current = mutable.value
        val repo = repository ?: return
        val bot = repo.state.value
        if (current.destination != Destination.Agenda || current.connecting || bot.selected != page.entryId ||
            !bot.canReadAgenda(page.entryId) || bot.agenda.page != page || item !in page.items ||
            page.date != AgendaPage.day(System.currentTimeMillis())) return
        if (followUp) {
            if (item.kind != AgendaKind.Commitment || "commitmentDetails" !in bot.capabilities) return
            repo.beginCommitments(if ("commitmentBrowse" in bot.capabilities) item.title.take(200) else "", "ongoing")
            mutable.value = current.copy(agendaCommitmentId = item.id, agendaOpened = false)
            navigate(Destination.Commitments)
        } else if (canDiscuss()) {
            try {
                val text = SharedText.append(current.drafts[page.entryId].orEmpty(), page.discussion(item))
                val origin = if (current.toolOrigin == Destination.Chat) current.chatOrigin else current.toolOrigin
                if (saveDrafts(current.copy(drafts = current.drafts + (page.entryId to text), chatOrigin = origin)))
                    navigate(Destination.Chat)
            } catch (error: IllegalArgumentException) { shareError(error.message ?: "暂时无法带到对话。") }
        }
    }

    internal fun consumeAgendaTarget(id: String) {
        if (mutable.value.agendaCommitmentId == id) mutable.value = mutable.value.copy(agendaOpened = true)
    }
    private fun openCommitments() {
        val old = repository?.state?.value?.commitments
        if (old?.active != true) repository?.beginCommitments(old?.query.orEmpty(), old?.status ?: "ongoing")
        viewModelScope.launch { repository?.loadCommitments(silent = old?.page != null) }
    }
    fun searchCommitments(query: String, status: String) {
        repository?.beginCommitments(query, status); viewModelScope.launch { repository?.loadCommitments() }
    }
    suspend fun markCommitmentViewed(item: Commitment) {
        repository?.markAttention(item.entryId, "commitments:" + item.id, item.version)
    }
    fun moreCommitments() { viewModelScope.launch { repository?.loadCommitments(more = true) } }
    fun reloadCommitments() { viewModelScope.launch { repository?.loadCommitments() } }
    fun commitmentDraft(id: String, text: String) {
        bufferText(DraftField.Commitment, id, text, mutable.value.copy(commitmentDrafts = mutable.value.commitmentDrafts + (id to text)))
    }
    fun submitCommitment(item: Commitment, action: String, onQueued: () -> Unit = {}) {
        if (mutable.value.connecting || mutation?.isActive == true) return
        val text = mutable.value.commitmentDrafts[item.id] ?: item.goal
        mutation = viewModelScope.launch {
            val owner = attachedSession ?: return@launch
            if (!flushText(owner) || attachedSession !== owner) return@launch
            if (repository?.submitCommitment(item, action, text) == true) {
                if (commitmentNeedsText(action) && mutable.value.commitmentDrafts[item.id] == text) {
                    mutable.value = mutable.value.copy(commitmentDrafts = mutable.value.commitmentDrafts - item.id)
                }
                onQueued()
            }
            repository?.loadCommitments()
        }
    }
    private fun openGrowth() {
        if (repository?.state?.value?.growth?.active != true) repository?.beginGrowth()
        viewModelScope.launch { repository?.loadGrowth() }
    }
    fun reloadGrowth() { viewModelScope.launch { repository?.loadGrowth() } }
    fun discussGrowth(page: GrowthPage, kind: String, index: Int) {
        if (mutable.value.connecting || mutable.value.destination != Destination.Growth || mutable.value.bot.selected != page.entryId ||
            repository?.state?.value?.growth?.page != page || !canDiscuss()) return
        try {
            val text = SharedText.append(mutable.value.drafts[page.entryId].orEmpty(), page.discussion(kind, index))
            val current = mutable.value
            val origin = if (current.toolOrigin == Destination.Chat) current.chatOrigin else current.toolOrigin
            if (saveDrafts(current.copy(drafts = current.drafts + (page.entryId to text), chatOrigin = origin))) navigate(Destination.Chat)
        } catch (error: IllegalArgumentException) { mutable.value = mutable.value.copy(notice = error.message) }
    }
    private fun openWorks() {
        val browser = repository?.state?.value?.workBrowser ?: return
        if (!browser.active) repository?.beginWorks(browser.query, browser.status)
        viewModelScope.launch { repository?.loadWorks(silent = browser.loaded) }
    }
    fun searchWorks(query: String, status: String) {
        repository?.beginWorks(query, status)
        viewModelScope.launch { repository?.loadWorks() }
    }
    fun moreWorks() { viewModelScope.launch { repository?.loadWorks(more = true) } }
    fun reloadWorks() { viewModelScope.launch { repository?.loadWorks() } }
    fun closeMemory() { repository?.closeMemoryDetail() }
    fun searchMemories(query: String, kind: String) {
        repository?.beginMemories(query, kind)
        viewModelScope.launch { repository?.loadMemories() }
    }
    fun moreMemories() { viewModelScope.launch { repository?.loadMemories(more = true) } }
    fun reloadMemories() { viewModelScope.launch { repository?.loadMemories() } }
    fun editMemory(item: MemoryItem, action: String, text: String, sourceToForget: String? = null) {
        if (mutation?.isActive == true) return
        mutation = viewModelScope.launch {
            if (repository?.submitMemory(item, action, text, sourceToForget) == true) {
                repository?.clearMemories()
                repository?.loadMemories()
            }
        }
    }
    fun archiveContact() {
        val role = mutable.value.bot.roles.find { it.id == mutable.value.bot.selected } ?: return
        if (mutation?.isActive == true) return
        mutation = viewModelScope.launch {
            repository?.archiveContact(role, !role.archived)
            if (repository?.state?.value?.error == null) navigate(Destination.Conversations)
        }
    }
    private fun load(block: suspend () -> Unit) {
        detailLoad?.cancel()
        detailLoad = viewModelScope.launch {
            val destination = mutable.value.destination
            try { block() } catch (error: CancellationException) { throw error }
            catch (_: Exception) {
                if (mutable.value.destination == destination) mutable.value = mutable.value.copy(notice = "暂时无法读取，请返回后重试。")
            }
        }
    }
    private fun bufferText(field: DraftField, target: String, text: String, next: ScreenState) {
        val owner = attachedSession ?: return
        mutable.value = next
        textBuffer.put(owner, field, target, text)
        if (textSaves[owner.id]?.isActive != true) textSaves[owner.id] = viewModelScope.launch {
            delay(120)
            textSaves.remove(owner.id)
            flushText(owner)
        }
    }
    private suspend fun flushText(owner: Session): Boolean = try {
        withContext(Dispatchers.IO) { textBuffer.flush(owner) }
        true
    } catch (cancel: CancellationException) { throw cancel }
    catch (_: Exception) {
        if (attachedSession === owner) mutable.value = mutable.value.copy(notice = "草稿尚未保存，请检查存储后重试。")
        false
    }

    private fun saveDrafts(next: ScreenState): Boolean {
        val owner = attachedSession ?: return false
        return try {
            store.update { saved ->
                check(owner.sameConnection(saved.session)) { "助手连接已变化，请重新读取。" }
                saved.copy(drafts = next.drafts.filterValues { it.isNotEmpty() }, commitmentDrafts = next.commitmentDrafts, resourceDrafts = next.resourceDrafts,
                    workDrafts = next.workDrafts.filterValues { it.isNotEmpty() }, attachmentDrafts = next.attachmentDrafts.filterValues { it.isNotEmpty() })
            }
            textBuffer.forget(owner)
            mutable.value = next
            true
        } catch (_: Exception) {
            if (runCatching { owner.sameConnection(store.read().session) }.getOrDefault(false))
                mutable.value = mutable.value.copy(notice = "草稿未能保存，请检查手机存储空间后重试。")
            else restoreConnection()
            false
        }
    }
    fun draft(value: String) {
        stopSpeaking()
        val id = mutable.value.bot.selected ?: return
        bufferText(DraftField.Chat, id, value, mutable.value.copy(drafts = mutable.value.drafts + (id to value)))
    }
    fun dismissTemporary() { mutable.value = mutable.value.copy(temporaryAnswer = null) }
    fun chooseMaterial(use: String?) {
        val state = mutable.value
        val entry = state.bot.selected ?: return
        val item = state.materials[entry] ?: return
        mutable.value = state.copy(temporaryAnswer = null, materials = if (use == null) state.materials - entry
            else state.materials + (entry to item.copy(use = use)))
    }
    internal fun confirmTrip(entry: String, message: Message) {
        val state = mutable.value
        val preview = message.tripConfirmation ?: return
        if (state.canConfirmTrip(entry, message) && message in state.bot.messages) send("确认发送 " + preview.code)
    }

    fun send(text: String) {
        stopSpeaking()
        if (mutable.value.connecting || mutation?.isActive == true) return
        val id = mutable.value.bot.selected ?: return
        val conversation = mutable.value.bot.roles.find { it.id == id }?.conversationId ?: return
        val drafts = mutable.value.attachmentDrafts[id].orEmpty()
        if (drafts.any { it.uploaded == null }) return
        val attachments = drafts.mapNotNull { it.uploaded }
        val resource = mutable.value.resourceDrafts[id]
        val material = mutable.value.materials[id]
        if (material != null && tripConfirmationCommand.matches(text.trim())) {
            shareError("请移除引用后单独确认发送邮件。")
            return
        }
        val repo = repository ?: return
        mutation = viewModelScope.launch {
            val owner = attachedSession ?: return@launch
            if (!flushText(owner) || repository !== repo || mutable.value.bot.selected != id ||
                repo.state.value.selected != id || repo.state.value.roles.none { it.id == id && it.conversationId == conversation }) return@launch
            if (material != mutable.value.materials[id]) return@launch
            if (material?.use == "once") {
                if (attachments.isNotEmpty() && resource == null) {
                    shareError("如需和附件一起发送，请选择「作为任务资料」。只问这次需先移除附件。")
                    return@launch
                }
                if (attachments.isNotEmpty() || resource != null || text.isBlank()) {
                    shareError("请单独输入临时问题，附件和项目卡片须另发。")
                    return@launch
                }
                val nav = navigationEpoch
                try {
                    val result = repo.temporary(id, text, material)
                    if (repository === repo && nav == navigationEpoch && mutable.value.materials[id] == material &&
                        mutable.value.bot.selected == id && mutable.value.destination == Destination.Chat)
                        mutable.value = mutable.value.copy(temporaryAnswer = id to result, materials = mutable.value.materials - id)
                } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
                catch (_: Exception) { if (repository === repo && nav == navigationEpoch) shareError("本次问答不可用，材料未加入待发队列。") }
                return@launch
            }
            val lastReply = repo.state.value.latestAssistantReplyId()
            val queued = repo.send(text, attachments, resource, material) afterQueued@{
                if (repository !== repo) return@afterQueued
                val waiting = ReplyWait(id, lastReply, commandId = repo.state.value.pending.lastOrNull { it.entryId == id && it.action == "message" }?.id)
                mutable.value = mutable.value.copy(
                    replyWait = waiting, temporaryAnswer = null,
                    materials = if (mutable.value.materials[id] == material) mutable.value.materials - id else mutable.value.materials,
                    resourceDrafts = if (mutable.value.resourceDrafts[id] == resource) mutable.value.resourceDrafts - id else mutable.value.resourceDrafts,
                    drafts = if (mutable.value.drafts[id] == text) mutable.value.drafts - id else mutable.value.drafts,
                    attachmentDrafts = mutable.value.attachmentDrafts + (id to mutable.value.attachmentDrafts[id].orEmpty().filter { current -> drafts.any { it.id == current.id }.not() }))
                startReplyTimer(waiting)
            }
            if (queued && drafts.isNotEmpty() && repository === repo) pruneAttachments()
        }
    }
    private fun pruneAttachments() {
        viewModelScope.launch(Dispatchers.IO) { bestEffort("Prune attachment drafts") { store.pruneDraftFiles() } }
    }
    fun addAttachments(uris: List<Uri>, entryId: String? = mutable.value.bot.selected) {
        val entry = entryId ?: return
        if ("attachments" !in mutable.value.bot.capabilities) { shareError("当前服务尚未启用附件上传。"); return }
        val existing = mutable.value.attachmentDrafts[entry].orEmpty()
        if (existing.size + uris.size > 8 || uris.any { it.scheme != "content" }) { shareError("每条消息最多 8 个附件，请选择可读取的文件。"); return }
        val added = uris.map { AttachmentDraft(UUID.randomUUID().toString(), it.toString()) }
        if (!saveDrafts(mutable.value.copy(attachmentDrafts = mutable.value.attachmentDrafts + (entry to existing + added)))) return
        added.forEach { uploadAttachment(entry, it) }
    }
    private fun updateAttachment(entry: String, id: String, change: (AttachmentDraft) -> AttachmentDraft) {
        check(saveDrafts(mutable.value.copy(attachmentDrafts = mutable.value.attachmentDrafts + (entry to mutable.value.attachmentDrafts[entry].orEmpty().map { if (it.id == id) change(it) else it })))) { "附件草稿未能保存。" }
    }
    private fun uploadAttachment(entry: String, draft: AttachmentDraft) {
        val repo = repository ?: return
        uploads[draft.id] = viewModelScope.launch {
            try {
                uploadLimit.withPermit {
                    updateAttachment(entry, draft.id) { it.copy(status = "uploading", error = null) }
                    val attachment = withContext(Dispatchers.IO) {
                        if (draft.localReady) return@withContext repo.uploadAttachmentSource(draft.id, entry, draft.name, draft.mediaType, store.draftSource(draft.id))
                        val resolver = getApplication<Application>().contentResolver
                        val uri = draft.uri.toUri()
                        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                            if (!cursor.moveToFirst()) null else {
                                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                                if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) require(cursor.getLong(sizeIndex) <= AttachmentSource.MAX_BYTES) { "单个附件不能超过 20 MiB。" }
                                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                                if (nameIndex >= 0) cursor.getString(nameIndex) else null
                            }
                        }?.replace(Regex("[\\p{Cntrl}/\\\\]"), "_")?.take(240)?.takeIf { it.isNotBlank() } ?: "附件"
                        val type = resolver.getType(uri)?.lowercase()?.takeIf { Regex("[a-z0-9!#$&^_.+-]+/[a-z0-9!#$&^_.+-]+").matches(it) } ?: "application/octet-stream"
                        withContext(Dispatchers.Main) { updateAttachment(entry, draft.id) { it.copy(name = name) } }
                        resolver.openInputStream(uri)?.use { store.saveDraftStream(draft.id, it) } ?: error("无法读取附件。")
                        withContext(Dispatchers.Main) { updateAttachment(entry, draft.id) { it.copy(name = name, mediaType = type, localReady = true) } }
                        repo.uploadAttachmentSource(draft.id, entry, name, type, store.draftSource(draft.id))
                    }
                    ensureActive()
                    if (repository === repo) updateAttachment(entry, draft.id) { it.copy(status = "ready", uploaded = attachment) }
                }
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                if (repository === repo) bestEffort("Record failed attachment") {
                    val reason = if (error is ApiFailure || error is IllegalArgumentException) error.message
                        else "上传失败，请重试或重新选择文件。"
                    updateAttachment(entry, draft.id) { it.copy(status = "failed", error = reason) }
                }
            }
            finally { if (uploads[draft.id] === coroutineContext[Job]) uploads.remove(draft.id) }
        }
    }
    fun retryAttachment(id: String) {
        val entry = mutable.value.bot.selected ?: return
        if (uploads[id]?.isActive == true) return
        mutable.value.attachmentDrafts[entry]?.find { it.id == id && it.canRetryUpload }?.let { uploadAttachment(entry, it) }
    }
    fun removeAttachment(id: String) {
        val entry = mutable.value.bot.selected ?: return
        val drafts = mutable.value.attachmentDrafts
        val current = drafts[entry] ?: return
        if (current.none { it.id == id }) return
        if (!saveDrafts(mutable.value.copy(attachmentDrafts = drafts + (entry to current.filterNot { it.id == id })))) return
        uploads.remove(id)?.cancel()
        store.removeDraftFile(id)
    }
    internal suspend fun draftImage(draft: AttachmentDraft, edge: Int): android.graphics.Bitmap? {
        val entry = mutable.value.bot.selected ?: return null
        val repo = repository ?: return null
        fun visible() = repository === repo && !mutable.value.bot.needsLogin && mutable.value.bot.selected == entry &&
            mutable.value.attachmentDrafts[entry].orEmpty().any { it.id == draft.id && it.localReady }
        if (!visible()) return null
        val image = imageReads.withPermit {
            withContext(Dispatchers.IO) { decodeAttachmentImage(edge, store.draftSource(draft.id).open) }
        }
        if (!visible()) return null
        if (edge == 144) mutable.value.attachmentDrafts[entry]?.find { it.id == draft.id }?.uploaded?.let { thumbnails.put(it, image) }
        return image
    }

    internal suspend fun attachmentThumbnail(file: Attachment): android.graphics.Bitmap? {
        val repo = repository ?: return null
        val entry = mutable.value.bot.selected ?: return null
        fun visible() = repository === repo && "attachments" in mutable.value.bot.capabilities &&
            visibleAttachment(mutable.value, file, entry)
        if (!visible()) return null
        thumbnails.get(file)?.let { return it }
        // There is no remote thumbnail endpoint. Large photos become available after explicit preview.
        if (file.bytes > 256 * 1024 || mutable.value.bot.offline || mutable.value.connecting) return null
        delay(250)
        return imageReads.withPermit {
            if (!visible()) return@withPermit null
            thumbnails.get(file)?.let { return@withPermit it }
            val bytes = repo.attachmentContent(file, entry)
            val bitmap = withContext(Dispatchers.Default) { decodeAttachmentImage(144) { bytes.inputStream() } }
            if (!visible()) return@withPermit null
            thumbnails.put(file, bitmap)
            bitmap
        }
    }

    internal fun cachePreviewThumbnail(preview: AttachmentPreviewData, thumbnail: android.graphics.Bitmap) {
        if (mutable.value.attachmentPreview === preview && preview.source.visible(mutable.value, preview.attachment))
            thumbnails.put(preview.attachment, thumbnail)
    }

    fun previewAttachment(attachment: Attachment) {
        val state = mutable.value
        val entry = state.bot.selected ?: return
        val repo = repository ?: return
        val context = if (state.destination == Destination.MessageContext) state.bot.messageContext?.identity else null
        val source = PreviewSource(entry, context)
        if (!source.visible(state, attachment)) return
        val local = if (context == null) state.attachmentDrafts[entry].orEmpty()
            .firstOrNull { it.localReady && it.uploaded == attachment }?.let { store.draftSource(it.id) } else null
        navigate(Destination.AttachmentPreview)
        val epoch = navigationEpoch
        mutable.value = mutable.value.copy(attachmentLoading = true)
        load {
            try {
                var pending: AttachmentPreviewData? = null
                try {
                    withContext(Dispatchers.IO) {
                        pending = AttachmentPreviewData.receive(getApplication(), attachment, source, local) {
                            repo.copyAttachment(attachment, entry, it)
                        }
                    }
                    if (repository === repo && navigationEpoch == epoch && mutable.value.destination == Destination.AttachmentPreview &&
                        source.visible(mutable.value, attachment)) {
                        mutable.value = mutable.value.copy(attachmentPreview = pending)
                        pending = null
                    }
                } finally { pending?.close() }
            } finally {
                if (navigationEpoch == epoch) mutable.value = mutable.value.copy(attachmentLoading = false)
            }
        }
    }
    fun saveAttachment(uri: Uri, preview: AttachmentPreviewData) {
        val repo = repository ?: return
        if (mutable.value.attachmentPreview !== preview || !preview.canExport(mutable.value)) return
        viewModelScope.launch {
            try {
                preview.input().use { input ->
                    withContext(Dispatchers.IO) {
                        fun checkSource() {
                            ensureActive()
                            check(repository === repo && preview.canExport(mutable.value))
                        }
                        checkSource()
                        getApplication<Application>().contentResolver.openOutputStream(uri, "wt")?.use { out ->
                            val buffer = ByteArray(65536)
                            while (true) {
                                val n = input.read(buffer)
                                if (n < 0) break
                                checkSource()
                                out.write(buffer, 0, n)
                            }
                        } ?: error("无法保存文件。")
                    }
                }
                android.widget.Toast.makeText(getApplication(), "附件已保存", android.widget.Toast.LENGTH_SHORT).show()
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) {
                if (repository === repo) shareError("附件未完整保存，请重新选择位置后重试。")
            }
        }
    }
    internal fun prepareArtifactSave(target: WorkArtifactTarget): String {
        val key = UUID.randomUUID().toString()
        artifactPicker = key to target
        return key
    }

    internal fun finishArtifactSave(key: String?, uri: Uri?) {
        val pending = artifactPicker?.takeIf { it.first == key }
        if (pending != null) artifactPicker = null
        if (uri == null) return
        if (pending == null) {
            shareError("原事项已变化，请重新选择要保存的成果。")
            return
        }
        exportArtifact(pending.second, uri)
    }

    internal fun exportArtifact(target: WorkArtifactTarget, uri: Uri? = null) {
        val repo = repository ?: return
        if (artifactExport?.isActive == true) return shareError("已有成果正在导出，请稍后再试。")
        val artifact = target.artifact
        artifactExport = viewModelScope.launch {
            fun checkSource() {
                val state = mutable.value
                check(repository === repo && !state.connecting && state.viewedWorkId == target.workId &&
                    target.matches(repo.state.value))
            }
            try {
                checkSource()
                val bytes = repo.artifactContent(artifact, target.entry)
                checkSource()
                val app = getApplication<Application>()
                if (uri != null) {
                    withContext(Dispatchers.IO) {
                        checkSource()
                        requireNotNull(app.contentResolver.openOutputStream(uri, "wt")).use { output ->
                            var offset = 0
                            while (offset < bytes.size) {
                                ensureActive()
                                checkSource()
                                val count = minOf(bytes.size - offset, 64 * 1024)
                                output.write(bytes, offset, count)
                                offset += count
                            }
                        }
                    }
                    android.widget.Toast.makeText(app, "成果已保存", android.widget.Toast.LENGTH_SHORT).show()
                } else {
                    val file = withContext(Dispatchers.IO) {
                        val root = java.io.File(app.cacheDir, "shared-results").apply { mkdirs() }
                        root.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86400000 }?.forEach { it.deleteRecursively() }
                        val directory = java.io.File(root, UUID.randomUUID().toString()).apply { mkdirs() }
                        val name = artifact.name.replace(Regex("[\\p{Cntrl}/\\\\]"), "_").take(160).ifBlank { "成果" }
                        java.io.File(directory, name).apply { writeBytes(bytes) }
                    }
                    val content = androidx.core.content.FileProvider.getUriForFile(app, app.packageName + ".results", file)
                    val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                        type = artifact.type.ifBlank { "application/octet-stream" }
                        putExtra(android.content.Intent.EXTRA_STREAM, content)
                        clipData = android.content.ClipData.newRawUri("成果", content)
                        addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    checkSource()
                    app.startActivity(android.content.Intent.createChooser(send, "分享成果").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                if (repository === repo) shareError((error as? ApiFailure)?.message ?: "成果导出失败，请刷新事项后重试。")
            }
        }
    }
    fun createRole(id: String, name: String) { if (mutable.value.connecting || mutation?.isActive == true) return; mutation = viewModelScope.launch {
        repository?.createRole(id, name)
        if (repository?.state?.value?.error == null) navigate(Destination.Chat)
    } }
    private fun startReplyTimer(waiting: ReplyWait) {
        replyTimeout?.cancel()
        replyTimeout = viewModelScope.launch {
            delay(45_000)
            if (mutable.value.replyWait === waiting) {
                mutable.value = mutable.value.copy(replyWait = waiting.copy(delayed = true))
            }
        }
        if (foreground) startPolling()
    }
    fun retry(id: String) {
        if (mutable.value.connecting || mutation?.isActive == true) return
        val repo = repository ?: return
        val command = repo.state.value.pending.firstOrNull { it.id == id && !it.versionConflict } ?: return
        mutation = viewModelScope.launch {
            if (command.action == "message" && command.entryId == repo.state.value.selected) {
                val waiting = ReplyWait(command.entryId, repo.state.value.latestAssistantReplyId(), commandId = id)
                mutable.value = mutable.value.copy(replyWait = waiting)
                startReplyTimer(waiting)
            }
            repo.retry(id)
        }
    }
    fun dismissReplyWait() {
        replyTimeout?.cancel()
        mutable.value = mutable.value.copy(replyWait = null)
    }
    fun removePending(id: String) {
        if (mutable.value.connecting || mutation?.isActive == true) return
        mutation = viewModelScope.launch {
            val repo = repository ?: return@launch
            repo.removePending(id)
            if (repository === repo && mutable.value.replyWait?.commandId == id && repo.state.value.pending.none { it.id == id }) dismissReplyWait()
        }
    }
    fun editPersona(settings: PersonaSettings) {
        if (settings.entryId == mutable.value.persona?.entryId && !mutable.value.bot.busy)
            mutable.value = mutable.value.copy(personaDraft = settings)
    }
    fun preparePersonaImport() {
        val current = mutable.value
        personaImportTarget = current.personaDraft?.let { Triple(personaEditorEpoch, it.entryId, current.baseUrl) }
    }
    fun importPersona(uri: Uri?) {
        val target = personaImportTarget; personaImportTarget = null
        if (uri == null || target == null || target.first != personaEditorEpoch) return
        val (epoch, entry, server) = target
        val repo = repository
        viewModelScope.launch {
            try {
                val imported = withContext(Dispatchers.IO) {
                    getApplication<Application>().contentResolver.openInputStream(uri)?.use(PersonaFiles::read) ?: error("无法读取文件。")
                }
                val current = mutable.value
                if (epoch != personaEditorEpoch || repository !== repo || current.baseUrl != server || current.destination != Destination.Persona || current.personaDraft?.entryId != entry || current.bot.busy) return@launch
                mutable.value = current.copy(personaDraft = PersonaFiles.add(current.personaDraft, imported.card), notice = imported.note)
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) { if (epoch == personaEditorEpoch && repository === repo && mutable.value.destination == Destination.Persona) shareError(if (error is IllegalArgumentException) error.message ?: "人设格式无效。" else "无法读取人设文件，请重新选择。") }
        }
    }
    fun preparePersonaExport(card: PersonaCard) { personaExportTarget = personaEditorEpoch to card }
    fun exportPersona(uri: Uri?) {
        val target = personaExportTarget; personaExportTarget = null
        if (uri == null || target == null || target.first != personaEditorEpoch || mutable.value.destination != Destination.Persona) return
        val card = target.second
        viewModelScope.launch {
            try {
                val text = PersonaFiles.encode(card)
                withContext(Dispatchers.IO) { getApplication<Application>().contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray(Charsets.UTF_8)) } ?: error("无法保存文件。") }
                android.widget.Toast.makeText(getApplication(), "人设已导出", android.widget.Toast.LENGTH_SHORT).show()
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) { shareError("人设导出失败，请检查资料并重新选择位置。") }
        }
    }
    fun savePersona(settings: PersonaSettings) { if (mutable.value.connecting || mutation?.isActive == true) return; mutation = viewModelScope.launch {
        val validation = PersonaFiles.validation(settings)
        if (validation != null) { shareError(validation); return@launch }
        repository?.savePersona(settings)
        if (repository?.state?.value?.error == null) navigate(Destination.Chat)
    } }
}

private fun BotState.latestAssistantReplyId() = messages.lastOrNull { it.role == "assistant" }?.id
