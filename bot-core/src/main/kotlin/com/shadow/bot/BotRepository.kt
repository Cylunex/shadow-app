package com.shadow.bot

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

data class BotState(
    val connected: Boolean = false, val roles: List<BotRole> = emptyList(), val selected: String? = null,
    val messages: List<Message> = emptyList(), val works: List<Work> = emptyList(),
    val pending: List<PendingCommand> = emptyList(), val capabilities: Set<String> = emptySet(),
    val workDetail: WorkDetail? = null, val artifactText: ArtifactText? = null,
    val busy: Boolean = false, val needsLogin: Boolean = false, val error: String? = null,
    val syncIssue: String? = null, val offline: Boolean = false, val cachedAt: Long = 0, val historyCursor: String? = null, val historyBusy: Boolean = false,
    val liveReply: LiveReply? = null, val searchQuery: String = "", val searchResults: List<Message> = emptyList(), val searchCursor: String? = null, val searchDone: Boolean = false,
    val messageContext: MessageContextPage? = null, val contextBusy: Boolean = false, val contextError: String? = null,
    val memoryBrowser: MemoryBrowserState = MemoryBrowserState(),
    val workBrowser: WorkBrowserState = WorkBrowserState(),
    val growth: GrowthState = GrowthState(),
    val agenda: AgendaState = AgendaState(),
    val browser: BrowserHandoffState = BrowserHandoffState(),
    val commitments: CommitmentState = CommitmentState(),
    val projectDirectory: ProjectDirectory? = null,
    val browserHandoffCount: Int = 0,
    val asideScope: String? = null,
)

/** Serializes user writes with snapshot/event refresh; cursors are never shared between contacts. */
class BotRepository(private val api: ProductApi, private val store: StateStore, initialEntry: String? = null,
    initialWork: String? = null, initialArtifact: String? = null) {
    private val mutex = Mutex()
    private val projectConnectionId = UUID.randomUUID().toString()
    private val boundSession: Session?
    @Volatile private var verifiedRevision = store.stateRevision
    private val mutable: MutableStateFlow<BotState>

    init {
        val saved = store.read()
        boundSession = saved.session
        mutable = MutableStateFlow(BotState(pending = saved.pending, selected = initialEntry))
    }

    private fun currentSession(session: Session?) =
        if (boundSession == null) session == null else boundSession.sameConnection(session)

    private fun currentSession(): Boolean {
        // Sample before reading. A concurrent write can only cause another read, not certify a newer revision.
        val revision = store.stateRevision
        if (revision != null && revision == verifiedRevision) return true
        if (!currentSession(store.read().session)) return false
        verifiedRevision = revision
        return true
    }

    private fun cacheForSession() = store.readCache()?.takeIf { it.server == boundSession?.baseUrl && it.sessionId == boundSession.id }
    val state = mutable.asStateFlow()
    private var generation: String? = null
    private var cursor = 0L
    private var memoryEpoch = -1L
    suspend fun aside(scope: String, entry: String, message: Message, query: AsideRequest): AsideResponse {
        val version = generation ?: throw ApiFailure(409, "原回答已变化。")
        val epoch = memoryEpoch
        fun valid() = currentSession() && version == generation && epoch == memoryEpoch &&
            scope == "$projectConnectionId:$version:$epoch" && mutable.value.run {
            connected && !offline && !needsLogin && selected == entry && asideScope == scope &&
                messages.any { it == message } && "readOnlyAside" in capabilities
        }
        if (!valid()) throw ApiFailure(409, "原回答已变化。")
        val result = api.aside(entry, version, epoch, message, query)
        if (!valid()) throw ApiFailure(409, "原回答已变化。")
        return result
    }
    // Only the prefix came from paging. The recent snapshot remains visible if history is withdrawn.
    private var historyPrefixSize = 0
    private fun canReadHistory(capabilities: Set<String>) =
        boundSession?.gateway == null || "messageHistory" in capabilities
    private var openWorkId: String? = initialWork
    private var openArtifactId: String? = initialArtifact
    private var contextRequest = 0L
    private var memoryRequest = 0L
    private var memoryDetailRequest = 0L
    private var workRequest = 0L
    private var commitmentRequest = 0L

    private var browserRequest = 0L
    fun clearBrowser(close: Boolean = false) {
        browserRequest++
        mutable.value = mutable.value.copy(browser = BrowserHandoffState(active = !close && mutable.value.browser.active))
    }
    fun closeBrowserPage() {
        browserRequest++
        mutable.value = mutable.value.copy(browser = mutable.value.browser.copy(view = null, loading = false, error = null))
    }
    fun beginBrowser() {
        clearBrowser()
        mutable.value = mutable.value.copy(browser = BrowserHandoffState(active = true))
    }
    private fun checkBrowser(entry: String, host: String, epoch: Long) {
        check(entry == mutable.value.selected)
        if (host != generation || epoch != memoryEpoch) throw ApiFailure(409, "页面所属服务或来源已变化，请重新读取。")
    }
    suspend fun loadBrowser(silent: Boolean = false) {
        val request = browserRequest
        val entry = mutable.value.selected ?: return
        operation(silent = true) {
            val old = mutable.value.browser
            if (!old.active || request != browserRequest || mutable.value.needsLogin || "browserHandoff" !in mutable.value.capabilities) return@operation
            mutable.value = mutable.value.copy(browser = old.copy(loading = !silent, error = null))
            try {
                val page = api.browserSessions(entry)
                if (!currentSession() || request != browserRequest || entry != mutable.value.selected) return@operation
                checkBrowser(page.entryId, page.generation, page.epoch)
                check(page.items.all { it.entryId == entry })
                val view = old.view?.takeIf { v -> page.items.any { it.id == v.sessionId && it.workId == v.workId && it.version == v.version } }
                mutable.value = mutable.value.copy(browser = old.copy(sessions = page.items, view = view, loaded = true, loading = false, error = null))
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) { browserFailure(error, request) }
            finally { if (request == browserRequest) mutable.value = mutable.value.copy(browser = mutable.value.browser.copy(loading = false)) }
        }
    }
    // Closing a page invalidates its data, but access failures still belong to the connection.
    // The enclosing operation checks the session again before withdrawing any state.
    private fun Exception.propagateAccessFailure() {
        if (this is ApiFailure && (status == 401 || status == 403)) throw this
    }

    private suspend fun browserFailure(error: Exception, request: Long, mutation: Boolean = false) {
        error.propagateAccessFailure()
        if (!currentSession() || request != browserRequest) return
        mutable.value = mutable.value.copy(browser = mutable.value.browser.copy(view = null, sessions = emptyList(), loaded = false, loading = false,
            error = if (mutation) "未能确认操作结果。请重新查看页面核对，不要重复点击。" else "页面暂不可用或已变化，请重新读取接手列表。"))
        if (error is ApiFailure && error.status == 409) refreshLocked()
    }
    suspend fun inspectBrowser(session: BrowserSession) {
        val request = browserRequest
        operation(silent = true) {
            val old = mutable.value.browser
            if (!old.active || request != browserRequest || session !in old.sessions || session.entryId != mutable.value.selected || mutable.value.needsLogin) return@operation
            mutable.value = mutable.value.copy(browser = old.copy(view = null, loading = true, error = null))
            try {
                val view = api.browser(session.entryId, requireNotNull(generation), session.id, session.version, "inspect")
                if (!currentSession() || request != browserRequest) return@operation
                checkBrowser(view.entryId, view.generation, view.epoch)
                check(view.sessionId == session.id && view.workId == session.workId && view.state == "handoff" && view.version != null)
                mutable.value = mutable.value.copy(browser = old.copy(view = view, loading = false, error = null,
                    sessions = old.sessions.map { if (it.id == session.id) it.copy(version = view.version) else it }))
                markAttention(session.entryId, "browser_sessions:" + session.id, view.version)
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) { browserFailure(error, request) }
            finally { if (request == browserRequest) mutable.value = mutable.value.copy(browser = mutable.value.browser.copy(loading = false)) }
        }
    }
    suspend fun actBrowser(view: BrowserView, action: String, ref: String? = null, text: String? = null) {
        val request = browserRequest
        operation(silent = true) {
            val old = mutable.value.browser
            if (!old.active || request != browserRequest || old.view != view || view.entryId != mutable.value.selected || mutable.value.needsLogin) return@operation
            require(action in setOf("fill", "click", "resume", "close"))
            if (action == "fill" || action == "click") {
                val control = view.controls.single { it.ref == ref }
                require(!control.disabled && (action != "fill" || control.fillable && text != null && text.length <= 10000))
            } else require(ref == null && text == null)
            // One dispatch only; no persisted payload, automatic retry or replacement id.
            mutable.value = mutable.value.copy(browser = old.copy(view = null, loading = true, error = null, notice = null))
            try {
                val result = api.browser(view.entryId, view.generation, view.sessionId, requireNotNull(view.version), action, UUID.randomUUID().toString(), ref, text)
                if (!currentSession() || request != browserRequest) return@operation
                checkBrowser(result.entryId, result.generation, result.epoch)
                check(result.sessionId == view.sessionId && result.workId == view.workId)
                mutable.value = mutable.value.copy(browser = mutable.value.browser.copy(sessions = emptyList(), loaded = false, followupWorkId = view.workId,
                    notice = when {
                        result.state == "unknown" -> "操作结果未知。请重新查看页面核对，不要重复点击。"
                        action == "close" && result.state == "closed" -> "浏览器页面已关闭。"
                        action == "close" -> "关闭结果待核对，请刷新接手列表。"
                        action == "resume" -> "已交回浏览器。需要继续执行时，请打开原事项接着做。"
                        else -> "操作已提交，请重新查看页面核对结果。"
                    }))
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) { browserFailure(error, request, mutation = true) }
            finally { if (request == browserRequest) mutable.value = mutable.value.copy(browser = mutable.value.browser.copy(loading = false)) }
        }
    }

    fun clearCommitments(close: Boolean = false) {
        commitmentRequest++
        mutable.value = mutable.value.copy(commitments = CommitmentState(active = !close && mutable.value.commitments.active, query = mutable.value.commitments.query, status = mutable.value.commitments.status))
    }
    fun beginCommitments(query: String = "", status: String = "ongoing") {
        clearCommitments()
        mutable.value = mutable.value.copy(commitments = CommitmentState(active = true, query = query.trim(), status = status))
    }
    suspend fun loadCommitments(silent: Boolean = false, more: Boolean = false) {
        val request = commitmentRequest
        val entry = mutable.value.selected ?: return
        operation(silent = true) {
            val old = mutable.value.commitments
            if (!old.active || request != commitmentRequest || entry != mutable.value.selected || mutable.value.needsLogin || "commitmentDetails" !in mutable.value.capabilities) return@operation
            val browse = "commitmentBrowse" in mutable.value.capabilities
            if (more && (!browse || old.page?.next == null || old.page.items.size >= 600)) return@operation
            mutable.value = mutable.value.copy(commitments = old.copy(loading = !silent, error = null))
            try {
                val page = if (browse) api.commitmentPage(entry, old.query, old.status, if (more) old.page?.next else null,
                    if (silent && !more) old.page?.revision else null, minOf(50, 600 - if (more) old.page?.items?.size ?: 0 else 0))
                    else api.commitments(entry, if (silent) old.page?.revision else null)
                if (!currentSession() || request != commitmentRequest || entry != mutable.value.selected) return@operation
                check(page.entryId == entry)
                if (page.generation != generation || page.epoch != memoryEpoch) throw ApiFailure(409, "持续事项已变化，正在重新读取。")
                check(page.items.all { it.entryId == entry })
                if (browse) check(page.query == old.query && page.status == old.status)
                if (more && page.revision != old.page?.revision) throw ApiFailure(409, "持续事项已变化，请重新读取。")
                if (page.unchanged) check(silent && !more && old.page != null && page.revision == old.page.revision)
                else mutable.value = mutable.value.copy(commitments = old.copy(page = if (more) page.copy(items = (old.page!!.items + page.items).distinctBy { it.id }) else page, error = null))
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                error.propagateAccessFailure()
                if (!currentSession() || request != commitmentRequest || entry != mutable.value.selected) return@operation
                // Withdraw controls when the current authority cannot be verified.
                mutable.value = mutable.value.copy(commitments = mutable.value.commitments.copy(page = null,
                    error = if (error is ApiFailure) error.message else "暂时无法读取持续事项，请重试。"))
                if (error is ApiFailure && error.status == 409) refreshLocked()
            } finally {
                if (request == commitmentRequest) mutable.value = mutable.value.copy(commitments = mutable.value.commitments.copy(loading = false))
            }
        }
    }

    private var agendaRequest = 0L

    // The assistant module may preview one contact without selecting its chat or marking it read.
    fun clearAgenda(entryId: String? = null) {
        agendaRequest++
        mutable.value = mutable.value.copy(agenda = AgendaState(entryId))
    }
    suspend fun loadAgenda(entryId: String, silent: Boolean = false) {
        val request = agendaRequest
        fun current(): Boolean {
            val bot = mutable.value
            return request == agendaRequest && bot.agenda.entryId == entryId && bot.canReadAgenda(entryId)
        }
        operation(silent = true) {
            if (!current()) return@operation
            val previous = mutable.value.agenda
            mutable.value = mutable.value.copy(agenda = previous.copy(loading = !silent, error = null))
            try {
                val page = api.agenda(entryId)
                if (!currentSession() || !current()) return@operation
                check(page.entryId == entryId && page.date == AgendaPage.day(System.currentTimeMillis()))
                mutable.value = mutable.value.copy(agenda = AgendaState(entryId, page))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                error.propagateAccessFailure()
                if (!currentSession() || !current()) return@operation
                mutable.value = mutable.value.copy(agenda = AgendaState(entryId, error = "暂时无法读取今日安排，请重试。"))
            } finally {
                if (request == agendaRequest && mutable.value.agenda.loading)
                    mutable.value = mutable.value.copy(agenda = mutable.value.agenda.copy(loading = false))
            }
        }
    }

    private var growthRequest = 0L

    fun clearGrowth(close: Boolean = false) {
        growthRequest++
        mutable.value = mutable.value.copy(growth = GrowthState(active = !close && mutable.value.growth.active))
    }
    fun beginGrowth() {
        clearGrowth()
        mutable.value = mutable.value.copy(growth = GrowthState(active = true))
    }
    suspend fun loadGrowth(silent: Boolean = false) {
        val request = growthRequest
        val entry = mutable.value.selected ?: return
        operation(silent = true) {
            val old = mutable.value.growth
            if (!old.active || request != growthRequest || entry != mutable.value.selected || mutable.value.needsLogin || "growth" !in mutable.value.capabilities) return@operation
            val snapshots = "growthSnapshots" in mutable.value.capabilities
            mutable.value = mutable.value.copy(growth = old.copy(loading = !silent, error = null))
            try {
                val page = api.growth(entry, if (silent && snapshots) old.page?.revision else null)
                if (!currentSession() || request != growthRequest || entry != mutable.value.selected) return@operation
                check(page.entryId == entry)
                val persona = mutable.value.roles.find { it.id == entry }?.personaId
                if (page.personaId != persona || page.generation != null && page.generation != generation || page.epoch != null && page.epoch != memoryEpoch ||
                    snapshots && (page.generation == null || page.epoch == null || page.revision.isNullOrBlank()))
                    throw ApiFailure(409, "人格或手记内容已变化，正在重新读取。")
                if (page.unchanged) check(snapshots && silent && old.page != null && page.revision == old.page.revision)
                else mutable.value = mutable.value.copy(growth = old.copy(page = page, error = null))
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                error.propagateAccessFailure()
                if (!currentSession() || request != growthRequest || entry != mutable.value.selected) return@operation
                // Daily habits can expire without a Product event. Do not show an
                // unverified old habit as current when its refresh cannot complete.
                mutable.value = mutable.value.copy(growth = mutable.value.growth.copy(page = null,
                    error = if (error is ApiFailure) error.message else "暂时无法读取成长手记，请重试。"))
                if (error is ApiFailure && error.status == 409) refreshLocked()
            } finally {
                if (request == growthRequest) mutable.value = mutable.value.copy(growth = mutable.value.growth.copy(loading = false))
            }
        }
    }

    fun clearWorks(close: Boolean = false) {
        workRequest++
        val old = mutable.value.workBrowser
        mutable.value = mutable.value.copy(workBrowser = WorkBrowserState(active = !close && old.active, query = old.query, status = old.status))
    }
    fun beginWorks(query: String = "", status: String = "") {
        clearWorks()
        mutable.value = mutable.value.copy(workBrowser = WorkBrowserState(active = true, query = query.trim(), status = status))
    }
    suspend fun overviewWorks(query: String, partner: BotRole? = null): List<Work> {
        require(query == query.trim() && query.length <= 120)
        val initial = mutable.value
        check(currentSession() && initial.connected && !initial.needsLogin && "workBrowse" in initial.capabilities)
        val version = generation
        val epoch = memoryEpoch
        val rows = mutableListOf<Work>()
        val roles = initial.roles.filterNot { it.archived }
        val requested = if (partner == null) roles else listOf(roles.single {
            it.id == partner.id && it.conversationId == partner.conversationId
        })
        for (role in requested) {
            val page = guardedTransfer { api.workPage(role.id, query, "", limit = 3) }
            val latest = mutable.value
            check(generation == version && memoryEpoch == epoch && "workBrowse" in latest.capabilities &&
                latest.roles.any { it.id == role.id && it.conversationId == role.conversationId && !it.archived } &&
                page.generation == version && page.epoch == epoch && role.id == page.entryId && page.query == query &&
                page.status.isEmpty() && page.items.all { it.entryId == role.id })
            rows.addAll(page.items)
            if (rows.size >= 3) break
        }
        return rows.take(3)
    }

    suspend fun loadWorks(more: Boolean = false, silent: Boolean = false) {
        val request = workRequest
        val entry = mutable.value.selected ?: return
        operation(silent = true) {
            val old = mutable.value.workBrowser
            if (!old.active || request != workRequest || entry != mutable.value.selected || mutable.value.needsLogin || "workBrowse" !in mutable.value.capabilities) return@operation
            if (more && (old.next == null || old.items.size >= 600)) return@operation
            mutable.value = mutable.value.copy(workBrowser = old.copy(loading = !silent, error = null))
            try {
                require(old.query.length <= 200 && old.status in setOf("", "ongoing", "ended", "needs_input")) { "搜索词或状态无效。" }
                val page = api.workPage(entry, old.query, old.status, if (more) old.next else null,
                    if (silent && !more) old.revision else null, minOf(50, 600 - if (more) old.items.size else 0))
                if (!currentSession() || request != workRequest || entry != mutable.value.selected) return@operation
                check(page.entryId == entry && page.query == old.query && page.status == old.status && page.items.all { it.entryId == entry })
                if (page.generation != generation || page.epoch != memoryEpoch || more && page.revision != old.revision)
                    throw ApiFailure(409, "事项已更新，请重新读取。")
                if (page.unchanged) check(silent && !more && page.revision == old.revision)
                else mutable.value = mutable.value.copy(workBrowser = old.copy(
                    items = (if (more) old.items + page.items else page.items).distinctBy { it.id }, next = page.next,
                    revision = page.revision, total = page.total, loaded = true, error = null))
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                error.propagateAccessFailure()
                if (!currentSession() || request != workRequest || entry != mutable.value.selected) return@operation
                if (error is ApiFailure && error.status == 409) {
                    clearWorks()
                    mutable.value = mutable.value.copy(workBrowser = mutable.value.workBrowser.copy(error = "事项已更新，请重新读取。"))
                    refreshLocked()
                } else mutable.value = mutable.value.copy(workBrowser = mutable.value.workBrowser.copy(
                    error = if (error is ApiFailure || error is IllegalArgumentException) error.message else "暂时无法读取事项，请重试。"))
            } finally {
                if (request == workRequest) mutable.value = mutable.value.copy(workBrowser = mutable.value.workBrowser.copy(loading = false))
            }
        }
    }

    fun clearMemories(close: Boolean = false) {
        memoryRequest++; memoryDetailRequest++
        val old = mutable.value.memoryBrowser
        mutable.value = mutable.value.copy(memoryBrowser = MemoryBrowserState(active = !close && old.active, query = old.query, kind = old.kind))
    }
    fun beginMemories(query: String = "", kind: String = "") {
        clearMemories()
        mutable.value = mutable.value.copy(memoryBrowser = MemoryBrowserState(active = true, query = query.trim(), kind = kind))
    }
    fun closeMemoryDetail() {
        memoryDetailRequest++
        mutable.value = mutable.value.copy(memoryBrowser = mutable.value.memoryBrowser.copy(detail = null))
    }
    suspend fun inspectMemory(id: String) {
        closeMemoryDetail()
        val request = memoryRequest; val detailRequest = memoryDetailRequest
        operation(silent = true) {
            if (!mutable.value.memoryBrowser.active || request != memoryRequest || detailRequest != memoryDetailRequest) return@operation
            mutable.value = mutable.value.copy(memoryBrowser = mutable.value.memoryBrowser.copy(loading = true, error = null))
            try {
                val detail = api.memory(id)
                if (currentSession() && request == memoryRequest && detailRequest == memoryDetailRequest)
                    mutable.value = mutable.value.copy(memoryBrowser = mutable.value.memoryBrowser.copy(detail = detail, error = null))
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                error.propagateAccessFailure()
                if (!currentSession() || request != memoryRequest || detailRequest != memoryDetailRequest) return@operation
                if (error is ApiFailure && error.status in setOf(404, 409)) {
                    clearMemories()
                    mutable.value = mutable.value.copy(memoryBrowser = mutable.value.memoryBrowser.copy(error = "记忆已更新，请重新读取。"))
                } else mutable.value = mutable.value.copy(memoryBrowser = mutable.value.memoryBrowser.copy(error = "暂时无法读取来源，请重试。"))
            } finally {
                if (request == memoryRequest) mutable.value = mutable.value.copy(memoryBrowser = mutable.value.memoryBrowser.copy(loading = false))
            }
        }
    }
    suspend fun loadMemories(more: Boolean = false, silent: Boolean = false) {
        val request = memoryRequest
        operation(silent = true) {
            val old = mutable.value.memoryBrowser
            if (!old.active || request != memoryRequest || mutable.value.needsLogin || "memories" !in mutable.value.capabilities) return@operation
            val browsing = "memoryBrowse" in mutable.value.capabilities
            if (more && (!browsing || old.next == null || old.items.size >= 600)) return@operation
            mutable.value = mutable.value.copy(memoryBrowser = old.copy(loading = !silent, error = null))
            try {
                require(old.query.length <= 200) { "搜索词不能超过 200 字。" }
                val page = if (browsing) api.memoryPage(old.query, old.kind, if (more) old.next else null,
                    if (silent && !more) old.revision else null, minOf(50, 600 - if (more) old.items.size else 0)) else null
                val legacy = if (!browsing) api.memories() else emptyList()
                if (!currentSession() || request != memoryRequest) return@operation
                if (page != null) {
                    check(page.query == old.query && page.kind == old.kind)
                    if (page.generation != generation || page.epoch != memoryEpoch || more && page.revision != old.revision)
                        throw ApiFailure(409, "记忆已更新，请重新读取。")
                    if (page.unchanged) {
                        check(silent && !more && page.revision == old.revision)
                    } else {
                        if (!more) memoryDetailRequest++
                        mutable.value = mutable.value.copy(memoryBrowser = old.copy(
                            items = (if (more) old.items + page.items else page.items).distinctBy { it.id }, next = page.next,
                            revision = page.revision, detail = if (more) mutable.value.memoryBrowser.detail else null, loaded = true, error = null))
                    }
                } else mutable.value = mutable.value.copy(memoryBrowser = old.copy(items = legacy, loaded = true,
                    detail = mutable.value.memoryBrowser.detail?.takeIf { detail -> legacy.any { it.id == detail.item.id && it.version == detail.item.version } }, error = null))
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                error.propagateAccessFailure()
                if (!currentSession() || request != memoryRequest) return@operation
                if (error is ApiFailure && error.status == 409) {
                    clearMemories()
                    mutable.value = mutable.value.copy(memoryBrowser = mutable.value.memoryBrowser.copy(error = "记忆已更新，请重新读取。"))
                    refreshLocked()
                } else mutable.value = mutable.value.copy(memoryBrowser = mutable.value.memoryBrowser.copy(
                    error = if (error is ApiFailure || error is IllegalArgumentException) error.message else "暂时无法读取记忆，请重试。"))
            } finally {
                if (request == memoryRequest) mutable.value = mutable.value.copy(memoryBrowser = mutable.value.memoryBrowser.copy(loading = false))
            }
        }
    }

    fun clearMessageContext() {
        contextRequest++
        mutable.value = mutable.value.copy(messageContext = null, contextBusy = false, contextError = null)
    }

    suspend fun openMessageContext(anchor: MessageRef) {
        clearMessageContext()
        val request = contextRequest
        val entry = mutable.value.selected ?: return
        contextPage(entry, anchor, request)
    }
    suspend fun moreMessageContext(older: Boolean) {
        val page = mutable.value.messageContext ?: return
        if (page.items.size >= 600) return
        val position = (if (older) page.before else page.after) ?: return
        contextPage(page.entryId, page.anchor, contextRequest, if (older) position else null, if (older) null else position)
    }
    private suspend fun contextPage(entry: String, anchor: MessageRef, request: Long, before: String? = null, after: String? = null) = operation {
        if (request != contextRequest || entry != mutable.value.selected) return@operation
        val old = mutable.value.messageContext
        if ((before != null && before != old?.before) || (after != null && after != old?.after)) return@operation
        if (old != null && old.items.size >= 600) return@operation
        require("messageContext" in mutable.value.capabilities) { "当前服务尚未开放消息定位。" }
        mutable.value = mutable.value.copy(contextBusy = true, contextError = null)
        try {
            val page = api.messageContext(entry, anchor, memoryEpoch, before, after, minOf(30, 600 - (old?.items?.size ?: 0)))
            if (request != contextRequest || entry != mutable.value.selected || !currentSession()) return@operation
            check(page.entryId == entry && page.anchor == anchor)
            if (page.generation != generation || page.epoch != memoryEpoch) throw ApiFailure(409, "历史已更新，请重新搜索。")
            if ((before != null && before == page.before) || (after != null && after == page.after)) {
                mutable.value = mutable.value.copy(messageContext = null, contextError = "前后文分页位置没有前进，请返回重新定位。")
                return@operation
            }
            val items = when {
                before != null -> page.items + old?.items.orEmpty()
                after != null -> old?.items.orEmpty() + page.items
                else -> page.items
            }.distinctBy { it.role to it.id }
            mutable.value = mutable.value.copy(messageContext = page.copy(items = items,
                before = if (after != null) old?.before else page.before, after = if (before != null) old?.after else page.after))
        } catch (error: ApiFailure) {
            if (request != contextRequest && error.status !in setOf(401, 403)) return@operation
            if (error.status in setOf(404, 409)) {
                mutable.value = mutable.value.copy(messageContext = null, contextError = "原消息或历史内容已更新，请返回重新搜索。",
                    searchResults = emptyList(), searchCursor = null, searchDone = false)
            } else throw error
        } finally { if (request == contextRequest) mutable.value = mutable.value.copy(contextBusy = false) }
    }

    private fun withdrawAccess(error: ApiFailure) {
        clearBrowser(close = true)
        clearCommitments(close = true)
        clearGrowth(close = true)
        clearAgenda()
        clearWorks(close = true)
        clearMemories(close = true)
        clearMessageContext()
        clearWorkLocked()
        generation = null
        memoryEpoch = -1L
        cursor = 0
        historyPrefixSize = 0
        mutable.value = BotState(pending = mutable.value.pending, needsLogin = error.status == 401 || error.accountDenied, error = error.message)
        boundSession?.let(store::clearCacheFor)
    }
    private suspend fun operation(silent: Boolean = false, block: suspend () -> Unit) = mutex.withLock {
        if (!currentSession()) return@withLock
        if (!silent) mutable.value = mutable.value.copy(busy = true, error = null)
        try { block() }
        catch (error: CancellationException) { throw error }
        catch (error: Exception) {
            if (!currentSession()) return@withLock
            if (error is ApiFailure && error.status in setOf(401, 403)) {
                withdrawAccess(error)
                return@withLock
            }
            val message = when (error) {
                is ApiFailure -> error.message
                is IllegalArgumentException -> error.message ?: "输入无效。"
                else -> "连接中断，稍后可刷新；未确认的消息保留原编号重试。"
            }
            mutable.value = mutable.value.copy(liveReply = null)
            if (!mutable.value.needsLogin && error !is ApiFailure && error !is IllegalArgumentException) {
                val cache = withContext(Dispatchers.IO) { runCatching { cacheForSession() }.getOrNull() }
                if (!currentSession()) return@withLock
                if (cache != null) mutable.value = mutable.value.copy(connected = true, offline = true, cachedAt = cache.savedAt,
                    roles = if (mutable.value.roles.isEmpty()) cache.roles else mutable.value.roles,
                    messages = if (mutable.value.messages.isEmpty() && mutable.value.selected == cache.entryId) cache.messages else mutable.value.messages)
            }
            mutable.value = if (silent) mutable.value.copy(syncIssue = "连接暂时中断，正在重试")
                else mutable.value.copy(error = message)

        } finally { if (!silent) mutable.value = mutable.value.copy(busy = false) }
    }

    private suspend fun refreshLocked(refreshDetails: Boolean = true) {
        val hello = try { api.handshake() } catch (failure: ApiFailure) {
            if (boundSession?.gateway != null && failure.status == 403)
                throw ApiFailure(403, failure.message ?: "网关拒绝了当前账号。", accountDenied = true)
            throw failure
        }
        if (!currentSession()) return
        // Publish withdrawals immediately even if a later inbox or snapshot read fails.
        val directory = hello.projects?.let { ProjectDirectory(hello.generation, hello.memoryEpoch, it, projectConnectionId,
            "nativeResources" in hello.capabilities, "resourceLists" in hello.capabilities, "projectActivity" in hello.capabilities) }
        if (mutable.value.projectDirectory != directory) mutable.value = mutable.value.copy(projectDirectory = directory)
        if (generation != hello.generation || memoryEpoch != hello.memoryEpoch || "browserHandoff" !in hello.capabilities) clearBrowser()
        if (generation != hello.generation || memoryEpoch != hello.memoryEpoch || "commitmentDetails" !in hello.capabilities || ("commitmentBrowse" in mutable.value.capabilities) != ("commitmentBrowse" in hello.capabilities)) clearCommitments()
        mutable.value.agenda.entryId?.let { entry ->
            val previous = mutable.value.roles.find { it.id == entry }
            val next = hello.roles.find { it.id == entry }
            if ("agenda" !in hello.capabilities || next == null || next.archived && mutable.value.selected == null)
                clearAgenda()
            else if (generation != hello.generation || memoryEpoch != hello.memoryEpoch || previous?.conversationId != next.conversationId)
                clearAgenda(entry)
        }
        val currentRole = mutable.value.roles.find { it.id == mutable.value.selected }
        val contacts = hello.roles.associateBy { it.id }
        val nextRole = mutable.value.selected?.let(contacts::get)
        if (generation != hello.generation || memoryEpoch != hello.memoryEpoch || "growth" !in hello.capabilities ||
            currentRole?.personaId != nextRole?.personaId || currentRole?.name != nextRole?.name ||
            ("growthSnapshots" in mutable.value.capabilities) != ("growthSnapshots" in hello.capabilities)) clearGrowth()
        if (generation != hello.generation || memoryEpoch != hello.memoryEpoch || "workBrowse" !in hello.capabilities) clearWorks()
        if (generation != hello.generation || memoryEpoch != hello.memoryEpoch || "memories" !in hello.capabilities ||
            ("memoryBrowse" in mutable.value.capabilities) != ("memoryBrowse" in hello.capabilities)) clearMemories()
        if ("workDetails" !in hello.capabilities) clearWorkLocked()
        else if ("artifactText" !in hello.capabilities) {
            openArtifactId = null
            mutable.value = mutable.value.copy(artifactText = null)
        }
        val historyAllowed = canReadHistory(hello.capabilities)
        if (!historyAllowed && canReadHistory(mutable.value.capabilities)) {
            clearMessageSearch()
            clearMessageContext()
            mutable.value = mutable.value.copy(messages = mutable.value.messages.drop(historyPrefixSize), historyCursor = null)
            historyPrefixSize = 0
        }
        if ("messageContext" !in hello.capabilities) clearMessageContext()
        if (mutable.value.capabilities != hello.capabilities) {
            // Apply withdrawals before the next network read. Don't grant new native tools
            // until the matching inbox or snapshot has been checked.
            val available = if (boundSession?.gateway != null) hello.capabilities
                else mutable.value.capabilities.intersect(hello.capabilities)
            mutable.value = mutable.value.copy(capabilities = available,
                works = if (boundSession?.gateway == null || "work" in available) mutable.value.works else emptyList())
        }
        if (generation != null && generation != hello.generation) {
            clearMessageContext()
            mutable.value = mutable.value.copy(searchResults = emptyList(), searchCursor = null, searchDone = false)
        }
        val cache = withContext(Dispatchers.IO) { cacheForSession() }
        val epochChanged = cache != null && cache.epoch != hello.memoryEpoch || memoryEpoch >= 0 && memoryEpoch != hello.memoryEpoch
        fun replaced(role: BotRole) = contacts[role.id]?.conversationId != role.conversationId
        val invalidated = epochChanged || cache?.roles?.any(::replaced) == true
        // A retired conversation must disappear even if the following inbox or snapshot fails.
        if (mutable.value.selected != null && (nextRole == null || currentRole != null && replaced(currentRole))) {
            changeEntry(nextRole?.id)
            generation = null
        }
        if (epochChanged) {
            clearMessageContext()
            clearMessageSearch()
            historyPrefixSize = 0
            generation = null
            mutable.value = mutable.value.copy(messages = emptyList(), historyCursor = null, roles = hello.roles,
                works = emptyList(), workDetail = null, artifactText = null, liveReply = null, browserHandoffCount = 0)
        } else if (mutable.value.roles.any(::replaced)) {
            mutable.value = mutable.value.copy(roles = mutable.value.roles.mapNotNull { role ->
                if (replaced(role)) contacts[role.id] else role
            })
        }
        if (invalidated) clearSessionCache()
        val previous = mutable.value
        val selected = nextRole?.id
        var messages = emptyList<Message>()
        var cacheMessages = emptyList<Message>()
        var historyCursor: String? = null
        var works = emptyList<Work>()
        var browserHandoffCount = 0
        var nextCursor = cursor
        // Handshake has identities only. Do not publish its empty summaries while inbox loads.
        val roles = if (selected == null && "inbox" in hello.capabilities) {
            val inbox = api.inbox()
            if (inbox.generation != hello.generation) { generation = null; throw ApiFailure(409, "服务正在重启，请刷新。") }
            val summaries = inbox.items.associateBy { it.entryId }
            hello.roles.map { role ->
                val summary = summaries[role.id]
                role.copy(preview = summary?.text.orEmpty(), lastMessageAt = summary?.at ?: 0, activeWorks = summary?.activeWorks ?: 0)
            }.sortedByDescending { it.lastMessageAt }
        } else {
            val prior = previous.roles.associateBy { it.id }
            hello.roles.map { role ->
                prior[role.id]?.takeIf { it.conversationId == role.conversationId }?.let { old ->
                    role.copy(preview = old.preview, lastMessageAt = old.lastMessageAt, activeWorks = old.activeWorks)
                } ?: role
            }
        }
        if (selected != null) {
            val snapshot = api.snapshot(selected)
            if (!currentSession()) return
            if (snapshot.memoryEpoch != hello.memoryEpoch || snapshot.conversationId != nextRole.conversationId) {
                generation = null
                changeEntry(selected)
                mutable.value = mutable.value.copy(roles = hello.roles, projectDirectory = null)
                if (!invalidated) clearSessionCache()
                throw ApiFailure(409, "对话已更新，请刷新后继续。")
            }
            if (snapshot.generation != hello.generation) { generation = null; throw ApiFailure(409, "服务正在重启，请刷新后继续。") }
            nextCursor = snapshot.cursor
            // Replace authoritative content, including withdrawals, in one publication.
            if (memoryEpoch != snapshot.memoryEpoch || generation != hello.generation || currentRole?.conversationId != snapshot.conversationId) {
                clearBrowser()
                clearCommitments()
                clearGrowth()
                clearAgenda(mutable.value.agenda.entryId)
                clearWorks()
                clearMemories()
                clearMessageContext()
                historyPrefixSize = 0
                mutable.value = mutable.value.copy(liveReply = null)
                mutable.value = mutable.value.copy(searchResults = emptyList(), searchCursor = null, searchDone = false)
            }
            memoryEpoch = snapshot.memoryEpoch
            messages = if (historyPrefixSize > 0 && historyAllowed) mergeHistory(previous.messages, snapshot) else snapshot.messages
            // On independent gateways history is a separate grant, so never persist that prefix.
            cacheMessages = if (boundSession?.gateway != null) snapshot.messages else messages
            historyPrefixSize = messages.size - snapshot.messages.size
            historyCursor = when {
                !historyAllowed -> null
                historyPrefixSize > 0 -> previous.historyCursor
                else -> snapshot.historyCursor
            }
            works = if (boundSession?.gateway == null || "work" in hello.capabilities) snapshot.works.filter { it.entryId == selected } else emptyList()
            if ("browserHandoff" in hello.capabilities) browserHandoffCount = snapshot.browserHandoffCount
        }
        if (!currentSession()) return
        generation = hello.generation
        if (selected == null) {
            memoryEpoch = hello.memoryEpoch
            historyPrefixSize = 0
        }
        mutable.value = mutable.value.copy(connected = true, needsLogin = false, roles = roles,
            asideScope = if ("readOnlyAside" in hello.capabilities) "$projectConnectionId:${hello.generation}:${hello.memoryEpoch}" else null,
            capabilities = hello.capabilities, selected = selected, messages = messages, works = works, historyCursor = historyCursor, syncIssue = null, offline = false, cachedAt = 0,
            browserHandoffCount = browserHandoffCount)
        if (selected == null) clearMessageContext()
        if (selected == null) clearWorks(close = true)
        if (selected == null) clearBrowser(close = true)
        if (selected == null) clearCommitments(close = true)
        if (selected == null) clearGrowth(close = true)
        withContext(Dispatchers.IO) { runCatching {
            val server = boundSession?.baseUrl
            if (server != null) {
                val old = cache?.takeUnless { invalidated }
                val retained = old?.takeIf { selected == null && it.entryId != null }?.let { saved ->
                    val conversation = saved.roles.find { it.id == saved.entryId }?.conversationId
                    saved.takeIf { roles.any { it.id == saved.entryId && it.conversationId == conversation } }
                }
                val saved = OfflineCache(server, hello.memoryEpoch, System.currentTimeMillis(), roles, selected ?: retained?.entryId,
                    if (selected != null) cacheMessages.takeLast(200).map { it.offlineCopy() } else retained?.messages.orEmpty(), boundSession.id)
                if (old?.copy(savedAt = saved.savedAt) != saved) {
                    if (retained != null) store.writeCacheIfUnchanged(retained, saved)
                    else store.writeCache(saved)
                }
            }
        } }
        if (!currentSession() || mutable.value.selected != selected || generation != hello.generation) return
        cursor = nextCursor
        if (selected == null || "workDetails" !in hello.capabilities) clearWorkLocked()
        else if (refreshDetails) refreshWorkLocked()
    }
    private suspend fun clearSessionCache() = withContext(Dispatchers.IO) {
        boundSession?.let(store::clearCacheFor)
    }
    suspend fun markAttention(entry: String, key: String, version: Long) {
        val session = boundSession ?: return
        if (!currentSession() || mutable.value.selected != entry || mutable.value.offline || version <= 0) return
        withContext(Dispatchers.IO) { runCatching { store.markAttention(session, entry, key, version) } }
    }

    suspend fun markVisible(entry: String, messageId: String) = mutex.withLock {
        val session = boundSession ?: return@withLock
        val state = mutable.value
        if (!currentSession() || state.offline || state.needsLogin || !state.connected ||
            state.selected != entry || state.messages.lastOrNull()?.id != messageId) return@withLock
        withContext(Dispatchers.IO) {
            runCatching { store.markRead(session, entry, messageId, cursor) }
        }
    }

    suspend fun refresh(silent: Boolean = false) = operation(silent = silent && mutable.value.connected) { refreshLocked() }
    suspend fun select(entryId: String?, stillRequested: () -> Boolean = { true },
        beforeSelect: (BotState) -> Boolean = { true }, onSelected: () -> Unit = {}) = operation {
        if (!stillRequested()) return@operation
        require(entryId == null || entryId == mutable.value.selected || mutable.value.roles.any { it.id == entryId }) {
            "这位伙伴已不可用，请重新选择。"
        }
        if (!beforeSelect(mutable.value)) return@operation
        if (entryId != mutable.value.selected) changeEntry(entryId)
        onSelected()
        refreshLocked()
    }
    private fun changeEntry(entryId: String?) {
        clearBrowser(close = true)
        clearCommitments(close = true)
        clearGrowth(close = true)
        clearAgenda()
        clearWorks(close = true)
        clearMemories(close = true)
        clearMessageContext()
        clearMessageSearch()
        cursor = 0; memoryEpoch = -1; historyPrefixSize = 0
        mutable.value = mutable.value.copy(commitments = CommitmentState(), selected = entryId, messages = emptyList(), works = emptyList(),
            liveReply = null, workBrowser = WorkBrowserState(), browserHandoffCount = 0, historyCursor = null)
        clearWorkLocked()
    }
    suspend fun poll() = operation(silent = true) {
        val state = mutable.value
        if (state.needsLogin) return@operation
        if (generation == null || state.selected == null || state.syncIssue != null || state.offline) {
            refreshLocked()
            return@operation
        }
        if ("liveReplies" in state.capabilities) {
            val entry = state.selected
            val live = api.live(entry)
            if (!currentSession()) return@operation
            check(live.entryId == entry)
            if (live.generation != generation) { mutable.value = mutable.value.copy(liveReply = null); refreshLocked(); return@operation }
            val ended = mutable.value.liveReply != null && live.reply == null
            mutable.value = mutable.value.copy(liveReply = live.reply)
            if (ended) { refreshLocked(); return@operation }
        }
        val events = api.events(cursor)
        if (!currentSession()) return@operation
        if (events.generation != generation || events.resetRequired || events.changed || events.hasMore) refreshLocked()
        else if (events.cursor >= cursor) { cursor = events.cursor; mutable.value = mutable.value.copy(syncIssue = null) }
        else refreshLocked()
    }
    // Allocate keys only for the incoming page, even after hundreds of earlier pages.
    private fun List<Message>.idsByRole(): Map<String, MutableSet<String>> {
        val ids = mutableMapOf<String, MutableSet<String>>()
        for (message in this) ids.getOrPut(message.role) { mutableSetOf() }.add(message.id)
        return ids
    }

    private fun newMessages(loaded: List<Message>, page: List<Message>): List<Message> {
        if (page.isEmpty()) return emptyList()
        val ids = page.idsByRole()
        for (message in loaded) ids[message.role]?.remove(message.id)
        return page.filter { ids.getValue(it.role).remove(it.id) }
    }

    // A snapshot replaces the whole recent window. Keep only a contiguous prefix:
    // without overlap the fresh cursor is the only way to load the missing interval.
    private fun mergeHistory(loaded: List<Message>, snapshot: Snapshot): List<Message> {
        val recent = snapshot.messages
        if (snapshot.historyCursor == null || recent.isEmpty()) return recent
        val start = loaded.size - recent.size
        if (start > 0 && loaded.subList(start, loaded.size) == recent) return loaded
        val ids = recent.idsByRole()
        val boundary = loaded.indexOfFirst { ids[it.role]?.contains(it.id) == true }
        if (boundary <= 0) return recent
        val anchor = loaded[boundary]
        if (anchor.role != recent.first().role || anchor.id != recent.first().id) return recent
        return loaded.subList(0, boundary) + recent
    }

    suspend fun loadHistory() {
        val requested = mutable.value
        val entry = requested.selected ?: return
        val before = requested.historyCursor ?: return
        if (requested.historyBusy) return
        operation(silent = true) {
            if (entry != mutable.value.selected || before != mutable.value.historyCursor) return@operation
            if (!canReadHistory(mutable.value.capabilities)) return@operation
            loadHistoryPage(entry, before)
        }
    }

    private suspend fun loadHistoryPage(entry: String, before: String) {
        mutable.value = mutable.value.copy(historyBusy = true)
        try {
            val page = api.history(entry, before)
            if (!currentSession()) return
            if (page.generation != generation || page.epoch != memoryEpoch) { refreshLocked(); return }
            check(page.entryId == entry && page.query.isEmpty())
            val loaded = mutable.value.messages
            val additions = newMessages(loaded, page.items)
            if (page.next == before) throw ApiFailure(409, "历史分页位置没有前进，请重新读取。")
            historyPrefixSize += additions.size
            mutable.value = mutable.value.copy(messages = if (additions.isEmpty()) loaded else additions + loaded,
                historyCursor = page.next)
        } catch (error: ApiFailure) {
            if (error.status == 409) { memoryEpoch = -1; refreshLocked() } else throw error
        } finally { mutable.value = mutable.value.copy(historyBusy = false) }
    }
    private var messageSearchRequest = 0L

    fun clearMessageSearch() {
        messageSearchRequest++
        mutable.value = mutable.value.copy(searchQuery = "", searchResults = emptyList(), searchCursor = null, searchDone = false)
    }

    suspend fun searchMessages(query: String, more: Boolean = false) {
        val request = messageSearchRequest
        val state = mutable.value
        val entry = state.selected ?: return
        val before = if (more) {
            if (state.searchQuery != query) return
            state.searchCursor ?: return
        } else null
        operation { searchPage(entry, request, query, before) }
    }

    private suspend fun searchPage(entry: String, request: Long, query: String, before: String?) {
        val state = mutable.value
        if (request != messageSearchRequest || entry != state.selected || !canReadHistory(state.capabilities)) return
        if (before != null && (state.searchQuery != query || state.searchCursor != before)) return
        require(query.isNotBlank() && query.length <= 200) { "请输入 1–200 字的搜索词。" }
        if (before == null) mutable.value = mutable.value.copy(searchQuery = query, searchResults = emptyList(), searchCursor = null, searchDone = false)
        try {
            val page = api.history(entry, before, query)
            if (request != messageSearchRequest || !currentSession()) return
            check(page.entryId == entry && page.query == query.trim())
            if (page.generation != generation || page.epoch != memoryEpoch) throw ApiFailure(409, "历史已更新，请重新搜索。")
            if (before != null && page.next == before) {
                mutable.value = mutable.value.copy(searchCursor = null, error = "搜索分页位置没有前进，请重新搜索。")
                return
            }
            val loaded = mutable.value.searchResults
            mutable.value = mutable.value.copy(searchResults = loaded + newMessages(loaded, page.items.asReversed()),
                searchCursor = page.next, searchDone = true)
        } catch (error: ApiFailure) {
            if (request != messageSearchRequest && error.status !in setOf(401, 403)) return
            if (error.status == 409) {
                clearMessageContext()
                mutable.value = mutable.value.copy(searchResults = emptyList(), searchCursor = null, searchDone = false)
                refreshLocked()
            }
            throw error
        }
    }
    suspend fun artifactContent(artifact: Artifact, entryId: String) = guardedTransfer { api.artifactContent(artifact, entryId) }
    fun clearLiveReply() { mutable.value = mutable.value.copy(liveReply = null) }
    private fun persist(pending: List<PendingCommand>, consume: PendingCommand? = null) {
        store.update { current ->
            check(currentSession(current.session)) { "连接已变更，请在当前连接重试。" }
            var saved = current.copy(pending = pending)
            // Consuming the draft and queuing its command is one durable write.
            // A killed process cannot restore both an already queued message and its sendable draft.
            if (consume != null) saved = if (consume.action == "message") saved.copy(
                resourceDrafts = if (consume.resource != null && saved.resourceDrafts[consume.entryId] == consume.resource) saved.resourceDrafts - consume.entryId else saved.resourceDrafts,
                drafts = if (saved.drafts[consume.entryId]?.trim() == consume.text) saved.drafts - consume.entryId else saved.drafts,
                attachmentDrafts = saved.attachmentDrafts + (consume.entryId to saved.attachmentDrafts[consume.entryId].orEmpty()
                    .filterNot { draft -> consume.attachments.any { it.id == draft.id } }))
            else saved.copy(workDrafts = if (consume.action == "work.resume" && saved.workDrafts[consume.workId]?.trim() == consume.text)
                saved.workDrafts - requireNotNull(consume.workId) else saved.workDrafts)
            if (consume?.action?.let(::commitmentNeedsText) == true && saved.commitmentDrafts[consume.commitmentId]?.trim() == consume.text)
                saved = saved.copy(commitmentDrafts = saved.commitmentDrafts - requireNotNull(consume.commitmentId))
            saved
        } // disk commit precedes network and UI acknowledgement
        mutable.value = mutable.value.copy(pending = pending)
    }
    suspend fun uploadAttachmentSource(id: String, entryId: String, name: String, mediaType: String, source: AttachmentSource): Attachment {
        require("attachments" in mutable.value.capabilities && mutable.value.roles.any { it.id == entryId }) { "当前服务尚未启用附件上传。" }
        return guardedTransfer { api.uploadAttachmentSource(id, entryId, name, mediaType, source) }
    }
    suspend fun uploadAttachment(id: String, entryId: String, name: String, mediaType: String, bytes: ByteArray): Attachment {
        require("attachments" in mutable.value.capabilities && mutable.value.roles.any { it.id == entryId }) { "当前服务尚未启用附件上传。" }
        return guardedTransfer { api.uploadAttachment(id, entryId, name, mediaType, bytes) }
    }
    suspend fun copyAttachment(attachment: Attachment, entryId: String, output: java.io.OutputStream) =
        guardedTransfer { api.copyAttachment(attachment, entryId, output) }
    suspend fun attachmentContent(attachment: Attachment, entryId: String) = guardedTransfer { api.attachmentContent(attachment, entryId) }
    // Independent reads can run alongside the inbox. Serialize only a resulting access withdrawal.
    private suspend fun <T> guardedTransfer(block: suspend () -> T): T {
        check(currentSession() && !mutable.value.needsLogin) { "助手连接已变化，请重新读取。" }
        return try {
            block().also { check(currentSession() && !mutable.value.needsLogin) { "助手连接已变化，请重新读取。" } }
        } catch (error: ApiFailure) {
            if (error.status in setOf(401, 403)) mutex.withLock { if (currentSession()) withdrawAccess(error) }
            throw error
        }
    }
    suspend fun reviewWork(work: Work): String {
        val version = requireNotNull(generation)
        val epoch = memoryEpoch
        fun valid() = currentSession() && version == generation && epoch == memoryEpoch && mutable.value.run {
            connected && !offline && !needsLogin && selected == work.entryId && "resultConfirmation" in capabilities &&
                workDetail?.work == work
        }
        require(valid())
        return api.reviewWork(work, version, epoch).also { require(valid()) }
    }
    suspend fun temporary(entry: String, text: String, material: ChatMaterial): String {
        val version = requireNotNull(generation)
        val epoch = memoryEpoch
        fun valid() = currentSession() && version == generation && epoch == memoryEpoch && mutable.value.run {
            connected && selected == entry && !needsLogin && !offline && "scopedMaterial" in capabilities
        }
        require(valid() && text.isNotBlank() && material.use == "once") { "临时材料仅在线可用，请检查伙伴与连接。" }
        val answer = api.temporary(entry, version, text, material.copy(epoch = epoch))
        require(valid()) { "会话已变更，临时结果已丢弃。" }
        return answer
    }
    suspend fun send(text: String, attachments: List<Attachment> = emptyList(), resource: ResourceDraft? = null,
        material: ChatMaterial? = null, onQueued: () -> Unit = {}): Boolean {
        var queued = false
        val entryId = mutable.value.selected
        val conversation = mutable.value.roles.find { it.id == entryId }?.conversationId
        operation {
            requireNotNull(entryId)
            if (mutable.value.selected != entryId || mutable.value.needsLogin ||
                mutable.value.roles.find { it.id == entryId }?.conversationId != conversation) return@operation
            require(boundSession?.gateway == null || "chat" in mutable.value.capabilities) { "当前网关未开放消息发送。" }
            require((text.isNotBlank() || attachments.isNotEmpty() || resource != null) && text.length <= 4000) { "请填写消息或添加内容，文字最多 4000 字。" }
            require(resource == null || "nativeResources" in mutable.value.capabilities) { "当前助手服务尚未支持项目卡片。" }
            require(resource?.ref?.supportsLifeCard(mutable.value.capabilities) != false) { "当前连接未支持这张生活资料卡。" }
            require(resource?.ref?.lifeSourceScope == null || "lifeSource" in mutable.value.capabilities) { "当前助手服务无法核对这张生活卡片的来源。" }
            require(attachments.isEmpty() || "attachments" in mutable.value.capabilities) { "当前服务尚未启用附件消息。" }
            require(mutable.value.pending.size < 20) { "请先处理已有待发送消息。" }
            require(material == null || material.use == "task" && "scopedMaterial" in mutable.value.capabilities &&
                resource == null && !conversation.isNullOrBlank() && memoryEpoch >= 0 && material.expiresAt > System.currentTimeMillis()) { "材料已过期或当前服务不支持，请重新选择。" }
            val message = PendingCommand(UUID.randomUUID().toString(), entryId, text.trim(), System.currentTimeMillis(),
                attachments = attachments, resource = resource, material = material?.copy(epoch = memoryEpoch, conversationId = conversation))
            persist(mutable.value.pending + message, consume = message)
            queued = true
            onQueued()
            transmit(message)
        }
        return queued
    }
    suspend fun retry(id: String) = operation {
        val message = mutable.value.pending.first { it.id == id }
        require(!message.versionConflict) { "事项版本已变化，请取回内容后重新提交。" }
        transmit(message)
    }
    private suspend fun transmit(message: PendingCommand) {
        refreshLocked(refreshDetails = false)
        check(currentSession() && !mutable.value.needsLogin) { "助手连接已变化，请重新读取。" }
        require(mutable.value.roles.any { it.id == message.entryId }) { "原角色已不可用，消息尚未重发。" }
        message.material?.let { item ->
            require(item.epoch == memoryEpoch && item.expiresAt > System.currentTimeMillis() &&
                mutable.value.selected == message.entryId && !item.conversationId.isNullOrBlank() &&
                mutable.value.roles.any { it.id == message.entryId && it.conversationId == item.conversationId }) {
                "材料或原会话已变化，请切回原伙伴核对，过期材料需重新选择。"
            }
        }
        require(message.supportedBy(mutable.value.capabilities, boundSession?.gateway != null)) { "当前服务未开放这项操作。" }
        try {
            api.send(message, requireNotNull(generation))
        } catch (error: ApiFailure) {
            if (error.status == 409 && message.workId != null) {
                val latest = if (openWorkId == message.workId) {
                    refreshWorkLocked()
                    mutable.value.workDetail?.work
                } else {
                    // Check the target without reopening the old detail or replacing the current one.
                    try {
                        api.work(message.workId, message.entryId).work.takeIf { it.entryId == message.entryId }
                    } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
                    catch (_: Exception) { null }
                }
                if (latest?.id == message.workId && latest.version != message.expectedVersion) {
                    persist(mutable.value.pending.map { if (it.id == message.id) it.copy(versionConflict = true) else it })
                }
            }
            if (error.status in setOf(404, 409) && (message.commitmentId != null || message.memoryId != null)) {
                // A server restart also returns 409. Only retire the operation on the same generation.
                val current = try { api.handshake() }
                    catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
                    catch (_: IOException) { null }
                if (current != null && current.generation == generation && current.memoryEpoch == memoryEpoch) {
                    persist(mutable.value.pending.map { if (it.id == message.id) it.copy(versionConflict = true) else it })
                }
            }
            if (message.resource == null || error.status != 403 || error.accountDenied) throw error
            // A domain grant can be withdrawn while this chat is still accessible.
            refreshLocked(refreshDetails = false)
            throw IllegalArgumentException("当前连接无法发送这张项目卡片。可以稍后重试，或移除这条待发记录。")
        }
        persist(mutable.value.pending.filterNot { it.id == message.id })
        // An accepted command is not a completed answer; the subsequent snapshot is authoritative.
        refreshLocked()
    }
    private fun clearWorkLocked() {
        openWorkId = null; openArtifactId = null
        mutable.value = mutable.value.copy(workDetail = null, artifactText = null)
    }
    suspend fun closeArtifact() = mutex.withLock { openArtifactId = null; mutable.value = mutable.value.copy(artifactText = null) }
    suspend fun closeWork() = mutex.withLock { clearWorkLocked() }
    fun dismissError(message: String) {
        mutable.update { if (it.error == message) it.copy(error = null) else it }
    }
    private suspend fun refreshWorkLocked() {
        val id = openWorkId ?: return
        val entryId = mutable.value.selected ?: return clearWorkLocked()
        val detail = try {
            api.work(id, entryId).also { check(it.work.entryId == entryId && it.work.id == id) }
        } catch (error: Exception) {
            if (error is ApiFailure && error.status in setOf(401, 403, 404, 410))
                mutable.value = mutable.value.copy(workDetail = null, artifactText = null)
            throw error
        }
        val artifact = openArtifactId?.let { requested ->
            detail.artifacts.find { it.id == requested && it.textPreview }
        }
        if (artifact == null) {
            openArtifactId = null
            mutable.value = mutable.value.copy(workDetail = detail, artifactText = null)
            return
        }
        // A transient failure may keep an identical preview, never text from a replaced file.
        val previous = mutable.value
        val unchanged = previous.workDetail?.artifacts?.contains(artifact) == true
        mutable.value = previous.copy(workDetail = detail, artifactText = previous.artifactText?.takeIf {
            unchanged && it.id == artifact.id && it.workId == id
        })
        val preview = try {
            api.artifact(artifact.id, entryId).also { check(it.workId == id && it.id == artifact.id) }
        } catch (error: Exception) {
            if (error is ApiFailure && error.status in setOf(401, 403, 404, 410))
                mutable.value = mutable.value.copy(workDetail = detail, artifactText = null)
            throw error
        }
        mutable.value = mutable.value.copy(workDetail = detail, artifactText = preview)
    }
    suspend fun openWork(id: String, artifactId: String? = null) = operation {
        require("workDetails" in mutable.value.capabilities) { "当前服务尚未开放事项详情。" }
        require(artifactId == null || "artifactText" in mutable.value.capabilities) { "当前服务尚未开放成果预览。" }
        if (openWorkId != id || openArtifactId != artifactId) clearWorkLocked()
        openWorkId = id
        openArtifactId = artifactId
        refreshWorkLocked()
    }
    suspend fun previewArtifact(id: String) = operation {
        require(mutable.value.workDetail?.artifacts?.any { it.id == id && it.textPreview } == true)
        openArtifactId = id
        mutable.value = mutable.value.copy(artifactText = null)
        refreshWorkLocked()
    }
    suspend fun openMessageArtifact(message: Message): ArtifactText? {
        var opened: ArtifactText? = null
        operation {
            val state = mutable.value
            val entry = state.selected ?: return@operation
            val id = message.artifactId ?: return@operation
            require(message.role == "assistant" && message in state.messages && "artifactText" in state.capabilities && "workDetails" in state.capabilities)
            val preview = api.artifact(id, entry)
            check(preview.id == id)
            val work = api.work(preview.workId, entry)
            check(work.work.entryId == entry && work.work.id == preview.workId && work.artifacts.any { it.id == id && it.textPreview })
            if (currentSession() && mutable.value.selected == entry && message in mutable.value.messages) {
                openWorkId = work.work.id
                openArtifactId = id
                mutable.value = mutable.value.copy(workDetail = work, artifactText = preview)
                opened = preview
            }
        }
        return opened
    }
    suspend fun submitCommitment(item: Commitment, action: String, text: String): Boolean {
        var queued = false
        operation {
            require(mutable.value.selected == item.entryId && mutable.value.commitments.page?.items?.contains(item) == true) { "持续事项已变化，请重新读取。" }
            require(action in commitmentActions && action in item.allowedActions) { "当前状态不支持该操作。" }
            require(!commitmentNeedsText(action) || text.isNotBlank() && text.length <= 4000) { "请填写 1–4000 字的当前要求。" }
            require(mutable.value.pending.none { it.commitmentId == item.id && !it.versionConflict }) { "请先核对这项委托的待发操作。" }
            require(mutable.value.pending.size < 20) { "请先处理已有待发记录。" }
            val command = PendingCommand(UUID.randomUUID().toString(), item.entryId, if (commitmentNeedsText(action)) text.trim() else "",
                System.currentTimeMillis(), action = action, expectedVersion = item.version, commitmentId = item.id)
            persist(mutable.value.pending + command, consume = command)
            queued = true
            try { transmit(command) } finally { clearCommitments() }
        }
        return queued
    }
    suspend fun submitWork(action: String, text: String, expected: Work? = mutable.value.workDetail?.work): Boolean {
        var queued = false
        operation {
            val detail = mutable.value.workDetail ?: return@operation
            if (detail.work.entryId != mutable.value.selected || mutable.value.needsLogin) return@operation
            require(expected != null && expected.id == detail.work.id && expected.entryId == detail.work.entryId &&
                expected.version == detail.work.version) { "事项已更新，请核对后再操作。" }
            require(mutable.value.pending.none { it.workId == detail.work.id }) { "请先核对这项工作的待发操作。" }
            require(action in detail.allowedActions) { "当前状态不支持该操作。" }
            require(action != "work.resume" || text.isNotBlank() && text.length <= 4000) { "请填写 1–4000 字的补充要求。" }
            require(mutable.value.pending.size < 20) { "请先处理已有待发记录。" }
            val command = PendingCommand(UUID.randomUUID().toString(), detail.work.entryId, if (action != "work.resume") "" else text.trim(),
                System.currentTimeMillis(), action, detail.work.id, detail.work.version)
            persist(mutable.value.pending + command, consume = command)
            queued = true
            transmit(command)
        }
        return queued
    }
    private suspend fun <T> guardedRead(block: suspend () -> T): T = mutex.withLock {
        check(currentSession() && !mutable.value.needsLogin) { "助手连接已变化，请重新读取。" }
        try { block().also { check(currentSession()) { "助手连接已变化，请重新读取。" } } } catch (error: ApiFailure) {
            if (currentSession() && error.status in setOf(401, 403)) withdrawAccess(error)
            throw error
        }
    }
    suspend fun readProjectPreview(directory: ProjectDirectory, project: EcosystemProject): ProjectPreview {
        check(project in directory.projects && project.preview != null) { "项目尚未提供预览。" }
        return readFromDirectory(directory) { api.projectPreview(project) }
    }

    suspend fun readProjectActivity(directory: ProjectDirectory, project: EcosystemProject): ProjectActivity {
        check(directory.projectActivity && project in directory.projects) { "当前服务未提供此项目的对话与事项。" }
        return readFromDirectory(directory) { api.projectActivity(directory, project) }
    }

    suspend fun readResourceList(directory: ProjectDirectory, project: EcosystemProject, cursor: String? = null): ResourceListPage {
        check(directory.resourceLists && project in directory.projects && project.preview != null) { "当前服务未提供这个项目的记录列表。" }
        return readFromDirectory(directory) { api.resourceList(project, cursor) }
    }

    private suspend fun <T> readNovel(directory: ProjectDirectory, book: ResourceRef, read: suspend () -> T): T {
        fun allowed() = "novelReader" in mutable.value.capabilities && directory.nativeResources &&
            book.kind == "novel.book" && directory.projects.any { it.provides(book) }
        check(allowed()) { "当前连接未开放小说阅读。" }
        return readFromDirectory(directory, read).also { check(allowed()) { "小说阅读授权已变化。" } }
    }
    suspend fun novelContents(directory: ProjectDirectory, book: ResourceRef, version: String?, offset: Int) =
        readNovel(directory, book) { api.novelContents(book, version, offset) }
    suspend fun novelText(directory: ProjectDirectory, book: ResourceRef, version: String, chapter: String, part: Int, hash: String?) =
        readNovel(directory, book) { api.novelText(book, version, chapter, part, hash) }

    suspend fun readLifeSource(directory: ProjectDirectory): String {
        check("lifeSource" in mutable.value.capabilities && directory.nativeResources)
        return readFromDirectory(directory) { api.lifeSource() }
    }

    suspend fun readResource(directory: ProjectDirectory, ref: ResourceRef): ResourcePage {
        check(directory.nativeResources && directory.projects.any { it.provides(ref) }) { "当前服务未提供这项记录。" }
        check(ref.supportsLifeCard(mutable.value.capabilities)) { "当前连接未支持这张生活资料卡。" }
        check(ref.lifeSourceScope == null || "lifeSource" in mutable.value.capabilities) { "当前连接无法核对这张生活卡片的来源。" }
        return readFromDirectory(directory) { api.resource(ref) }.also {
            check(ref.supportsLifeCard(mutable.value.capabilities)) { "原卡片的读取权限已变化。" }
        }
    }

    private suspend fun <T> readFromDirectory(directory: ProjectDirectory, read: suspend () -> T): T {
        fun currentDirectory() = currentSession() && !mutable.value.needsLogin && mutable.value.projectDirectory == directory
        check(currentDirectory()) { "项目连接已变化，请重新打开。" }
        // Domain reads must not block chat or a concurrent permission refresh.
        val result = try {
            read()
        } catch (error: ApiFailure) {
            when (error.status) {
                401 -> mutex.withLock { if (currentDirectory()) withdrawAccess(error) }
                403 -> if (currentDirectory()) refresh(silent = true)
            }
            throw error
        }
        check(currentDirectory()) { "项目连接已变化，请重新读取。" }
        return result
    }
    suspend fun memory(id: String): MemoryDetail = guardedRead { api.memory(id) }
    suspend fun submitMemory(item: MemoryItem, action: String, text: String, sourceToForget: String? = null): Boolean {
        var queued = false
        operation {
            require(mutable.value.pending.none { it.memoryId == item.id && !it.versionConflict }) { "请先核对这条记忆的待发操作。" }
            require(action in setOf("memory.correct", "memory.quiet", "memory.forget", "memory.undo", "memory.removeSource"))
            require(action != "memory.correct" || text.trim() != item.text.trim()) { "请先修改记忆内容。" }
            require(action != "memory.correct" || text.isNotBlank() && text.length <= 2000) { "更正内容须为 1–2000 字。" }
            require(mutable.value.pending.size < 20) { "请先处理已有待发记录。" }
            val entry = requireNotNull(mutable.value.selected)
            val command = PendingCommand(UUID.randomUUID().toString(), entry, if (action == "memory.correct") text.trim() else "", System.currentTimeMillis(),
                action = action, expectedVersion = item.version, memoryId = item.id, sourceToForget = sourceToForget)
            persist(mutable.value.pending + command)
            queued = true; transmit(command)
        }
        return queued
    }
    suspend fun archiveContact(role: BotRole, archived: Boolean) = operation {
        api.saveContact(role, archived); refreshLocked()
    }
    suspend fun removePending(id: String) = operation { persist(mutable.value.pending.filterNot { it.id == id }) }
    suspend fun createRole(id: String, name: String) = operation {
        val entryId = api.createRole(id, name)
        changeEntry(entryId)
        refreshLocked()
    }
    suspend fun persona(entryId: String): PersonaSettings = guardedRead { api.personas(entryId) }
    suspend fun savePersona(settings: PersonaSettings) = operation { api.savePersona(settings); refreshLocked() }
    suspend fun memories(): List<MemoryItem> = guardedRead { api.memories() }
}
