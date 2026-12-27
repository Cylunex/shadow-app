package com.shadow.bot

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class BotRepositoryTest {
    private class Store : StateStore {
        var saved = SavedState(Session("https://example.com/", emptyList()))
        var cache: OfflineCache? = null
        override fun readCache() = cache
        override fun writeCache(cache: OfflineCache) { this.cache = cache }
        override fun clearCache() { cache = null }
        var fail = false
        override fun read() = saved
        override fun write(state: SavedState) { if (fail) throw IOException("disk unavailable"); saved = state }
    }
    private fun commitment() = Commitment("commitment-one", "losna", "持续阅读目标", "waiting", "commitment", "ongoing", 1,
        "已读完第一篇", false, "user_input", "等待下一篇材料", null, "work-one", setOf("commitment.resume", "commitment.cancel"))
    private fun commitmentPage() = CommitmentPage("losna", "one", 0, "revision-one", listOf(commitment()), false)

    @Test fun gatewayReadOnlyChatCannotQueueOrRetryAndDeniedAccessWithdrawsRemoteData() = runBlocking {
        val api = Api()
        val store = Store()
        val pending = PendingCommand("existing-id", "losna", "retry", 1)
        store.saved = SavedState(Session("https://example.com/api/", emptyList(), gateway = GatewayAccess("synthetic")),
            pending = listOf(pending), drafts = mapOf("losna" to "draft"))
        val repo = BotRepository(api, store)
        repo.refresh()
        repo.select("losna")
        assertFalse(repo.send("new message"))
        repo.retry(pending.id)
        assertTrue(api.commands.isEmpty())
        assertNotNull(store.cache)
        api.handshakeError = ApiFailure(403, "access denied")
        repo.refresh(silent = true)
        assertEquals(BotState(pending = listOf(pending), needsLogin = true, error = "access denied"), repo.state.value)
        assertNull(store.cache)
        assertEquals("draft", store.saved.drafts["losna"])
    }

    @Test fun agendaPreviewDoesNotSelectAChatAndWithdrawsOnContactEpochOrGrantChanges() = runBlocking {
        val api = Api()
        val repo = BotRepository(api, Store())
        repo.refresh()
        repo.clearAgenda("losna")
        repo.loadAgenda("losna")
        assertEquals(0, api.agendaReads)
        api.resourceGrants = setOf("agenda")
        repo.refresh()
        repo.clearAgenda("losna")
        repo.loadAgenda("losna")
        assertEquals("losna", repo.state.value.agenda.page?.entryId)
        assertNull(repo.state.value.selected)
        api.epoch++
        repo.refresh()
        assertNull(repo.state.value.agenda.page)
        repo.loadAgenda("losna")
        repo.select("doll")
        assertNull(repo.state.value.agenda.page)
        repo.clearAgenda("losna")
        repo.loadAgenda("losna")
        assertEquals(2, api.agendaReads)
        repo.clearAgenda("doll")
        repo.loadAgenda("doll")
        assertEquals("doll", repo.state.value.agenda.page?.entryId)
        api.resourceGrants = emptySet()
        repo.refresh()
        assertNull(repo.state.value.agenda.page)
    }

    @Test fun agendaDropsStaleResponsesAndClearsOldItemsAfterReadFailure() = runBlocking {
        val api = Api().apply { resourceGrants = setOf("agenda") }
        val repo = BotRepository(api, Store())
        repo.refresh()
        repo.clearAgenda("losna")
        api.beforeAgenda = { repo.clearAgenda("doll") }
        repo.loadAgenda("losna")
        assertEquals(AgendaState("doll"), repo.state.value.agenda)
        api.beforeAgenda = {}
        repo.loadAgenda("doll")
        assertNotNull(repo.state.value.agenda.page)
        api.beforeAgenda = { throw IOException("offline") }
        repo.loadAgenda("doll", silent = true)
        assertNull(repo.state.value.agenda.page)
        assertNotNull(repo.state.value.agenda.error)
        api.beforeAgenda = { throw ApiFailure(401, "expired") }
        repo.loadAgenda("doll")
        assertTrue(repo.state.value.needsLogin)
        assertEquals(AgendaState(), repo.state.value.agenda)
    }

    @Test fun commitmentSnapshotsPreserveUnchangedAndWithdrawOnAuthorityChanges() = runBlocking {
        val api = Api(); val repo = BotRepository(api, Store()); repo.refresh(); repo.select("losna"); repo.beginCommitments()
        val page = commitmentPage(); api.commitmentPages.add(page); repo.loadCommitments()
        api.commitmentPages.add(page.copy(items = emptyList(), unchanged = true)); repo.loadCommitments(silent = true)
        assertSame(page, repo.state.value.commitments.page); assertEquals(listOf(null, page.revision), api.commitmentRequests)
        api.epoch++; repo.refresh(); assertNull(repo.state.value.commitments.page)
        api.commitmentPages.add(page.copy(epoch = api.epoch)); repo.loadCommitments()
        api.generation = "two"; repo.refresh(); assertNull(repo.state.value.commitments.page)
        api.commitmentPages.add(page.copy(epoch = api.epoch, generation = "two")); repo.loadCommitments()
        api.commitmentsEnabled = false; repo.refresh(); assertNull(repo.state.value.commitments.page)
    }
    @Test fun commitmentLateReadsAndFailuresCannotRestoreOldControls() = runBlocking {
        val api = Api(); val store = Store(); val repo = BotRepository(api, store); repo.refresh(); repo.select("losna"); repo.beginCommitments()
        api.commitmentPages.add(commitmentPage()); api.beforeCommitments = { repo.clearCommitments(close = true) }; repo.loadCommitments()
        assertNull(repo.state.value.commitments.page)
        api.beforeCommitments = {}; repo.beginCommitments(); api.commitmentPages.add(commitmentPage()); repo.loadCommitments()
        api.commitmentError = IOException("offline"); repo.loadCommitments(silent = true); assertNull(repo.state.value.commitments.page)
        assertNotNull(repo.state.value.commitments.error)
        api.commitmentError = ApiFailure(401, "expired"); repo.loadCommitments(); assertTrue(repo.state.value.needsLogin)
        assertNull(repo.state.value.commitments.page)
    }
    @Test fun commitmentQueuePersistsBeforeSendAndRetriesSameTargetVersionAfterLostReceipt() = runBlocking {
        val api = Api(); val store = Store(); val repo = BotRepository(api, store); repo.refresh(); repo.select("losna"); repo.beginCommitments()
        api.commitmentPages.add(commitmentPage()); repo.loadCommitments()
        store.saved = store.saved.copy(commitmentDrafts = mapOf("commitment-one" to "完整当前目标"), drafts = mapOf("losna" to "聊天未完"))
        api.loseResponse = true
        assertTrue(repo.submitCommitment(commitment(), "commitment.resume", "完整当前目标"))
        val pending = repo.state.value.pending.single(); assertEquals("commitment-one", pending.commitmentId); assertEquals(1L, pending.expectedVersion)
        assertTrue(store.saved.commitmentDrafts.isEmpty()); assertEquals("聊天未完", store.saved.drafts["losna"])
        assertEquals(store.saved, StateCodec.decode(StateCodec.encode(store.saved)))
        val restarted = BotRepository(api, store); restarted.retry(pending.id)
        assertTrue(restarted.state.value.pending.isEmpty()); assertEquals(pending, api.commands.values.single())
    }
    @Test fun commitmentConflictOrDiskFailureNeverChangesIntentOrDropsUnqueuedDraft() = runBlocking {
        val api = Api(); val store = Store(); val repo = BotRepository(api, store); repo.refresh(); repo.select("losna"); repo.beginCommitments()
        val page = commitmentPage(); api.commitmentPages.add(page); repo.loadCommitments()
        store.saved = store.saved.copy(commitmentDrafts = mapOf("commitment-one" to "完整目标")); store.fail = true
        assertFalse(repo.submitCommitment(commitment(), "commitment.resume", "完整目标")); assertTrue(api.commands.isEmpty())
        assertEquals("完整目标", store.saved.commitmentDrafts["commitment-one"])
        store.fail = false; api.detail = api.detail.copy(work = api.detail.work.copy(version = 2))
        assertTrue(repo.submitCommitment(commitment(), "commitment.resume", "完整目标"))
        val pending = repo.state.value.pending.single(); assertEquals(1L, pending.expectedVersion)
        repo.retry(pending.id); assertEquals(pending, repo.state.value.pending.single()); assertTrue(api.commands.isEmpty())
    }
    @Test fun commitmentReadsRejectWrongEntryAndLateConnectionAndSelectionChanges() = runBlocking {
        val api = Api(); val store = Store(); val repo = BotRepository(api, store); repo.refresh(); repo.select("losna"); repo.beginCommitments()
        api.commitmentPages.add(commitmentPage().copy(items = listOf(commitment().copy(entryId = "doll"))))
        repo.loadCommitments(); assertNull(repo.state.value.commitments.page); assertNotNull(repo.state.value.commitments.error)
        api.commitmentPages.add(commitmentPage()); repo.loadCommitments(); repo.select("doll")
        assertNull(repo.state.value.commitments.page); assertFalse(repo.state.value.commitments.active)
        repo.select("losna"); repo.beginCommitments(); api.commitmentPages.add(commitmentPage())
        api.beforeCommitments = { store.saved = store.saved.copy(session = store.saved.session!!.copy(id = "replacement")) }
        repo.loadCommitments(); assertNull(repo.state.value.commitments.page)
    }
    @Test fun commitmentStateCodecReadsOldFilesAndRejectsMixedTargets() {
        val saved = SavedState(commitmentDrafts = mapOf("c" to ""), pending = listOf(PendingCommand("command-one", "losna", "", 1,
            action = "commitment.pause", commitmentId = "c", expectedVersion = 9)))
        assertEquals(saved, StateCodec.decode(StateCodec.encode(saved)))
        assertTrue(StateCodec.decode("""{"version":5,"pending":[],"drafts":{}}""").commitmentDrafts.isEmpty())
        assertThrows(IllegalArgumentException::class.java) { PendingCommand("command-one", "losna", "", 1,
            action = "commitment.pause", commitmentId = "c", workId = "w", expectedVersion = 9) }
    }
    @Test fun commitmentBrowseCombinesPagesAndConditionalReadsWithoutLosingSearch() = runBlocking {
        val api = Api(); api.commitmentBrowse = true
        val repo = BotRepository(api, Store()); repo.refresh(); repo.select("losna"); repo.beginCommitments("阅读", "ongoing")
        val page = commitmentPage().copy(query = "阅读", status = "ongoing", next = "page-two", total = 2, hasMore = true)
        api.commitmentPages.add(page); repo.loadCommitments()
        api.commitmentPages.add(page.copy(items = listOf(commitment().copy(id = "second")), next = null, hasMore = false)); repo.loadCommitments(more = true)
        assertEquals(2, repo.state.value.commitments.page!!.items.size)
        api.commitmentPages.add(page.copy(items = emptyList(), unchanged = true)); repo.loadCommitments(silent = true)
        assertEquals(2, repo.state.value.commitments.page!!.items.size)
        assertEquals(listOf(null to null, "page-two" to null, null to page.revision), api.commitmentPageRequests)
        assertEquals("阅读", repo.state.value.commitments.query)
        repo.select("doll"); assertEquals("", repo.state.value.commitments.query)
    }
    @Test fun commitmentBrowseRejectsMixedRevisionsAndClearsFailedOrLatePages() = runBlocking {
        val api = Api(); api.commitmentBrowse = true
        val repo = BotRepository(api, Store()); repo.refresh(); repo.select("losna"); repo.beginCommitments("", "")
        val page = commitmentPage().copy(next = "next", total = 2)
        api.commitmentPages.add(page); repo.loadCommitments()
        api.commitmentPages.add(page.copy(revision = "new")); repo.loadCommitments(more = true)
        assertNull(repo.state.value.commitments.page)
        api.commitmentPages.add(page); api.beforeCommitments = { repo.beginCommitments("new query", "ended") }; repo.loadCommitments()
        assertNull(repo.state.value.commitments.page); assertEquals("new query", repo.state.value.commitments.query)
        api.beforeCommitments = {}; repo.beginCommitments("", ""); api.commitmentPages.add(page); repo.loadCommitments()
        api.commitmentError = IOException("offline"); repo.loadCommitments(more = true); assertNull(repo.state.value.commitments.page)
    }
    private fun browserSession() = BrowserSession("page-one", "work-one", "losna", 1, "合成浏览任务")
    private fun browserView() = BrowserView("page-one", "work-one", "losna", "one", 0, 2, "handoff", "合成页面", "页面内容", "synthetic-image",
        listOf(BrowserControl("e0", "验证码", "input", "password", true, false)))
    private suspend fun prepareBrowser(api: Api, store: Store = Store()): BotRepository {
        val repo = BotRepository(api, store); repo.refresh(); repo.select("losna"); repo.beginBrowser(); repo.loadBrowser(); repo.inspectBrowser(browserSession()); return repo
    }
    @Test fun browserRetainsSameViewButWithdrawsChangedVersionAndSource() = runBlocking {
        val api = Api(); val repo = prepareBrowser(api)
        assertEquals(browserView(), repo.state.value.browser.view)
        api.browserRows = listOf(browserSession().copy(version = 2)); repo.loadBrowser(silent = true)
        assertEquals(browserView(), repo.state.value.browser.view)
        api.browserRows = listOf(browserSession().copy(version = 3)); repo.loadBrowser(silent = true)
        assertNull(repo.state.value.browser.view)
        api.browserRows = emptyList(); repo.loadBrowser(); assertTrue(repo.state.value.browser.sessions.isEmpty())
    }
    @Test fun browserMutationNeverEntersDiskOrRetryQueueAndCannotDoubleDispatch() = runBlocking {
        val api = Api(); val store = Store(); val repo = prepareBrowser(api, store)
        api.browserResult = browserView().copy(state = "unknown", version = null)
        repo.actBrowser(browserView(), "fill", "e0", "synthetic-sensitive-code")
        assertNull(repo.state.value.browser.view); assertTrue(repo.state.value.browser.notice!!.contains("未知"))
        repo.actBrowser(browserView(), "fill", "e0", "synthetic-sensitive-code")
        assertEquals(1, api.browserCommands.size); assertEquals("fill", api.browserCommands.single().first)
        assertTrue(repo.state.value.pending.isEmpty())
        val disk = StateCodec.encode(store.saved) + store.cache.toString()
        assertFalse(disk.contains("synthetic-sensitive-code")); assertFalse(disk.contains("synthetic-image"))
    }
    @Test fun browserLostReceiptRequiresInspectionAndResumeDoesNotSendWorkCommand() = runBlocking {
        val api = Api(); val repo = prepareBrowser(api)
        api.browserError = IOException("response lost"); repo.actBrowser(browserView(), "click", "e0")
        assertTrue(repo.state.value.browser.error!!.contains("未能确认")); assertNull(repo.state.value.browser.view)
        repo.actBrowser(browserView(), "click", "e0"); assertEquals(1, api.browserCommands.size)
        api.browserError = null; api.browserRows = listOf(browserSession()); repo.loadBrowser(); repo.inspectBrowser(browserSession())
        api.browserResult = browserView().copy(state = "active", version = 3); repo.actBrowser(browserView(), "resume")
        assertTrue(repo.state.value.browser.notice!!.contains("原事项")); assertTrue(api.commands.isEmpty())
    }
    @Test fun closingHandoffDispatchesOnceAndKeepsTheWorkLink() = runBlocking {
        val api = Api()
        val repo = prepareBrowser(api)
        api.browserResult = browserView().copy(state = "closed", version = 3)
        repo.actBrowser(browserView(), "close")
        repo.actBrowser(browserView(), "close")
        assertEquals("close", api.browserCommands.single().first)
        assertEquals("浏览器页面已关闭。", repo.state.value.browser.notice)
        assertEquals("work-one", repo.state.value.browser.followupWorkId)
        assertNull(repo.state.value.browser.view)
        assertTrue(api.commands.isEmpty())
    }
    @Test fun browserRejectsLateReadsFailuresAndCrossEntryPayloads() = runBlocking {
        val api = Api(); val repo = prepareBrowser(api)
        api.beforeBrowser = { repo.clearBrowser(close = true) }; repo.inspectBrowser(repo.state.value.browser.sessions.single())
        assertFalse(repo.state.value.browser.active); assertNull(repo.state.value.browser.view)
        api.beforeBrowser = {}; repo.beginBrowser(); api.browserRows = listOf(browserSession().copy(entryId = "doll")); repo.loadBrowser()
        assertTrue(repo.state.value.browser.sessions.isEmpty())
        api.browserRows = listOf(browserSession()); repo.loadBrowser(); repo.inspectBrowser(browserSession())
        api.browserReadError = IOException("offline"); repo.loadBrowser(silent = true); assertNull(repo.state.value.browser.view)
        api.browserReadError = ApiFailure(401, "expired"); repo.loadBrowser(); assertTrue(repo.state.value.needsLogin)
    }
    @Test fun browserAuthorityConnectionAndLifecycleChangesRemoveWebsiteContent() = runBlocking {
        for (change in listOf("epoch", "host", "capability", "entry", "background", "connection")) {
            val api = Api(); val store = Store(); val repo = prepareBrowser(api, store)
            when (change) {
                "epoch" -> { api.epoch++; repo.refresh() }
                "host" -> { api.generation = "two"; repo.refresh() }
                "capability" -> { api.browserEnabled = false; repo.refresh() }
                "entry" -> repo.select("doll")
                "background" -> repo.clearBrowser(close = true)
                "connection" -> { repo.clearBrowser(close = true); store.saved = store.saved.copy(session = store.saved.session!!.copy(id = "new")); repo.inspectBrowser(browserSession()) }
            }
            assertNull(change, repo.state.value.browser.view)
        }
    }
    private class Api : ProductApi {
        var browserEnabled = true
        var browserRows = listOf(BrowserSession("page-one", "work-one", "losna", 1, "合成浏览任务"))
        var browserResult: BrowserView? = null
        var browserError: Exception? = null
        var browserReadError: Exception? = null
        var beforeBrowser: suspend () -> Unit = {}
        val browserCommands = mutableListOf<Pair<String, String?>>()
        override suspend fun browserSessions(entryId: String): BrowserSessions {
            browserReadError?.let { throw it }; return BrowserSessions(entryId, generation, epoch, browserRows)
        }
        override suspend fun browser(entryId: String, generation: String, sessionId: String, version: Long, action: String,
            commandId: String?, ref: String?, text: String?): BrowserView {
            if (action != "inspect") browserCommands.add(action to commandId)
            beforeBrowser(); browserError?.let { throw it }
            return browserResult ?: BrowserView("page-one", "work-one", "losna", "one", 0, 2, "handoff", "合成页面", "页面内容", "synthetic-image",
                listOf(BrowserControl("e0", "验证码", "input", "password", true, false)))
        }
        var generation = "one"
        var resourceGrants = emptySet<String>()
        var memoryBrowse = true
        var commitmentBrowse = false
        val commitmentPageRequests = mutableListOf<Pair<String?, String?>>()
        override suspend fun commitmentPage(entryId: String, query: String, status: String, before: String?, ifRevision: String?, limit: Int): CommitmentPage {
            commitmentPageRequests.add(before to ifRevision); beforeCommitments(); commitmentError?.let { throw it }; return commitmentPages.removeFirst()
        }
        var commitmentsEnabled = true
        val commitmentPages = java.util.ArrayDeque<CommitmentPage>()
        val commitmentRequests = mutableListOf<String?>()
        var commitmentError: Exception? = null
        var beforeCommitments: suspend () -> Unit = {}
        override suspend fun commitments(entryId: String, ifRevision: String?): CommitmentPage {
            commitmentRequests.add(ifRevision); beforeCommitments(); commitmentError?.let { throw it }; return commitmentPages.removeFirst()
        }
        var agendaReads = 0
        var beforeAgenda: () -> Unit = {}
        override suspend fun agenda(entryId: String): AgendaPage {
            agendaReads++
            beforeAgenda()
            return AgendaPage(entryId, AgendaPage.day(System.currentTimeMillis()), emptyList(), false)
        }
        var growthEnabled = true
        var growthSnapshots = true
        var personaId = ""
        val growthPages = java.util.ArrayDeque<GrowthPage>()
        val growthRequests = mutableListOf<String?>()
        var growthError: Exception? = null
        var beforeGrowth: suspend () -> Unit = {}
        override suspend fun growth(entryId: String, ifRevision: String?): GrowthPage {
            growthRequests.add(ifRevision); beforeGrowth(); growthError?.let { throw it }; return growthPages.removeFirst()
        }
        var workBrowse = true
        val workPages = java.util.ArrayDeque<WorkPage>()
        var workError: Exception? = null
        var beforeWorks: suspend () -> Unit = {}
        val workRequests = mutableListOf<Pair<String?, String?>>()
        override suspend fun workPage(entryId: String, query: String, status: String, before: String?, ifRevision: String?, limit: Int): WorkPage {
            workRequests.add(before to ifRevision); beforeWorks(); workError?.let { throw it }; return workPages.removeFirst()
        }
        val memoryPages = java.util.ArrayDeque<MemoryPage>()
        var memoryError: Exception? = null
        var beforeMemories: suspend () -> Unit = {}
        val memoryRequests = mutableListOf<Pair<String?, String?>>()
        var memoryDetail = MemoryDetail(MemoryItem("a", "Tea", "preference", 1), emptyList())
        override suspend fun memory(id: String): MemoryDetail { beforeMemories(); memoryError?.let { throw it }; return memoryDetail }
        override suspend fun memoryPage(query: String, kind: String, before: String?, ifRevision: String?, limit: Int): MemoryPage {
            memoryRequests.add(before to ifRevision); beforeMemories(); memoryError?.let { throw it }; return memoryPages.removeFirst()
        }
        var handshakeError: Exception? = null
        var cursor = 0L
        var epoch = 0L
        var historyCursor: String? = null
        val pages = java.util.ArrayDeque<MessagePage>()
        var historyError: Exception? = null
        val contexts = java.util.ArrayDeque<MessageContextPage>()
        var contextError: Exception? = null
        var beforeContext: suspend () -> Unit = {}
        val contextPositions = mutableListOf<Pair<String?, String?>>()
        override suspend fun messageContext(entryId: String, anchor: MessageRef, epoch: Long, before: String?, after: String?, limit: Int): MessageContextPage {
            contextPositions.add(before to after); beforeContext()
            contextError?.let { throw it }
            return contexts.removeFirst()
        }
        override suspend fun history(entryId: String, before: String?, query: String): MessagePage { historyError?.let { throw it }; return pages.removeFirst() }
        var rows = mutableListOf<Message>()
        val commands = mutableMapOf<String, PendingCommand>()
        var loseResponse = false
        var restartOnSend = false
        var sendError: ApiFailure? = null
        var loginExpired = false
        var reset = false
        var reads = 0
        var detail = WorkDetail(Work("work-one", "losna", "goal", "waiting", "result", "next", 1), emptyList(), emptyList(), emptyList(), setOf("work.resume", "work.cancel"), false, false)
        var failWork = false
        var inboxError: Exception? = null
        var artifactError: Exception? = null
        var beforeInbox: () -> Unit = {}
        var beforeArtifact: () -> Unit = {}
        override suspend fun inbox(): Inbox {
            beforeInbox(); inboxError?.let { throw it }
            return Inbox(generation, listOf(InboxItem("losna", "last exchange", 12, 2)))
        }
        override suspend fun work(id: String, entryId: String): WorkDetail {
            if (failWork) throw ApiFailure(404, "withdrawn")
            return detail
        }
        override suspend fun artifact(id: String, entryId: String): ArtifactText {
            beforeArtifact(); artifactError?.let { throw it }
            return ArtifactText(id, detail.work.id, "report.txt", "report", false)
        }
        override suspend fun createRole(id: String, name: String) = id
        override suspend fun handshake(): Handshake {
            handshakeError?.let { throw it }
            if (loginExpired) throw ApiFailure(401, "expired")
            return Handshake(generation, listOf(BotRole("losna", "main:owner:losna", "Losna", personaId = personaId), BotRole("doll", "main:owner:doll", "Doll")), resourceGrants + setOf("inbox", "workDetails", "artifactText", "attachments", "messageContext", "memories", "memoryActions") + (if (browserEnabled) setOf("browserHandoff") else emptySet()) + (if (commitmentBrowse) setOf("commitmentBrowse") else emptySet()) + (if (commitmentsEnabled) setOf("commitments", "commitmentDetails") else emptySet()) + (if (memoryBrowse) setOf("memoryBrowse") else emptySet()) + (if (workBrowse) setOf("workBrowse") else emptySet()) + (if (growthEnabled) setOf("growth") else emptySet()) + (if (growthSnapshots) setOf("growthSnapshots") else emptySet()), epoch)
        }
        var beforeSnapshot: () -> Unit = {}
        override suspend fun snapshot(entryId: String): Snapshot {
            beforeSnapshot(); reads++
            return Snapshot(generation, "main:owner:$entryId", if (entryId == "losna") rows.toList() else emptyList(), emptyList(), cursor, historyCursor, epoch)
        }
        override suspend fun events(after: Long) = Events(generation, cursor, after < cursor, reset, false)
        override suspend fun send(message: PendingCommand, generation: String): String {
            if (restartOnSend) { this.generation = "two"; throw ApiFailure(409, "restart") }
            sendError?.let { throw it }
            check(this.generation == generation)
            if (!commands.containsKey(message.id)) {
                if (message.action != "message" && message.expectedVersion != detail.work.version) throw ApiFailure(409, "stale version")
                if (message.action == "work.cancel") detail = detail.copy(work = detail.work.copy(state = "cancelled", version = detail.work.version + 1), allowedActions = emptySet())
                commands[message.id] = message
                rows.add(Message(message.id, "user", message.text, 1, attachments = message.attachments,
                    resourceRef = message.resource?.ref, resourceTitle = message.resource?.title.orEmpty())); cursor++
            } else check(commands[message.id] == message)
            if (loseResponse) { loseResponse = false; throw IOException("response lost after accept") }
            return message.id
        }
        override suspend fun personas(entryId: String): PersonaSettings = error("unused")
        override suspend fun savePersona(settings: PersonaSettings) = settings
        override suspend fun memories() = emptyList<MemoryItem>()
    }
    @Test fun aCardOnlyDraftSurvivesRestartAndLostReceiptWithoutCrossingContactsOrCapabilities() = runBlocking<Unit> {
        val api = Api()
        val store = Store()
        val card = ResourceDraft(ResourceRef.weightTrend.copy(lifeSourceScope = "b".repeat(64)), "近 30 天体重")
        val other = ResourceDraft(ResourceRef("novel.book", "book_123"), "尚未发出的书")
        store.saved = store.saved.copy(resourceDrafts = mapOf("losna" to card, "doll" to other))
        store.saved = StateCodec.decode(StateCodec.encode(store.saved))
        assertThrows(IllegalArgumentException::class.java) {
            store.saved.withConnection(Session("https://other.example.com/", emptyList()))
        }
        val repo = BotRepository(api, store)
        repo.refresh(); repo.select("losna")
        assertFalse(repo.send("", resource = card))
        assertEquals(card, store.saved.resourceDrafts["losna"])
        api.resourceGrants = setOf("nativeResources", "lifeSource")
        api.loseResponse = true
        repo.refresh()
        assertTrue(repo.send("", resource = card) {
            assertEquals(card, store.saved.pending.single().resource)
            assertNull(store.saved.resourceDrafts["losna"])
            assertTrue(api.commands.isEmpty())
        })
        store.saved = StateCodec.decode(StateCodec.encode(store.saved))
        val original = store.saved.pending.single()
        assertEquals(card, original.resource)
        assertEquals(mapOf("doll" to other), store.saved.resourceDrafts)
        val restored = BotRepository(api, store)
        api.resourceGrants = setOf("nativeResources")
        restored.refresh(); restored.select("losna"); restored.retry(original.id)
        assertEquals(original, store.saved.pending.single())
        api.resourceGrants = setOf("nativeResources", "lifeSource")
        api.sendError = ApiFailure(403, "card access withdrawn")
        restored.refresh(); restored.retry(original.id)
        assertFalse(restored.state.value.needsLogin)
        assertEquals("losna", restored.state.value.selected)
        assertEquals(original, store.saved.pending.single())
        api.sendError = null
        restored.refresh(); restored.retry(original.id)
        assertTrue(store.saved.pending.isEmpty())
        assertEquals(listOf(original.id), api.commands.keys.toList())
        val cache = requireNotNull(store.cache)
        assertEquals(card.ref, OfflineCacheCodec.decode(OfflineCacheCodec.encode(cache)).messages.single().resourceRef)
    }
    @Test fun lostReceiptSurvivesRestartAndRetriesOriginalCommandAcrossGeneration() = runBlocking<Unit> {
        val api = Api(); val store = Store(); val repo = BotRepository(api, store)
        repo.refresh(); repo.select("losna"); api.loseResponse = true; repo.send("hello")
        val original = store.saved.pending.single()
        assertEquals(1, api.commands.size)
        api.generation = "two"
        val restored = BotRepository(api, store)
        restored.refresh(); restored.select("losna")
        assertEquals(original, restored.state.value.pending.single())
        restored.retry(original.id)
        assertEquals(1, api.commands.size)
        assertTrue(store.saved.pending.isEmpty())
        assertEquals(1, restored.state.value.messages.size)
    }
    @Test fun forgettingAndCursorResetReplaceRatherThanMergeOldMessages() = runBlocking<Unit> {
        val api = Api(); val repo = BotRepository(api, Store())
        repo.refresh(); repo.select("losna"); repo.send("forget this")
        assertEquals(1, repo.state.value.messages.size)
        api.rows.clear(); api.reset = true
        repo.poll(); assertTrue(repo.state.value.messages.isEmpty())
        api.generation = "restarted"; api.reset = false; repo.poll()
        assertNull(repo.state.value.error)
    }
    @Test fun switchingContactsCannotLeakAnotherConversationOrItsCursor() = runBlocking<Unit> {
        val api = Api(); val repo = BotRepository(api, Store())
        repo.refresh(); repo.select("losna"); repo.send("only here")
        repo.select("doll"); assertTrue(repo.state.value.messages.isEmpty())
        repo.select("losna"); assertEquals("only here", repo.state.value.messages.single().text)
    }
    @Test fun persistenceFailurePreventsNetworkWriteAndAuthenticationFailurePreservesPending() = runBlocking<Unit> {
        val api = Api(); val store = Store(); val repo = BotRepository(api, store)
        repo.refresh(); repo.select("losna"); store.fail = true; assertFalse(repo.send("never send"))
        assertTrue(api.commands.isEmpty())
        store.fail = false; api.loginExpired = true; assertTrue(repo.send("keep for reconnect"))
        assertEquals(1, store.saved.pending.size); assertTrue(repo.state.value.needsLogin)
        assertTrue(api.commands.isEmpty())
    }
    @Test fun encryptedStorePayloadRoundTripsUnicodeAndStableIdentifiers() {
        val saved = SavedState(Session("https://example.com/dsh/", listOf("dsh-auth-test=opaque; path=/")), listOf(PendingCommand("fixed-id", "doll", "你好\n新的意图", 123)))
        assertEquals(saved, StateCodec.decode(StateCodec.encode(saved)))
    }
    @Test fun workReceiptLossRetainsOriginalVersionAndRecoversAfterProcessRestart() = runBlocking<Unit> {
        val api = Api(); val store = Store(); val repo = BotRepository(api, store)
        repo.refresh(); repo.select("losna"); repo.openWork("work-one")
        api.loseResponse = true
        assertTrue(repo.submitWork("work.cancel", ""))
        val command = store.saved.pending.single()
        assertEquals(1L, command.expectedVersion)
        assertEquals("work.cancel", command.action)
        assertEquals("cancelled", api.detail.work.state)
        val restored = BotRepository(api, store)
        restored.refresh(); restored.select("losna"); restored.openWork("work-one"); restored.retry(command.id)
        assertTrue(store.saved.pending.isEmpty()); assertEquals(1, api.commands.size)
    }
    @Test fun staleCommitmentAndMemoryPreserveTextAndAllowNewCommands() = runBlocking<Unit> {
        val api = Api(); val store = Store(); val repo = BotRepository(api, store)
        repo.refresh(); repo.select("losna"); repo.beginCommitments()
        api.commitmentPages.add(commitmentPage()); repo.loadCommitments()
        api.sendError = ApiFailure(409, "stale")
        assertTrue(repo.submitCommitment(commitment(), "commitment.resume", "目标"))
        assertTrue(repo.submitMemory(api.memoryDetail.item, "memory.correct", "Coffee"))
        assertEquals(listOf("目标", "Coffee"), store.saved.pending.filter { it.versionConflict }.map { it.text })
        api.sendError = null
        repo.beginCommitments(); api.commitmentPages.add(commitmentPage()); repo.loadCommitments()
        assertTrue(repo.submitCommitment(commitment(), "commitment.resume", "新目标"))
        assertTrue(repo.submitMemory(api.memoryDetail.item, "memory.correct", "Water"))
        assertEquals(2, api.commands.size)
    }
    @Test fun restartIsNotAStaleMemoryVersion() = runBlocking<Unit> {
        val api = Api(); val store = Store(); val repo = BotRepository(api, store)
        repo.refresh(); repo.select("losna")
        api.restartOnSend = true
        assertTrue(repo.submitMemory(api.memoryDetail.item, "memory.correct", "Coffee"))
        assertFalse(store.saved.pending.single().versionConflict)
    }
    @Test fun staleWorkControlsNeverUpgradeVersionOrSilentlyReplayIntent() = runBlocking<Unit> {
        val api = Api(); val store = Store(); val repo = BotRepository(api, store)
        repo.refresh(); repo.select("losna"); repo.openWork("work-one")
        api.detail = api.detail.copy(work = api.detail.work.copy(version = 9))
        repo.submitWork("work.resume", "new requirement")
        assertTrue(api.commands.isEmpty()); assertEquals(1L, store.saved.pending.single().expectedVersion)
        assertTrue(store.saved.pending.single().versionConflict)
        assertEquals(9L, repo.state.value.workDetail?.work?.version)
        repo.poll(); assertNotNull(repo.state.value.error)
        repo.retry(store.saved.pending.single().id)
        assertTrue(api.commands.isEmpty()); assertEquals(1L, store.saved.pending.single().expectedVersion)
    }
    @Test fun retryAfterClosingDetailStillDetectsVersionConflict() = runBlocking<Unit> {
        val api = Api(); val store = Store(); val repo = BotRepository(api, store)
        repo.refresh(); repo.select("losna"); repo.openWork("work-one")
        api.sendError = ApiFailure(503, "offline")
        repo.submitWork("work.resume", "keep this draft")
        repo.closeWork()
        api.sendError = null
        api.detail = api.detail.copy(work = api.detail.work.copy(version = 9))
        repo.retry(store.saved.pending.single().id)
        assertNull(repo.state.value.workDetail)
        assertTrue(store.saved.pending.single().versionConflict)
        assertEquals("keep this draft", store.saved.pending.single().text)
        assertTrue(api.commands.isEmpty())
    }
    @Test fun withdrawnWorkClearsPreviouslyVisibleDetailsAndPreview() = runBlocking<Unit> {
        val api = Api(); val repo = BotRepository(api, Store())
        api.detail = api.detail.copy(artifacts = listOf(Artifact("artifact", "report.txt", 6, "text/plain", true)))
        repo.refresh(); repo.select("losna"); repo.openWork("work-one"); repo.previewArtifact("artifact")
        assertEquals("report", repo.state.value.artifactText?.text)
        api.failWork = true; api.cursor++
        repo.poll(); assertNull(repo.state.value.workDetail); assertNull(repo.state.value.artifactText)
    }
    @Test fun droppingArtifactGrantsWithdrawsTextAndExportEvenWhenTheNextSnapshotFails() = runBlocking<Unit> {
        val delegate = Api()
        var withdrawn = false
        val api = object : ProductApi by delegate {
            override suspend fun handshake(): Handshake {
                val hello = delegate.handshake()
                return hello.copy(capabilities = if (withdrawn) hello.capabilities - "artifactText"
                    else hello.capabilities + "artifactDownload")
            }
        }
        val repo = BotRepository(api, Store(), initialEntry = "losna")
        val artifact = Artifact("artifact", "report.txt", 6, "text/plain", true, "a".repeat(64), true)
        delegate.detail = delegate.detail.copy(artifacts = listOf(artifact))
        repo.refresh()
        repo.openWork("work-one", artifact.id)
        assertNotNull(repo.state.value.artifactText)
        assertTrue("artifactDownload" in repo.state.value.capabilities)
        withdrawn = true
        delegate.beforeSnapshot = { throw IOException("offline") }
        repo.refresh()
        assertNull(repo.state.value.artifactText)
        assertFalse("artifactDownload" in repo.state.value.capabilities)
        assertFalse("artifactText" in repo.state.value.capabilities)
        assertEquals(delegate.detail, repo.state.value.workDetail)
    }

    @Test fun removingAPreviewFromAnAvailableWorkWithdrawsOnlyThePreview() = runBlocking<Unit> {
        val api = Api()
        val repo = BotRepository(api, Store(), initialEntry = "losna")
        val artifact = Artifact("artifact", "report.txt", 6, "text/plain", true)
        api.detail = api.detail.copy(artifacts = listOf(artifact))
        repo.refresh()
        repo.openWork("work-one", artifact.id)
        assertEquals("report", repo.state.value.artifactText?.text)
        api.detail = api.detail.copy(artifacts = listOf(artifact.copy(textPreview = false)))
        repo.refresh()
        assertNull(repo.state.value.artifactText)
        assertEquals(api.detail, repo.state.value.workDetail)
        api.detail = api.detail.copy(artifacts = emptyList())
        repo.refresh()
        assertNull(repo.state.value.error)
        assertEquals(api.detail, repo.state.value.workDetail)
    }

    @Test fun replacedArtifactCannotKeepTheOldTextAfterATemporaryReadFailure() = runBlocking<Unit> {
        val api = Api()
        val repo = BotRepository(api, Store(), initialEntry = "losna")
        val artifact = Artifact("artifact", "report.txt", 6, "text/plain", true, "a".repeat(64))
        api.detail = api.detail.copy(artifacts = listOf(artifact))
        repo.refresh()
        repo.openWork("work-one", artifact.id)
        api.artifactError = IOException("interrupted")
        repo.refresh()
        assertEquals("report", repo.state.value.artifactText?.text)
        api.detail = api.detail.copy(artifacts = listOf(artifact.copy(sha256 = "b".repeat(64))))
        repo.refresh()
        assertNull(repo.state.value.artifactText)
        assertEquals(api.detail, repo.state.value.workDetail)
        api.artifactError = null
        repo.refresh()
        assertEquals("report", repo.state.value.artifactText?.text)
    }

    @Test fun cancelledOrUnwritableSharesNeverCommitASelection() = runBlocking<Unit> {
        val api = Api()
        val repo = BotRepository(api, Store(), initialEntry = "losna")
        repo.refresh()
        val release = CompletableDeferred<Unit>()
        api.beforeContext = { release.await() }
        api.contexts.add(context("anchor"))
        val start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED
        val reading = async(start = start) { repo.openMessageContext(MessageRef("anchor", "user")) }
        var requested = true
        var writes = 0
        val selecting = async(start = start) {
            repo.select("doll", stillRequested = { requested }, beforeSelect = { writes++; true }) { fail("cancelled") }
        }
        requested = false
        release.complete(Unit)
        reading.await()
        selecting.await()
        assertEquals(0, writes)
        repo.select("doll", beforeSelect = { writes++; false }) { fail("failed write") }
        assertEquals(1, writes)
        assertEquals("losna", repo.state.value.selected)
        repo.select("doll", beforeSelect = { writes++; true }) { assertEquals("doll", repo.state.value.selected) }
        assertEquals(2, writes)
    }

    @Test fun queueingBehindAContactSwitchDoesNotConsumeChatOrWorkDrafts() = runBlocking<Unit> {
        val api = Api()
        val store = Store()
        val repo = BotRepository(api, store, initialEntry = "losna")
        store.saved = store.saved.copy(drafts = mapOf("losna" to "chat"), workDrafts = mapOf("work-one" to "resume"))
        repo.refresh()
        repo.openWork("work-one")
        val release = CompletableDeferred<Unit>()
        api.beforeContext = { release.await() }
        api.contexts.add(context("anchor"))
        val start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED
        val reading = async(start = start) { repo.openMessageContext(MessageRef("anchor", "user")) }
        val switch = async(start = start) { repo.select("doll") }
        val send = async(start = start) { repo.send("chat") }
        val resume = async(start = start) { repo.submitWork("work.resume", "resume") }
        release.complete(Unit)
        reading.await()
        switch.await()
        assertFalse(send.await())
        assertFalse(resume.await())
        assertTrue(api.commands.isEmpty())
        assertTrue(store.saved.pending.isEmpty())
        assertEquals("chat", store.saved.drafts["losna"])
        assertEquals("resume", store.saved.workDrafts["work-one"])
    }

    @Test fun workVersionChangedDuringDraftFlushRequiresAnotherExplicitAction() = runBlocking<Unit> {
        val api = Api()
        val store = Store()
        val repo = BotRepository(api, store, initialEntry = "losna")
        repo.refresh()
        repo.openWork("work-one")
        val displayed = api.detail.work
        api.detail = api.detail.copy(work = displayed.copy(version = displayed.version + 1))
        repo.refresh()
        assertFalse(repo.submitWork("work.cancel", "", displayed))
        assertTrue(store.saved.pending.isEmpty())
        assertTrue(api.commands.isEmpty())
        assertTrue(repo.submitWork("work.cancel", "", api.detail.work))
        assertEquals(displayed.version + 1, api.commands.values.single().expectedVersion)
    }

    @Test fun lostWorkReceiptCannotCreateASecondPendingCommandForTheSameWork() = runBlocking<Unit> {
        val api = Api()
        val store = Store()
        val repo = BotRepository(api, store, initialEntry = "losna")
        repo.refresh()
        repo.openWork("work-one")
        api.loseResponse = true
        assertTrue(repo.submitWork("work.resume", "first"))
        val pending = store.saved.pending.single()
        assertFalse(repo.submitWork("work.resume", "second"))
        assertEquals(listOf(pending), store.saved.pending)
        repo.retry(pending.id)
        assertEquals(1, api.commands.size)
        assertTrue(store.saved.pending.isEmpty())
    }

    @Test fun legacyPendingMessagesUpgradeWithoutChangingIdsOrInventingWorkTargets() {
        val legacy = """{"version":1,"pending":[{"id":"old-id","entryId":"doll","text":"hello","createdAt":1}]}"""
        val decoded = StateCodec.decode(legacy)
        assertEquals("old-id", decoded.pending.single().id); assertEquals("message", decoded.pending.single().action)
        assertNull(decoded.pending.single().expectedVersion)
        assertEquals(decoded, StateCodec.decode(StateCodec.encode(decoded)))
    }
    @Test fun inboxSummariesAreServerFactsAndSharingOnlyProducesAnEditableDraft() = runBlocking<Unit> {
        val api = Api(); val repo = BotRepository(api, Store()); repo.refresh()
        assertEquals("last exchange", repo.state.value.roles.first().preview)
        assertEquals(2, repo.state.value.roles.first().activeWorks)
        val shared = SharedText.read("android.intent.action.SEND", "text/plain", "  reference text  ")!!
        assertEquals("draft\n\nreference text", SharedText.append("draft", shared))
        assertTrue(api.commands.isEmpty())
        assertNull(SharedText.read("android.intent.action.VIEW", "text/plain", "ignore"))
        assertNull(SharedText.read("android.intent.action.SEND", "image/png", "ignore"))
        assertThrows(IllegalArgumentException::class.java) { SharedText.read("android.intent.action.SEND", "text/plain", "x".repeat(4001)) }
        assertThrows(IllegalArgumentException::class.java) { SharedText.append("x".repeat(4000), "more") }
    }

    @Test fun attachmentOnlyMessageKeepsReferencesAcrossLostReceiptAndRestart() = runBlocking<Unit> {
        val api = Api(); val store = Store(); val repo = BotRepository(api, store)
        val attachment = Attachment("upload-original", "原件.pdf", "application/pdf", 12, "a".repeat(64), "assetv_original")
        repo.refresh(); repo.select("losna"); api.loseResponse = true
        assertTrue(repo.send("", listOf(attachment)))
        val original = store.saved.pending.single()
        store.saved = StateCodec.decode(StateCodec.encode(store.saved))
        assertEquals(listOf(attachment), store.saved.pending.single().attachments)
        val restored = BotRepository(api, store)
        restored.refresh(); restored.select("losna"); restored.retry(original.id)
        assertTrue(store.saved.pending.isEmpty()); assertEquals(1, api.commands.size)
        assertEquals(listOf(attachment), restored.state.value.messages.single().attachments)
    }
    @Test fun attachmentReaderBoundsUnknownLengthAndRejectsEmptyFiles() {
        assertThrows(IllegalArgumentException::class.java) { readAttachmentBytes(byteArrayOf().inputStream()) }
        assertThrows(IllegalArgumentException::class.java) { readAttachmentBytes(ByteArray(20 * 1024 * 1024 + 1).inputStream()) }
        assertArrayEquals("original".toByteArray(), readAttachmentBytes("original".byteInputStream()))
    }

    @Test fun pollingNeverPublishesEmptyInboxSummariesOrDisablesInput() = runBlocking<Unit> {
        val api = Api(); val repo = BotRepository(api, Store()); repo.refresh()
        val before = repo.state.value
        api.beforeInbox = {
            assertEquals(before.roles, repo.state.value.roles)
            assertFalse(repo.state.value.busy)
        }
        repeat(3) { repo.poll(); assertEquals(before, repo.state.value) }
        repo.refresh(silent = true); assertEquals(before, repo.state.value)
        api.inboxError = IOException("offline")
        repo.poll()
        assertEquals(before.roles, repo.state.value.roles)
        assertNull(repo.state.value.error); assertNotNull(repo.state.value.syncIssue)
        api.inboxError = null; repo.poll(); assertEquals(before, repo.state.value)
        api.loginExpired = true; repo.poll(); assertTrue(repo.state.value.needsLogin)
    }

    @Test fun previewStaysVisibleDuringRefreshAndRetriesTransientFailures() = runBlocking<Unit> {
        val api = Api(); val repo = BotRepository(api, Store())
        api.detail = api.detail.copy(artifacts = listOf(Artifact("artifact", "report.txt", 6, "text/plain", true)))
        repo.refresh(); repo.select("losna"); repo.openWork("work-one"); repo.previewArtifact("artifact")
        val before = repo.state.value
        api.beforeArtifact = {
            assertEquals(before.artifactText, repo.state.value.artifactText)
            assertFalse(repo.state.value.busy)
        }
        api.cursor++; repo.poll(); assertEquals(before, repo.state.value)
        api.artifactError = IOException("offline"); api.cursor++; repo.poll()
        assertEquals(before.artifactText, repo.state.value.artifactText)
        assertEquals(before.workDetail, repo.state.value.workDetail)
        assertNotNull(repo.state.value.syncIssue)
        api.artifactError = null; repo.poll(); assertEquals(before, repo.state.value)
        api.artifactError = ApiFailure(404, "withdrawn"); api.cursor++; repo.poll()
        assertNull(repo.state.value.artifactText); assertEquals(before.workDetail, repo.state.value.workDetail)
    }

    @Test fun draftConsumptionIsAtomicWithPendingQueueAndDoesNotConsumeOtherContacts() = runBlocking<Unit> {
        val api = Api(); val store = Store(); val repo = BotRepository(api, store)
        store.saved = store.saved.copy(drafts = mapOf("losna" to "hello", "doll" to "keep"))
        repo.refresh(); repo.select("losna"); api.loseResponse = true
        assertTrue(repo.send("hello"))
        assertFalse(store.saved.drafts.containsKey("losna")); assertEquals("keep", store.saved.drafts["doll"])
        val restored = StateCodec.decode(StateCodec.encode(store.saved))
        assertEquals(1, restored.pending.size); assertEquals(store.saved.drafts, restored.drafts)
        store.saved = store.saved.copy(drafts = mapOf("losna" to "unsaved")); store.fail = true
        assertFalse(repo.send("unsaved")); assertEquals("unsaved", store.saved.drafts["losna"])
    }
    @Test fun historyKeepsTheBoundaryWhenNewMessagesArriveAndClearsOnForget() = runBlocking<Unit> {
        val api = Api(); val store = Store(); val repo = BotRepository(api, store)
        api.rows.addAll(listOf(Message("2", "user", "second", 2), Message("3", "assistant", "third", 3)))
        api.historyCursor = "before-two"
        repo.refresh(); repo.select("losna")
        api.pages.add(MessagePage("one", "losna", 0, "", listOf(Message("1", "user", "first", 1)), null))
        repo.loadHistory(); assertEquals(listOf("1", "2", "3"), repo.state.value.messages.map { it.id })
        api.rows.removeAt(0); api.rows.add(Message("4", "assistant", "fourth", 4)); repo.refresh()
        assertEquals(listOf("1", "2", "3", "4"), repo.state.value.messages.map { it.id })
        api.epoch++; api.rows.clear(); api.historyCursor = null; repo.refresh()
        assertTrue(repo.state.value.messages.isEmpty()); assertNull(repo.state.value.historyCursor)
    }
    @Test fun refreshingExpandedHistoryReplacesTheWholeSnapshotAndKeepsOnlyContiguousHistory() = runBlocking<Unit> {
        val api = Api()
        val store = Store()
        val repo = BotRepository(api, store, initialEntry = "losna")
        val older = Message("1", "user", "older", 1)
        val first = Message("2", "user", "first", 2)
        val withdrawn = Message("3", "assistant", "withdrawn", 3)
        val last = Message("4", "assistant", "last", 4)
        api.rows.addAll(listOf(first, withdrawn, last))
        api.historyCursor = "before-2"
        repo.refresh()
        api.pages.add(MessagePage("one", "losna", 0, "", listOf(older), "before-1"))
        repo.loadHistory()
        api.rows.remove(withdrawn)
        repo.refresh()
        val contiguous = listOf(older, first, last)
        assertEquals(contiguous, repo.state.value.messages)
        assertEquals(contiguous, store.cache?.messages)
        assertEquals("before-1", repo.state.value.historyCursor)
        api.historyCursor = null
        repo.refresh()
        assertEquals(listOf(first, last), repo.state.value.messages)
        assertNull(repo.state.value.historyCursor)
        assertEquals(listOf(first, last), store.cache?.messages)
    }

    @Test fun disjointSnapshotRestartsPagingFromTheNewBoundary() = runBlocking<Unit> {
        val api = Api()
        val repo = BotRepository(api, Store(), initialEntry = "losna")
        fun row(n: Int) = Message(n.toString(), "user", "row $n", n.toLong())
        api.rows.addAll(listOf(row(2), row(3)))
        api.historyCursor = "before-2"
        repo.refresh()
        api.pages.add(MessagePage("one", "losna", 0, "", listOf(row(1)), null))
        repo.loadHistory()
        api.rows = mutableListOf(row(6), row(7))
        api.historyCursor = "before-6"
        repo.refresh()
        assertEquals(listOf(row(6), row(7)), repo.state.value.messages)
        assertEquals("before-6", repo.state.value.historyCursor)
        api.pages.add(MessagePage("one", "losna", 0, "", (1..5).map(::row), null))
        repo.loadHistory()
        assertEquals((1..7).map(::row), repo.state.value.messages)
    }

    @Test fun unchangedStoreSkipsDecryptionButEveryWriteInvalidatesTheSessionCheck() = runBlocking {
        val store = object : StateStore {
            var saved = SavedState(Session("https://example.com/", emptyList(), id = "one"))
            override var stateRevision = 0L
            var reads = 0
            override fun read() = saved.also { reads++ }
            override fun write(state: SavedState) {
                stateRevision++
                saved = state
            }
        }
        val api = Api()
        val repo = BotRepository(api, store, initialEntry = "losna")
        repo.refresh()
        repeat(10) { repo.poll() }
        assertEquals(1, store.reads)
        store.update { it.copy(drafts = mapOf("losna" to "draft")) }
        repo.poll()
        repo.poll()
        assertEquals(3, store.reads)
        store.write(SavedState(store.saved.session!!.copy(id = "two")))
        api.cursor++
        repo.poll()
        assertEquals(4, store.reads)
        assertEquals(1, api.reads)
    }

    @Test fun switchingAccountsDuringALiveReadDoesNotPublishOrContinuePolling() = runBlocking {
        val store = Store()
        val delegate = Api().apply { resourceGrants = setOf("liveReplies") }
        val api = object : ProductApi by delegate {
            var events = 0
            override suspend fun live(entryId: String): LiveReplyState {
                store.saved = SavedState(store.saved.session!!.copy(id = "changed"))
                return LiveReplyState("one", entryId, LiveReply("answer", "old"))
            }
            override suspend fun events(after: Long): Events {
                events++
                return Events("one", after, false, false, false)
            }
        }
        val repo = BotRepository(api, store, initialEntry = "losna")
        repo.refresh()
        repo.poll()
        assertNull(repo.state.value.liveReply)
        assertEquals(0, api.events)
    }

    @Test fun successfulPollRecoversFromOfflineEvenWithoutNewEvents() = runBlocking {
        val api = Api()
        val repo = BotRepository(api, Store(), initialEntry = "losna")
        repo.refresh()
        api.handshakeError = IOException("offline")
        repo.refresh()
        assertTrue(repo.state.value.offline)
        assertNull(repo.state.value.syncIssue)

        api.handshakeError = null
        repo.poll()
        assertFalse(repo.state.value.offline)
        assertEquals(0L, repo.state.value.cachedAt)
        assertEquals(2, api.reads)
        repo.poll()
        assertEquals(2, api.reads)
    }

    @Test fun historyAndSearchKeepBothAuthorsAndIgnoreRepeatedBoundaryRows() = runBlocking<Unit> {
        val api = Api()
        val repo = BotRepository(api, Store(), initialEntry = "losna")
        val prompt = Message("same", "user", "text prompt", 1)
        val reply = Message("same", "assistant", "text reply", 1)
        val stale = reply.copy(text = "stale text")
        api.rows.add(reply)
        api.historyCursor = "before-reply"
        repo.refresh()
        val page = MessagePage("one", "losna", 0, "", listOf(prompt, prompt, stale), null)
        api.pages.add(page)
        repo.loadHistory()
        assertEquals(listOf(prompt, reply), repo.state.value.messages)
        api.pages.add(page.copy(query = "text", items = listOf(reply), next = "before-reply"))
        api.pages.add(page.copy(query = "text"))
        repo.searchMessages("text")
        repo.searchMessages("text", more = true)
        assertEquals(listOf(reply, prompt), repo.state.value.searchResults)
    }

    @Test fun searchPaginationRejectsStaleQueriesAndRepeatedCursors() = runBlocking {
        val api = Api()
        val repo = BotRepository(api, Store(), initialEntry = "losna")
        repo.refresh()
        val match = Message("first", "user", "text", 1)
        val page = MessagePage("one", "losna", 0, "text", listOf(match), "before")
        api.pages.add(page)
        api.pages.add(page)
        repo.searchMessages("text")
        repo.searchMessages("previous", more = true)
        assertEquals("text", repo.state.value.searchQuery)
        assertEquals(1, api.pages.size)
        repo.searchMessages("text", more = true)
        assertNull(repo.state.value.searchCursor)
        assertEquals(listOf(match), repo.state.value.searchResults)
        assertNotNull(repo.state.value.error)
    }

    @Test fun withdrawingGatewayHistoryAlsoHidesExpandedMessagesAndSearchBeforeSnapshot() = runBlocking {
        val api = Api().apply {
            resourceGrants = setOf("messageHistory")
            historyCursor = "before"
            rows.add(Message("recent", "user", "recent", 2))
        }
        val store = Store().apply {
            saved = SavedState(Session("https://example.com/", emptyList(), gateway = GatewayAccess("synthetic")))
        }
        val repo = BotRepository(api, store, initialEntry = "losna")
        repo.refresh()
        val page = MessagePage("one", "losna", 0, "", listOf(Message("old", "user", "old", 1)), null)
        api.pages.add(page)
        api.pages.add(page.copy(query = "old"))
        repo.loadHistory()
        repo.searchMessages("old")
        assertEquals(2, repo.state.value.messages.size)
        assertTrue(repo.state.value.searchDone)
        repo.refresh()
        assertEquals(api.rows, store.cache?.messages)
        assertEquals(2, repo.state.value.messages.size)

        api.resourceGrants = emptySet()
        api.beforeSnapshot = { throw IOException("offline") }
        repo.refresh()
        assertTrue(repo.state.value.searchResults.isEmpty())
        assertFalse(repo.state.value.searchDone)
        assertEquals(api.rows, repo.state.value.messages)
        api.pages.add(page.copy(query = "old"))
        repo.searchMessages("old")
        assertEquals(1, api.pages.size)
        api.beforeSnapshot = {}
        repo.refresh()
        assertNull(repo.state.value.historyCursor)
        assertEquals(api.rows, store.cache?.messages)
    }

    @Test fun duplicateSearchPageRequestsOnlyAdvanceOnce() = runBlocking {
        val api = Api()
        val repo = BotRepository(api, Store(), initialEntry = "losna")
        repo.refresh()
        val page = MessagePage("one", "losna", 0, "text", emptyList(), "first")
        api.pages.add(page)
        api.pages.add(page.copy(next = "second"))
        api.pages.add(page.copy(next = null))
        repo.searchMessages("text")
        val release = CompletableDeferred<Unit>()
        api.beforeContext = { release.await() }
        api.contexts.add(context("anchor"))
        val reading = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            repo.openMessageContext(MessageRef("anchor", "user"))
        }
        val requests = List(2) {
            async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { repo.searchMessages("text", more = true) }
        }
        release.complete(Unit)
        reading.await()
        requests.forEach { it.await() }
        assertEquals(1, api.pages.size)
        assertEquals("second", repo.state.value.searchCursor)
    }

    @Test fun leavingSearchWhileWaitingForSyncDiscardsTheQueuedQuery() = runBlocking<Unit> {
        val api = Api()
        val repo = BotRepository(api, Store(), initialEntry = "losna")
        repo.refresh()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        api.beforeContext = { entered.complete(Unit); release.await() }
        api.contexts.add(context("anchor"))
        val reading = async { repo.openMessageContext(MessageRef("anchor", "user")) }
        entered.await()
        api.pages.add(MessagePage("one", "losna", 0, "old query", emptyList(), null))
        val queued = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { repo.searchMessages("old query") }
        repo.clearMessageSearch()
        release.complete(Unit)
        reading.await()
        queued.await()
        assertEquals(1, api.pages.size)
        assertEquals("", repo.state.value.searchQuery)
        assertFalse(repo.state.value.searchDone)
    }

    @Test fun pagingQueuedBeforeAContactSwitchOrCursorChangeCannotFetchTheNextPage() = runBlocking<Unit> {
        for (switchContact in listOf(true, false)) {
            val api = Api().apply { historyCursor = "before" }
            val repo = BotRepository(api, Store(), initialEntry = "losna")
            repo.refresh()
            val release = CompletableDeferred<Unit>()
            api.beforeContext = { release.await() }
            api.contexts.add(context("anchor"))
            val reading = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                repo.openMessageContext(MessageRef("anchor", "user"))
            }
            api.pages.add(MessagePage("one", "losna", 0, "", listOf(Message("first", "user", "one", 1)), "next"))
            api.pages.add(MessagePage("one", "losna", 0, "", emptyList(), null))
            val first = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                if (switchContact) repo.select("doll") else repo.loadHistory()
            }
            val queued = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { repo.loadHistory() }
            release.complete(Unit)
            reading.await()
            first.await()
            queued.await()
            assertEquals(if (switchContact) 2 else 1, api.pages.size)
            assertEquals(if (switchContact) "before" else "next", repo.state.value.historyCursor)
        }
    }

    @Test fun scopedWorkSearchReachesLaterPartnersAndRejectsReplacedConversations() = runBlocking<Unit> {
        val api = Api()
        val repo = BotRepository(api, Store())
        repo.refresh()
        val second = repo.state.value.roles.single { it.id == "doll" }
        val hit = Work("report", "doll", "notes", "waiting", "", "")
        api.workPages.add(workPage(query = "notes").copy(entryId = "doll", items = listOf(hit)))
        assertEquals(listOf(hit), repo.overviewWorks("notes", second))
        assertTrue(runCatching { repo.overviewWorks("notes", second.copy(conversationId = "replaced")) }.isFailure)
        assertEquals(1, api.workRequests.size)
    }

    @Test fun overviewWorkSearchDropsRevokedDataAndDoesNotContinueToOtherContacts() = runBlocking<Unit> {
        val api = Api()
        val store = Store()
        val repo = BotRepository(api, store)
        repo.refresh()
        api.workError = ApiFailure(401, "expired")
        val failure = runCatching { repo.overviewWorks("notes") }.exceptionOrNull()
        assertEquals(401, (failure as? ApiFailure)?.status)
        assertEquals(1, api.workRequests.size)
        assertTrue(repo.state.value.needsLogin)
        assertNull(store.cache)
    }

    @Test fun closedAssistantPagesStillApplyAnAccessWithdrawalOnlyToTheirOwnConnection() = runBlocking<Unit> {
        for (page in listOf("work", "commitment", "agenda", "growth", "browser", "memories", "memory")) {
            for (switchAccount in listOf(false, true)) {
                val api = Api().apply { resourceGrants = setOf("agenda") }
                val store = Store()
                val repo = BotRepository(api, store, initialEntry = "losna")
                repo.refresh()
                val prior = store.cache
                assertNotNull(prior)
                fun denied(): Nothing {
                    if (switchAccount) store.saved = store.saved.copy(session = store.saved.session!!.copy(id = "other"))
                    throw ApiFailure(401, "expired")
                }
                when (page) {
                    "work" -> {
                        repo.beginWorks()
                        api.beforeWorks = { repo.clearWorks(close = true); denied() }
                        repo.loadWorks()
                    }
                    "commitment" -> {
                        repo.beginCommitments()
                        api.beforeCommitments = { repo.clearCommitments(close = true); denied() }
                        repo.loadCommitments()
                    }
                    "agenda" -> {
                        repo.clearAgenda("losna")
                        api.beforeAgenda = { repo.clearAgenda(); denied() }
                        repo.loadAgenda("losna")
                    }
                    "growth" -> {
                        repo.beginGrowth()
                        api.beforeGrowth = { repo.clearGrowth(close = true); denied() }
                        repo.loadGrowth()
                    }
                    "browser" -> {
                        repo.beginBrowser()
                        repo.loadBrowser()
                        api.beforeBrowser = { repo.clearBrowser(close = true); denied() }
                        repo.inspectBrowser(browserSession())
                    }
                    else -> {
                        repo.beginMemories()
                        api.beforeMemories = { repo.clearMemories(close = true); denied() }
                        if (page == "memory") repo.inspectMemory("item") else repo.loadMemories()
                    }
                }
                assertEquals(page, !switchAccount, repo.state.value.needsLogin)
                assertEquals(page, if (switchAccount) prior else null, store.cache)
            }
        }
    }

    @Test fun leavingSearchDoesNotIgnoreALateAccessWithdrawal() = runBlocking<Unit> {
        for (status in listOf(401, 403)) {
            val store = Store()
            val release = CompletableDeferred<Unit>()
            val api = object : ProductApi by Api() {
                override suspend fun history(entryId: String, before: String?, query: String): MessagePage {
                    release.await()
                    throw ApiFailure(status, "denied")
                }
            }
            val repo = BotRepository(api, store, initialEntry = "losna")
            repo.refresh()
            assertNotNull(store.cache)
            val search = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { repo.searchMessages("old") }
            repo.clearMessageSearch()
            release.complete(Unit)
            search.await()
            assertNull(store.cache)
            assertNull(repo.state.value.selected)
            assertTrue(repo.state.value.roles.isEmpty())
            assertEquals(status == 401, repo.state.value.needsLogin)
        }
    }

    @Test fun inconsistentEpochCannotRepublishMessagesOrMarkThemRead() = runBlocking<Unit> {
        val api = Api().apply {
            rows.add(Message("old", "assistant", "withdrawn", 1))
            historyCursor = "before"
        }
        val saved = Store()
        var marks = 0
        val store = object : StateStore by saved {
            override fun markRead(session: Session, entryId: String, messageId: String, sequence: Long) { marks++ }
        }
        val repo = BotRepository(api, store, initialEntry = "losna")
        repo.refresh()
        assertEquals(0, marks)
        repo.markVisible("other", "old")
        repo.markVisible("losna", "stale")
        assertEquals(0, marks)
        repo.markVisible("losna", "old")
        api.beforeSnapshot = { api.epoch = 1 - api.epoch }
        repeat(2) {
            repo.refresh()
            assertEquals(1, marks)
            assertNull(saved.cache)
            assertTrue(repo.state.value.messages.isEmpty())
            assertNull(repo.state.value.historyCursor)
        }
        api.beforeSnapshot = {}
        api.rows.clear()
        repo.poll()
        assertEquals(1, marks)
        assertEquals(api.epoch, saved.cache?.epoch)
    }

    @Test fun failedReadsAfterAConversationIsRemovedOrReplacedCannotRestoreIt() = runBlocking<Unit> {
        for (removed in listOf(true, false)) {
            val source = Api().apply {
                rows.add(Message("old", "assistant", "withdrawn", 1))
                historyCursor = "before"
            }
            var changed = false
            val api = object : ProductApi by source {
                override suspend fun handshake(): Handshake {
                    val hello = source.handshake()
                    if (!changed) return hello
                    return hello.copy(roles = hello.roles.mapNotNull {
                        if (it.id != "losna") it else if (removed) null else it.copy(conversationId = "replacement")
                    })
                }
            }
            val store = Store()
            val repo = BotRepository(api, store, initialEntry = "losna")
            repo.refresh()
            assertNotNull(store.cache)
            changed = true
            source.beforeSnapshot = { throw IOException("offline") }
            source.inboxError = IOException("offline")
            repo.refresh()
            assertNull(store.cache)
            assertTrue(repo.state.value.messages.isEmpty())
            assertNull(repo.state.value.historyCursor)
            assertEquals(if (removed) null else "losna", repo.state.value.selected)
            assertEquals(if (removed) null else "replacement", repo.state.value.roles.find { it.id == "losna" }?.conversationId)
        }
    }

    @Test fun lateClearOrSummaryUpdateCannotReplaceANewerCache() {
        val store = Store()
        val session = requireNotNull(store.saved.session)
        val old = OfflineCache(session.baseUrl, 1, 1, emptyList(), null, emptyList(), session.id)
        val current = old.copy(savedAt = 2)
        store.writeCache(current)
        store.writeCacheIfUnchanged(old, old.copy(savedAt = 3))
        assertEquals(current, store.cache)
        assertFalse(store.clearCacheFor(session.copy(id = "another-session")))
        assertEquals(current, store.cache)
        assertTrue(store.clearCacheFor(session))
        assertNull(store.cache)
    }

    @Test fun clearingTheCacheDuringInboxRefreshDoesNotResurrectThePreviousChat() = runBlocking<Unit> {
        val api = Api().apply { rows.add(Message("old", "assistant", "private", 1)) }
        val store = Store()
        val repo = BotRepository(api, store, initialEntry = "losna")
        repo.refresh()
        assertEquals("old", store.cache?.messages?.single()?.id)
        api.beforeInbox = { store.clearCache() }
        repo.select(null)
        assertNull(store.cache)
        assertEquals("last exchange", repo.state.value.roles.first().preview)
    }

    @Test fun creatingAContactClearsPreviousConversationBeforeReloading() = runBlocking<Unit> {
        val api = Api()
        val repo = BotRepository(api, Store(), initialEntry = "losna")
        api.historyCursor = "older"
        repo.refresh()
        val hit = Message("anchor", "user", "old", 1)
        api.pages.add(MessagePage("one", "losna", 0, "old", listOf(hit), null))
        repo.searchMessages("old")
        api.contexts.add(context("anchor"))
        repo.openMessageContext(MessageRef("anchor", "user"))
        api.handshakeError = IOException("offline")
        repo.createRole("doll", "Doll")
        assertEquals("doll", repo.state.value.selected)
        assertNull(repo.state.value.historyCursor)
        assertNull(repo.state.value.messageContext)
        assertTrue(repo.state.value.searchResults.isEmpty())
        assertEquals("", repo.state.value.searchQuery)
    }
    @Test fun attachmentDraftRestoreNeverPersistsUriGrantsOrAutomaticallyResumesUpload() {
        val draft = AttachmentDraft("a".repeat(36), "content://private/provider", "原件.pdf", "uploading", mediaType = "application/pdf", localReady = true)
        val original = SavedState(drafts = mapOf("losna" to "草稿"), workDrafts = mapOf("work" to "补充"), attachmentDrafts = mapOf("losna" to listOf(draft)))
        val encoded = StateCodec.encode(original); assertFalse(encoded.contains("content://"))
        val restored = StateCodec.decode(encoded)
        assertEquals(original.drafts, restored.drafts); assertEquals(original.workDrafts, restored.workDrafts)
        val attachment = restored.attachmentDrafts.getValue("losna").single()
        assertTrue(attachment.localReady); assertEquals("failed", attachment.status); assertTrue(attachment.uri.isEmpty())
        val pending = PendingCommand("memory-operation", "losna", "new fact", 1, "memory.correct", expectedVersion = 3, memoryId = "memory")
        assertEquals(pending, StateCodec.decode(StateCodec.encode(SavedState(pending = listOf(pending)))).pending.single())
    }
    @Test fun offlineCacheIsBoundedAndCannotBypassReconnectRevocation() = runBlocking<Unit> {
        val api = Api(); val store = Store(); val original = BotRepository(api, store)
        api.rows.add(Message("private", "user", "previously visible", 1))
        original.refresh(); original.select("losna")
        assertEquals("previously visible", store.cache?.messages?.single()?.text)
        val decoded = OfflineCacheCodec.decode(OfflineCacheCodec.encode(requireNotNull(store.cache)))
        assertEquals(store.cache, decoded)
        val restart = BotRepository(api, store); api.handshakeError = IOException("offline")
        restart.refresh(); restart.select("losna")
        assertTrue(restart.state.value.offline); assertEquals("private", restart.state.value.messages.single().id)
        api.handshakeError = null; api.epoch++; api.rows.clear(); restart.refresh()
        assertFalse(restart.state.value.offline); assertTrue(restart.state.value.messages.isEmpty())
        assertTrue(store.cache?.messages.orEmpty().isEmpty())
        api.loginExpired = true; restart.refresh(); assertNull(store.cache); assertTrue(restart.state.value.needsLogin)
    }
    @Test fun unchangedRefreshReadsSerializedCacheOnceWithoutRewritingPersonaOrArtifactLinks() = runBlocking<Unit> {
        val api = Api().apply {
            personaId = "persona-one"
            rows.add(Message("reply", "assistant", "report", 1, artifactId = "artifact-one",
                projectId = "demo", tripConfirmation = TripConfirmation("abcdef012345", 5000)))
            rows.add(Message("draft", "user", "plain text", 2, canRedraft = true, version = 7))
        }
        val store = object : StateStore by Store() {
            var raw: String? = null
            var reads = 0
            var writes = 0
            override fun readCache(): OfflineCache? {
                reads++
                return raw?.let(OfflineCacheCodec::decode)
            }
            override fun writeCache(cache: OfflineCache) {
                writes++
                raw = OfflineCacheCodec.encode(cache)
            }
        }
        val repo = BotRepository(api, store, initialEntry = "losna")
        repo.refresh()
        val cached = OfflineCacheCodec.decode(requireNotNull(store.raw))
        assertEquals("persona-one", cached.roles.first().personaId)
        assertEquals("artifact-one", cached.messages.first().artifactId)
        assertFalse(cached.messages.last().canRedraft)
        assertTrue(repo.state.value.messages.last().canRedraft)
        assertNull(cached.messages.last().version)
        assertEquals(7L, repo.state.value.messages.last().version)
        api.rows[1] = api.rows[1].copy(version = 8)
        assertNotNull(repo.state.value.messages.first().tripConfirmation)
        repeat(3) { repo.refresh(silent = true) }
        assertEquals(4, store.reads)
        assertEquals(1, store.writes)
        api.rows[0] = api.rows.first().copy(artifactId = null)
        repo.refresh()
        assertEquals(2, store.writes)
        assertNull(OfflineCacheCodec.decode(requireNotNull(store.raw)).messages.first().artifactId)
    }
    private fun context(vararg ids: String, before: String? = "older", after: String? = "newer") =
        MessageContextPage("one", "losna", 0, MessageRef("anchor", "user"), ids.map { Message(it, "user", it, 1) }, before, after)

    @Test fun contextDoesNotReadAQueuedCursorTwiceOrPublishForAReplacedLogin() = runBlocking {
        val api = Api()
        val store = Store()
        val repo = BotRepository(api, store, initialEntry = "losna")
        repo.refresh()
        api.contexts.add(context("anchor"))
        repo.openMessageContext(MessageRef("anchor", "user"))
        val release = CompletableDeferred<Unit>()
        api.beforeContext = { release.await() }
        api.contexts.add(context("first", before = "more"))
        val requests = List(2) {
            async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { repo.moreMessageContext(true) }
        }
        release.complete(Unit)
        requests.forEach { it.await() }
        assertEquals(2, api.contextPositions.size)
        assertEquals("more", repo.state.value.messageContext?.before)
        api.beforeContext = { store.saved = SavedState(store.saved.session!!.copy(id = "changed")) }
        api.contexts.add(context("second", before = null))
        repo.moreMessageContext(true)
        assertEquals(listOf("first", "anchor"), repo.state.value.messageContext?.items?.map { it.id })
    }

    @Test fun contextMergesBothDirectionsAndNeverEntersOfflineCache() = runBlocking<Unit> {
        val api = Api(); val store = Store(); val repo = BotRepository(api, store)
        repo.refresh(); repo.select("losna")
        api.contexts.add(context("anchor")); repo.openMessageContext(MessageRef("anchor", "user"))
        api.contexts.add(context("old", "anchor", before = null, after = null)); repo.moreMessageContext(true)
        assertEquals("newer", repo.state.value.messageContext?.after)
        api.contexts.add(context("new", before = null, after = null)); repo.moreMessageContext(false)
        assertEquals(listOf("old", "anchor", "new"), repo.state.value.messageContext?.items?.map { it.id })
        assertEquals(listOf(null to null, "older" to null, null to "newer"), api.contextPositions)
        repo.refresh()
        assertTrue(store.cache!!.messages.isEmpty())
        repo.select("doll"); assertNull(repo.state.value.messageContext)
    }

    @Test fun contextIsWithdrawnOnEpochGenerationAuthenticationAndAnchorChanges() = runBlocking<Unit> {
        for (change in listOf("epoch", "generation", "authentication", "anchor")) {
            val api = Api(); val repo = BotRepository(api, Store()); repo.refresh(); repo.select("losna")
            api.contexts.add(context("anchor")); repo.openMessageContext(MessageRef("anchor", "user"))
            when (change) {
                "epoch" -> { api.epoch++; repo.refresh() }
                "generation" -> { api.generation = "two"; repo.refresh() }
                "authentication" -> { api.contextError = ApiFailure(401, "expired"); repo.moreMessageContext(true) }
                else -> { api.contextError = ApiFailure(404, "withdrawn"); repo.moreMessageContext(true) }
            }
            assertNull(change, repo.state.value.messageContext)
            assertFalse(repo.state.value.contextBusy)
            if (change == "authentication") assertTrue(repo.state.value.needsLogin)
            if (change == "anchor") assertNotNull(repo.state.value.contextError)
        }
    }

    @Test fun leavingContextDiscardsAnInflightResponse() = runBlocking<Unit> {
        val api = Api(); val repo = BotRepository(api, Store()); repo.refresh(); repo.select("losna")
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        api.beforeContext = { entered.complete(Unit); release.await() }
        api.contexts.add(context("anchor"))
        val request = async { repo.openMessageContext(MessageRef("anchor", "user")) }
        entered.await(); repo.clearMessageContext(); release.complete(Unit); request.await()
        assertNull(repo.state.value.messageContext); assertFalse(repo.state.value.contextBusy)
    }

    @Test fun expiredSearchCursorClearsPreviouslyVisibleResults() = runBlocking<Unit> {
        val api = Api(); val repo = BotRepository(api, Store()); repo.refresh(); repo.select("losna")
        api.pages.add(MessagePage("one", "losna", 0, "anchor", listOf(Message("anchor", "user", "anchor", 1)), "more"))
        repo.searchMessages("anchor"); assertEquals(1, repo.state.value.searchResults.size)
        api.historyError = ApiFailure(409, "withdrawn"); repo.searchMessages("anchor", more = true)
        assertTrue(repo.state.value.searchResults.isEmpty()); assertNull(repo.state.value.searchCursor)
        assertFalse(repo.state.value.searchDone)
    }

    @Test fun anOldLoginCannotOverwriteTheNewSessionCacheOrReuseItsOfflineMessages() = runBlocking<Unit> {
        val store = Store(); val api = Api()
        store.saved = store.saved.copy(session = store.saved.session!!.copy(id = "login-one"))
        val first = BotRepository(api, store); first.refresh(); first.select("losna"); first.send("old account message")
        assertEquals("login-one", store.cache!!.sessionId)
        api.beforeSnapshot = { store.saved = store.saved.copy(session = store.saved.session!!.copy(id = "login-two")) }
        val oldCache = store.cache; first.refresh(); assertEquals(oldCache, store.cache)
        api.handshakeError = IOException("offline")
        val second = BotRepository(api, store); second.refresh()
        assertTrue(second.state.value.messages.isEmpty()); assertTrue(second.state.value.roles.isEmpty())
    }

    private fun memoryPage(ids: List<String> = listOf("a"), next: String? = "next", revision: String = "r1", query: String = "", kind: String = "") =
        MemoryPage("one", 0, query, kind, revision, ids.map { MemoryItem(it, "Tea $it", "preference", 1) }, next)

    @Test fun memoryPaginationKeepsAllPagesAndDetailDuringUnchangedRefresh() = runBlocking<Unit> {
        val api = Api(); val repo = BotRepository(api, Store()); repo.refresh(); repo.select("losna")
        repo.beginMemories(); api.memoryPages.add(memoryPage()); repo.loadMemories()
        api.memoryPages.add(memoryPage(listOf("b"), null)); repo.loadMemories(more = true)
        repo.inspectMemory("a")
        api.memoryPages.add(memoryPage(emptyList(), null).copy(unchanged = true)); repo.loadMemories(silent = true)
        assertEquals(listOf("a", "b"), repo.state.value.memoryBrowser.items.map { it.id })
        assertEquals("a", repo.state.value.memoryBrowser.detail?.item?.id)
        assertEquals(listOf(null to null, "next" to null, null to "r1"), api.memoryRequests)
        api.memoryPages.add(memoryPage(listOf("c"), null, "r2")); repo.loadMemories(silent = true)
        assertEquals(listOf("c"), repo.state.value.memoryBrowser.items.map { it.id })
        assertNull(repo.state.value.memoryBrowser.detail)
    }
    @Test fun memoryCursorConflictAndAuthorityChangeClearPreviouslyVisibleContent() = runBlocking<Unit> {
        val api = Api(); val repo = BotRepository(api, Store()); repo.refresh(); repo.select("losna")
        repo.beginMemories(); api.memoryPages.add(memoryPage()); repo.loadMemories(); repo.inspectMemory("a")
        api.memoryError = ApiFailure(409, "expired cursor"); repo.loadMemories(more = true)
        assertTrue(repo.state.value.memoryBrowser.items.isEmpty()); assertNull(repo.state.value.memoryBrowser.detail)
        assertNull(repo.state.value.memoryBrowser.next)
        api.memoryError = null; api.memoryPages.add(memoryPage()); repo.loadMemories()
        api.epoch++; repo.refresh()
        assertTrue(repo.state.value.memoryBrowser.items.isEmpty())
        api.memoryPages.add(memoryPage().copy(epoch = 1)); repo.loadMemories()
        api.generation = "two"; repo.refresh()
        assertTrue(repo.state.value.memoryBrowser.items.isEmpty())
    }
    @Test fun memoryLatePageCannotReviveClosedBrowserOrSupersededSearch() = runBlocking<Unit> {
        val api = Api(); val repo = BotRepository(api, Store()); repo.refresh(); repo.select("losna")
        repo.beginMemories("Tea", "preference")
        val started = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        api.beforeMemories = { started.complete(Unit); release.await() }
        api.memoryPages.add(memoryPage(query = "Tea", kind = "preference"))
        val pending = async { repo.loadMemories() }; started.await()
        repo.beginMemories("coffee", "episode"); release.complete(Unit); pending.await()
        assertEquals("coffee", repo.state.value.memoryBrowser.query)
        assertTrue(repo.state.value.memoryBrowser.items.isEmpty())
        api.beforeMemories = { repo.clearMemories(close = true) }
        api.memoryPages.add(memoryPage(query = "coffee", kind = "episode")); repo.loadMemories()
        assertFalse(repo.state.value.memoryBrowser.active); assertTrue(repo.state.value.memoryBrowser.items.isEmpty())
    }
    @Test fun memoryLateDetailAndChangedLoginAreDiscarded() = runBlocking<Unit> {
        val api = Api(); val store = Store(); val repo = BotRepository(api, store); repo.refresh(); repo.select("losna"); repo.beginMemories()
        api.memoryPages.add(memoryPage()); repo.loadMemories()
        api.beforeMemories = { repo.closeMemoryDetail() }; repo.inspectMemory("a")
        assertNull(repo.state.value.memoryBrowser.detail)
        api.beforeMemories = { store.saved = store.saved.copy(session = Session("https://other.example.com/", emptyList())) }
        api.memoryPages.add(memoryPage(listOf("private-new"))); repo.loadMemories()
        assertEquals(listOf("a"), repo.state.value.memoryBrowser.items.map { it.id })
    }
    @Test fun memoryNetworkRetryPreservesPositionButForbiddenClearsAllContent() = runBlocking<Unit> {
        val api = Api(); val repo = BotRepository(api, Store()); repo.refresh(); repo.select("losna"); repo.beginMemories()
        api.memoryPages.add(memoryPage()); repo.loadMemories(); repo.inspectMemory("a")
        api.memoryError = IOException("offline"); repo.loadMemories(more = true)
        assertEquals("a", repo.state.value.memoryBrowser.items.single().id)
        assertEquals("next", repo.state.value.memoryBrowser.next); assertNotNull(repo.state.value.memoryBrowser.error)
        api.memoryError = ApiFailure(403, "forbidden"); repo.loadMemories(silent = true)
        assertTrue(repo.state.value.memoryBrowser.items.isEmpty()); assertNull(repo.state.value.memoryBrowser.detail)
    }
    @Test fun oldMemoryServiceUsesLegacyListWithoutCallingBrowseProtocol() = runBlocking<Unit> {
        val api = Api(); api.memoryBrowse = false
        val repo = BotRepository(api, Store()); repo.refresh(); repo.beginMemories(); repo.loadMemories()
        assertTrue(repo.state.value.memoryBrowser.loaded); assertTrue(api.memoryRequests.isEmpty())
    }

    @Test fun memoryPaginationCannotReopenDismissedDetailAndBackgroundClearsRequests() = runBlocking<Unit> {
        val api = Api(); val repo = BotRepository(api, Store()); repo.refresh(); repo.select("losna"); repo.beginMemories()
        api.memoryPages.add(memoryPage()); repo.loadMemories(); repo.inspectMemory("a")
        api.beforeMemories = { repo.closeMemoryDetail() }
        api.memoryPages.add(memoryPage(listOf("b"), null)); repo.loadMemories(more = true)
        assertNull(repo.state.value.memoryBrowser.detail)
        assertEquals(listOf("a", "b"), repo.state.value.memoryBrowser.items.map { it.id })
        api.beforeMemories = { repo.clearMemories(close = true) }
        api.memoryPages.add(memoryPage(listOf("c"))); repo.loadMemories(silent = true)
        assertFalse(repo.state.value.memoryBrowser.active); assertTrue(repo.state.value.memoryBrowser.items.isEmpty())
        assertFalse(repo.state.value.memoryBrowser.loading)
    }
    @Test fun memoryDetailNetworkFailureIsVisibleAndMissingMemoryClearsList() = runBlocking<Unit> {
        val api = Api(); val repo = BotRepository(api, Store()); repo.refresh(); repo.select("losna"); repo.beginMemories()
        api.memoryPages.add(memoryPage()); repo.loadMemories()
        api.memoryError = IOException("offline"); repo.inspectMemory("a")
        assertNotNull(repo.state.value.memoryBrowser.error); assertFalse(repo.state.value.memoryBrowser.loading)
        assertEquals("a", repo.state.value.memoryBrowser.items.single().id)
        api.memoryError = ApiFailure(404, "forgotten"); repo.inspectMemory("a")
        assertTrue(repo.state.value.memoryBrowser.items.isEmpty()); assertNull(repo.state.value.memoryBrowser.detail)
        assertNotNull(repo.state.value.memoryBrowser.error)
    }

    private fun workPage(ids: List<String> = listOf("a"), next: String? = "next", revision: String = "r1", query: String = "", status: String = "") =
        WorkPage("one", 0, "losna", query, status, revision, ids.map { Work(it, "losna", "Report $it", "waiting", "result", "next", 1) }, next, 2)

    @Test fun pendingQuestionFilterUsesServerPagingAndChecksTheEchoedStatus() = runBlocking<Unit> {
        val api = Api()
        val repo = BotRepository(api, Store())
        repo.refresh()
        repo.select("losna")
        repo.beginWorks(" Report ", "needs_input")
        api.workPages.add(workPage(query = "Report", status = "needs_input"))
        repo.loadWorks()
        assertEquals("a", repo.state.value.workBrowser.items.single().id)
        api.workPages.add(workPage(listOf("b"), null, query = "Report", status = "ongoing"))
        repo.loadWorks(more = true)
        assertNotNull(repo.state.value.workBrowser.error)
        assertFalse(repo.state.value.workBrowser.items.any { it.id == "b" })
    }

    @Test fun workPaginationRetainsPagesDuringConditionalRefreshAndReplacesChangedRevision() = runBlocking<Unit> {
        val api = Api(); val repo = BotRepository(api, Store()); repo.refresh(); repo.select("losna"); repo.beginWorks()
        api.workPages.add(workPage()); repo.loadWorks()
        api.workPages.add(workPage(listOf("b"), null)); repo.loadWorks(more = true)
        api.workPages.add(workPage(emptyList(), null).copy(unchanged = true)); repo.loadWorks(silent = true)
        assertEquals(listOf("a", "b"), repo.state.value.workBrowser.items.map { it.id })
        assertEquals(listOf(null to null, "next" to null, null to "r1"), api.workRequests)
        api.workPages.add(workPage(listOf("c"), null, "r2")); repo.loadWorks(silent = true)
        assertEquals(listOf("c"), repo.state.value.workBrowser.items.map { it.id })
        assertEquals(2, repo.state.value.workBrowser.total)
    }
    @Test fun workCursorConflictRestartAndMemoryEpochWithdrawOldPages() = runBlocking<Unit> {
        val api = Api(); val repo = BotRepository(api, Store()); repo.refresh(); repo.select("losna"); repo.beginWorks()
        api.workPages.add(workPage()); repo.loadWorks()
        api.workError = ApiFailure(409, "stale"); repo.loadWorks(more = true)
        assertTrue(repo.state.value.workBrowser.items.isEmpty()); assertNull(repo.state.value.workBrowser.next)
        api.workError = null; api.workPages.add(workPage()); repo.loadWorks()
        api.epoch++; repo.refresh(); assertTrue(repo.state.value.workBrowser.items.isEmpty())
        api.workPages.add(workPage().copy(epoch = 1)); repo.loadWorks()
        api.generation = "two"; repo.refresh(); assertTrue(repo.state.value.workBrowser.items.isEmpty())
    }
    @Test fun lateWorkPagesCannotReviveChangedSearchClosedScreenOrChangedLogin() = runBlocking<Unit> {
        val api = Api(); val store = Store(); val repo = BotRepository(api, store); repo.refresh(); repo.select("losna"); repo.beginWorks("Report")
        val started = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        api.beforeWorks = { started.complete(Unit); release.await() }; api.workPages.add(workPage(query = "Report"))
        val pending = async { repo.loadWorks() }; started.await()
        repo.beginWorks("new", "ended"); release.complete(Unit); pending.await()
        assertEquals("new", repo.state.value.workBrowser.query); assertTrue(repo.state.value.workBrowser.items.isEmpty())
        api.beforeWorks = { repo.clearWorks(close = true) }; api.workPages.add(workPage(query = "new", status = "ended")); repo.loadWorks()
        assertFalse(repo.state.value.workBrowser.active); assertFalse(repo.state.value.workBrowser.loading)
        repo.beginWorks(); api.beforeWorks = { store.saved = store.saved.copy(session = Session("https://other.example.com/", emptyList())) }
        api.workPages.add(workPage()); repo.loadWorks(); assertTrue(repo.state.value.workBrowser.items.isEmpty())
    }
    @Test fun workNetworkFailureRetainsLoadedContentButAuthorizationAndContactChangesClearIt() = runBlocking<Unit> {
        val api = Api(); val repo = BotRepository(api, Store()); repo.refresh(); repo.select("losna"); repo.beginWorks()
        api.workPages.add(workPage()); repo.loadWorks()
        api.workError = IOException("offline"); repo.loadWorks(more = true)
        assertEquals("a", repo.state.value.workBrowser.items.single().id); assertEquals("next", repo.state.value.workBrowser.next)
        assertNotNull(repo.state.value.workBrowser.error)
        api.workError = ApiFailure(403, "forbidden"); repo.loadWorks(silent = true)
        assertTrue(repo.state.value.workBrowser.items.isEmpty())
        api.workError = null; repo.refresh(); api.workPages.add(workPage()); repo.loadWorks()
        repo.beginWorks("private search", "ended")
        repo.select("doll"); assertTrue(repo.state.value.workBrowser.items.isEmpty()); assertFalse(repo.state.value.workBrowser.active)
        assertEquals("", repo.state.value.workBrowser.query); assertEquals("", repo.state.value.workBrowser.status)
    }
    @Test fun workCapabilityLossAndPageLimitDoNotIssueUnsupportedRequests() = runBlocking<Unit> {
        val api = Api(); val repo = BotRepository(api, Store()); repo.refresh(); repo.select("losna"); repo.beginWorks()
        repeat(12) { page ->
            api.workPages.add(workPage((1..50).map { (page * 50 + it).toString() }))
            repo.loadWorks(more = page > 0)
        }
        assertEquals(600, repo.state.value.workBrowser.items.size)
        repo.loadWorks(more = true); assertEquals(12, api.workRequests.size)
        api.workBrowse = false; repo.refresh(); repo.loadWorks(); assertEquals(12, api.workRequests.size)
        assertTrue(repo.state.value.workBrowser.items.isEmpty())
    }

    private fun growthPage(revision: String = "r1") = GrowthPage("losna", "losna", "Losna",
        listOf(GrowthHabit("简短回复", "以后回复简短一点", "persistent")),
        listOf(GrowthView("阅读", "合成看法", "developing", "合成摘录", "合成资料")), "one", 0, revision)

    @Test fun growthUnchangedRefreshKeepsContentAndChangedProjectionReplacesIt() = runBlocking<Unit> {
        val api = Api().apply { personaId = "losna" }; val repo = BotRepository(api, Store()); repo.refresh(); repo.select("losna"); repo.beginGrowth()
        val first = growthPage(); api.growthPages.add(first); repo.loadGrowth()
        api.growthPages.add(first.copy(habits = emptyList(), views = emptyList(), unchanged = true)); repo.loadGrowth(silent = true)
        assertEquals(first, repo.state.value.growth.page); assertEquals(listOf(null, "r1"), api.growthRequests)
        api.growthPages.add(growthPage("r2").copy(habits = emptyList())); repo.loadGrowth(silent = true)
        assertTrue(repo.state.value.growth.page!!.habits.isEmpty()); assertFalse(repo.state.value.growth.loading)
    }
    @Test fun growthPersonaEpochRestartAndCapabilityChangesWithdrawOldContent() = runBlocking<Unit> {
        val api = Api().apply { personaId = "losna" }; val repo = BotRepository(api, Store()); repo.refresh(); repo.select("losna"); repo.beginGrowth()
        api.growthPages.add(growthPage()); repo.loadGrowth()
        api.personaId = "warm"; repo.refresh(); assertNull(repo.state.value.growth.page)
        api.growthPages.add(growthPage()); repo.loadGrowth(); assertNull(repo.state.value.growth.page)
        api.growthPages.add(growthPage().copy(personaId = "warm")); repo.loadGrowth()
        api.epoch++; repo.refresh(); assertNull(repo.state.value.growth.page)
        api.growthPages.add(growthPage().copy(personaId = "warm", epoch = 1)); repo.loadGrowth()
        api.generation = "two"; repo.refresh(); assertNull(repo.state.value.growth.page)
        api.growthEnabled = false; repo.refresh(); val requests = api.growthRequests.size; repo.loadGrowth()
        assertEquals(requests, api.growthRequests.size)
    }
    @Test fun lateGrowthCannotReviveDismissedScreenOrChangedSession() = runBlocking<Unit> {
        val api = Api().apply { personaId = "losna" }; val store = Store(); val repo = BotRepository(api, store); repo.refresh(); repo.select("losna"); repo.beginGrowth()
        val started = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        api.beforeGrowth = { started.complete(Unit); release.await() }; api.growthPages.add(growthPage())
        val pending = async { repo.loadGrowth() }; started.await(); repo.clearGrowth(close = true); release.complete(Unit); pending.await()
        assertNull(repo.state.value.growth.page); assertFalse(repo.state.value.growth.active); assertFalse(repo.state.value.growth.loading)
        repo.beginGrowth(); api.beforeGrowth = { store.saved = store.saved.copy(session = Session("https://other.example.com/", emptyList())) }
        api.growthPages.add(growthPage()); repo.loadGrowth(); assertNull(repo.state.value.growth.page)
    }
    @Test fun growthFailureWithdrawsContentAndRequiresLoginAfter401() = runBlocking<Unit> {
        val api = Api().apply { personaId = "losna" }; val repo = BotRepository(api, Store()); repo.refresh(); repo.select("losna"); repo.beginGrowth()
        api.growthPages.add(growthPage()); repo.loadGrowth()
        api.growthError = IOException("offline"); repo.loadGrowth(silent = true)
        assertNull(repo.state.value.growth.page); assertNotNull(repo.state.value.growth.error)
        api.growthError = ApiFailure(401, "expired"); repo.loadGrowth()
        assertNull(repo.state.value.growth.page); assertTrue(repo.state.value.needsLogin)
    }
    @Test fun legacyGrowthReadsFullProjectionWithoutConditionalProtocolAndEntrySwitchClearsIt() = runBlocking<Unit> {
        val api = Api().apply { personaId = "losna" }; api.growthSnapshots = false
        val repo = BotRepository(api, Store()); repo.refresh(); repo.select("losna"); repo.beginGrowth()
        val legacy = growthPage().copy(generation = null, epoch = null, revision = null)
        api.growthPages.add(legacy); repo.loadGrowth(); api.growthPages.add(legacy); repo.loadGrowth(silent = true)
        assertEquals(legacy, repo.state.value.growth.page); assertEquals(listOf(null, null), api.growthRequests)
        repo.select("doll"); assertNull(repo.state.value.growth.page); assertFalse(repo.state.value.growth.active)
    }

}
