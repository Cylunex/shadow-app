package com.shadow.bot

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class NativeResourceTest {
    private fun json(value: JSONObject) = MockResponse().setHeader("Content-Type", "application/json").setBody(value.toString())
    private val weight = ResourceRef.weightTrend
    private val references = listOf(ResourceRef("life.meal", "meal_001"), weight, ResourceRef("novel.book", "book-1"),
        ResourceRef("mdc.work", "work_A1"), ResourceRef("foliant.trade", "9007199254740991"))
    private fun data(ref: ResourceRef) = JSONObject().put("kind", ref.kind).put("id", ref.id)
    private fun page(ref: ResourceRef) = JSONObject().put("ref", data(ref)).put("fields", JSONArray()
        .put(JSONObject().put("label", "来源").put("value", "本人的记录"))).put("title", "记录").put("subtitle", "")
    private fun point(day: String, value: Any) = JSONObject().put("date", day).put("value", value)
    private fun handshake(native: Boolean) = JSONObject().put("protocolVersion", 1).put("generation", "test")
        .put("conversations", JSONArray()).put("capabilities", JSONObject().put("nativeResources", native)).put("projects",
            JSONArray().put(JSONObject().put("id", "life").put("name", "Life").put("preview", "近期餐食").put("weightTrend", true)))

    @Test fun authorizedDetailsUseTheReferenceAndRequireTheSameIdentityInTheResponse() = runBlocking<Unit> {
        MockWebServer().use { server ->
            val api = HttpProductApi.fixture(server.url("/prefix/"))
            for (ref in references) {
                server.enqueue(json(page(ref)))
                val result = api.resource(ref)
                assertEquals(ref, result.ref)
                assertEquals(listOf(ResourceField("来源", "本人的记录")), result.fields)
                val request = server.takeRequest().requestUrl!!
                assertTrue(request.encodedPath.endsWith("/resource"))
                assertEquals(ref.kind, request.queryParameter("kind")); assertEquals(ref.id, request.queryParameter("id"))
            }
            server.enqueue(json(page(references[0])))
            assertThrows(IllegalArgumentException::class.java) { runBlocking { api.resource(weight) } }
        }
    }

    @Test fun malformedReferencesCannotTurnAnUnrelatedSummaryIntoACard() {
        val life = EcosystemProject("life", "Life", "", "", "", "餐食")
        val refs = listOf(data(references[0]), data(references[2]), data(weight), JSONObject().put("kind", "life.meal").put("id", "../bad"))
        val rows = JSONArray().apply { refs.forEach { put(JSONObject().put("title", "午餐").put("ref", it)) } }
        val preview = parseProjectPreview(life, JSONObject().put("projectId", "life").put("title", "餐食").put("items", rows))
        assertEquals(listOf(references[0], null, null, null), preview.items.map { it.ref })
        for ((kind, id) in listOf("life.weightTrend" to "7d", "life.meal" to "short", "foliant.trade" to "9007199254740992",
            "novel.book" to "", "mdc.work" to "one/two", "site" to "test")) {
            assertNull(parseResourceRef(JSONObject().put("kind", kind).put("id", id)))
        }
        assertNull(parseResourceRef(JSONObject().put("kind", "foliant.trade").put("id", 123)))
        assertNull(parseResourceRef(data(weight).put("address", "example.com")))
    }

    @Test fun chartUsesOrderedActualMeasurementsAndNeverGuessesMissingDays() {
        val rows = JSONArray().put(point("2026-11-02", 65.3)).put(point("2026-11-17", 64.5))
        assertEquals(listOf(ResourcePoint(LocalDate.of(2026, 11, 2), 65.3), ResourcePoint(LocalDate.of(2026, 11, 17), 64.5)),
            parseResourcePage(weight, page(weight).put("points", rows)).points)
        assertTrue(parseResourcePage(weight, page(weight).put("points", JSONArray())).points.isEmpty())
        for (bad in listOf(point("2026-02-30", 65), point("2026-12-18", 65), point("2026-11-18", -2), point("2026-11-18", "65.3"), point("2026-11-02", 65.3))) {
            assertThrows(IllegalArgumentException::class.java) {
                parseResourcePage(weight, page(weight).put("points", JSONArray().put(point("2026-11-02", 65)).put(bad)))
            }
        }
    }

    @Test fun datedTrendsVerifyDateWindowScopeAndGatewayBeforeReadingOrSending() = runBlocking<Unit> {
        val scope="e".repeat(64)
        val cutoff=LocalDate.of(2024,2,29)
        val ref=ResourceRef.weightTrendEnding(cutoff).copy(lifeSourceScope=scope)
        val wire=data(ref)
        assertNull(parseResourceRef(wire))
        assertEquals(ref,parseResourceRef(wire,scope))
        for(id in listOf("30d-2026-02-29","30d-2024-2-29","30d-2024-02-29 ","30d-2024-02-29T00:00:00Z","30d-0000-01-01","30d-0001-01-29","30d-10000-01-01")){
            assertNull(parseResourceRef(data(weight).put("id",id),scope))
        }
        assertEquals("30d-0001-01-30", ResourceRef.weightTrendEnding(LocalDate.of(1,1,30)).id)
        val flags=setOf("nativeResources","chat","lifeSource",DATED_WEIGHT_TREND)
        val command=PendingCommand("fixture","echo","",1,resource=ResourceDraft(ref,"截至闰日"))
        assertTrue(command.supportedBy(flags,true))
        flags.forEach{assertFalse(command.supportedBy(flags-it,true))}
        val reply=page(ref).put("lifeSourceScope",scope).put("points",JSONArray().put(point("2024-01-31",64.0)).put(point("2024-02-29",63.0)))
        MockWebServer().use{server->
            server.enqueue(json(reply))
            val resource=HttpProductApi.fixture(server.url("/")).resource(ref)
            assertEquals(listOf(cutoff.minusDays(29),cutoff),resource.points.map{it.date})
            val request=requireNotNull(server.takeRequest().requestUrl)
            assertEquals(ref.id,request.queryParameter("id"));assertEquals(scope,request.queryParameter("lifeSourceScope"))
        }
        for(date in listOf("2024-01-30","2024-03-01"))assertThrows(IllegalArgumentException::class.java){
            parseResourcePage(ref,reply.put("points",JSONArray().put(point(date,65))))
        }
        assertThrows(IllegalArgumentException::class.java){parseResourcePage(ref,reply.put("lifeSourceScope","a".repeat(64)))}
    }

    @Test fun standaloneVisitKeepsItsOwnSourceAndCannotBeTreatedAsATripChild() {
        val scope = "a".repeat(64)
        val visit = ResourceRef("life.standalone_visit","visit_personal",scope)
        assertEquals(visit,parseResourceRef(visit.wireJson(),scope))
        assertNull(parseResourceRef(visit.wireJson(),null))
        assertNull(parseResourceRef(visit.wireJson().put("parentId","trip_other"),scope))
        assertNull(parseResourceRef(visit.wireJson().put("kind","life.visit"),scope))
    }

    @Test fun lifeRecordsPreserveTheirExactParentAndAccountInDraftsAndRetries() {
        val scope = "a".repeat(64)
        val ref = ResourceRef("life.reservation", "booking_synthetic", scope, "trip_synthetic")
        val card = ResourceDraft(ref, "预订")
        val command = PendingCommand("cmd_synthetic", "losna", "", 1, resource = card)
        val state = SavedState(resourceDrafts = mapOf("losna" to card), pending = listOf(command))
        assertTrue(ref.isLifeRecordCard)
        assertEquals(ref, parseResourceRef(ref.wireJson(), scope))
        assertEquals(state, StateCodec.decode(StateCodec.encode(state)))
        val capabilities = setOf("chat", "nativeResources", "lifeSource", "lifeRecordCards")
        assertTrue(command.supportedBy(capabilities, true))
        for (removed in capabilities) assertFalse(command.supportedBy(capabilities - removed, true))
        assertFalse(command.copy(resource = card.copy(ref = ref.copy(lifeSourceScope = null))).supportedBy(capabilities, true))
        assertNull(parseResourceRef(ref.wireJson()))
        assertNull(parseResourceRef(ref.wireJson().apply { remove("parentId") }, scope))
        assertNull(parseResourceRef(ref.wireJson().put("parentId", ref.id), scope))
        assertNull(parseResourceRef(ref.wireJson().put("kind", "life.project"), scope))
        assertNull(parseResourceRef(ref.wireJson().put("id", "../record"), scope))
    }

    @Test fun pendingWorkflowCardsRequireTheMatchingDomainCapabilityAfterReconnection() {
        val capabilities = setOf("nativeResources", "lifeRecordCards", "lifeSource", "chat")
        for ((kind, feature) in listOf("return_case" to "lifeReturnCards","workout_plan" to "lifeTrainingCards","shopping_item" to "lifeKitchenCards")) {
            val parent = "list_weekend".takeIf { kind == "shopping_item" }
            val ref = ResourceRef("life.$kind","record_workflow","a".repeat(64),parent)
            val draft = ResourceDraft(ref, "记录")
            val command = PendingCommand("cmd_workflow", "losna", "", 1, resource = draft)
            assertFalse(command.supportedBy(capabilities,true))
            assertTrue(command.supportedBy(capabilities + feature,true))
            assertFalse(command.supportedBy(capabilities + feature - "lifeSource",true))
            assertEquals(ref,parseResourceRef(ref.wireJson(),ref.lifeSourceScope))
        }
    }

    @Test fun aBoundCardRequiresTheSameSourceInTheDetailResponse() {
        val ref = ResourceRef.weightTrend.copy(lifeSourceScope = "a".repeat(64))
        val data = page(ref).put("points", JSONArray())
        assertThrows(IllegalArgumentException::class.java) { parseResourcePage(ref, data) }
        data.put("lifeSourceScope", "b".repeat(64))
        assertThrows(IllegalArgumentException::class.java) { parseResourcePage(ref, data) }
        data.put("lifeSourceScope", ref.lifeSourceScope)
        assertEquals(ref, parseResourcePage(ref, data).ref)
        assertNull(parseResourceRef(ref.wireJson(), "invalid"))
        assertNull(parseResourceRef(ResourceRef("novel.book", "book_123").wireJson(), ref.lifeSourceScope))
    }

    @Test fun optionalResourceReadIsDiscardedAfterItsConnectionWithdrawsSupport() = runBlocking<Unit> {
        MockWebServer().use { server ->
            val started = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            val api = object : ProductApi by HttpProductApi.fixture(server.url("/")) {
                override suspend fun resource(ref: ResourceRef): ResourcePage {
                    started.complete(Unit)
                    finish.await()
                    return ResourcePage(ref, "旧测量", "", emptyList())
                }
            }
            val repo = BotRepository(api, object : StateStore {
                override fun read() = SavedState()
                override fun write(state: SavedState) = Unit
            })
            server.enqueue(json(handshake(true)))
            repo.refresh()
            val granted = requireNotNull(repo.state.value.projectDirectory)
            val read = async { runCatching { repo.readResource(granted, weight) } }
            started.await()
            server.enqueue(json(handshake(false)))
            try { repo.refresh() } finally { finish.complete(Unit) }
            assertTrue(read.await().exceptionOrNull() is IllegalStateException)
            val revoked = requireNotNull(repo.state.value.projectDirectory)
            assertThrows(IllegalStateException::class.java) { runBlocking { repo.readResource(revoked, weight) } }
        }
    }

    @Test fun resourceListUsesOpaqueCursorsAndChecksTheProjectOnEveryPage() = runBlocking<Unit> {
        val project = EcosystemProject("life", "Life", "", "", "", "近期餐食")
        val rows = JSONArray().put(JSONObject().put("title", "午餐").put("ref", data(references.first())))
        val cursor = "a+/%=x"
        fun page(next: Any) = JSONObject().put("projectId", "life").put("title", "近期餐食").put("items", rows).put("nextCursor", next)
        MockWebServer().use { server ->
            val api = HttpProductApi.fixture(server.url("/prefix/"))
            server.enqueue(json(page(cursor)))
            assertEquals(cursor, api.resourceList(project, null).nextCursor)
            val first = server.takeRequest().requestUrl!!
            assertEquals("life", first.queryParameter("projectId"))
            assertNull(first.queryParameter("cursor"))
            server.enqueue(json(page(JSONObject.NULL)))
            assertEquals(references.first(), api.resourceList(project, cursor).items.single().ref)
            assertEquals(cursor, server.takeRequest().requestUrl!!.queryParameter("cursor"))
            server.enqueue(json(page(JSONObject.NULL).put("projectId", "mdc")))
            assertThrows(IllegalArgumentException::class.java) { runBlocking { api.resourceList(project, cursor) } }
            assertThrows(IllegalArgumentException::class.java) { runBlocking { api.resourceList(project, "x".repeat(2049)) } }
            assertEquals(3, server.requestCount)
        }
    }

    @Test fun actualMealDetailAcceptsEveryDishBeyondThePreviewLimitAndKeepsMissingAndZeroDistinct() = runBlocking<Unit> {
        val meal = references.first()
        val rows = JSONArray().put(JSONObject().put("name", "未记录份量的青菜").put("detail", ""))
        repeat(98) { rows.put(JSONObject().put("name", "食".repeat(240)).put("detail", "详".repeat(600))) }
        rows.put(JSONObject().put("name", "无糖饮料").put("detail", "能量 0 kcal"))
        MockWebServer().use { server ->
            val api = HttpProductApi.fixture(server.url("/"))
            server.enqueue(json(page(meal).put("foods", rows)))
            val foods = api.resource(meal).foods
            assertEquals(100, foods.size)
            assertEquals(ResourceFood("未记录份量的青菜", ""), foods.first())
            assertEquals(ResourceFood("无糖饮料", "能量 0 kcal"), foods.last())
            assertThrows(IllegalArgumentException::class.java) { parseResourcePage(weight, page(weight).put("foods", rows)) }
            rows.put(JSONObject().put("name", "第 101 份").put("detail", ""))
            assertThrows(IllegalArgumentException::class.java) { parseResourcePage(meal, page(meal).put("foods", rows)) }
        }
    }
}
