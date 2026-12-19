package com.shadow.bot

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class HttpProductApiTest {
    @Test fun readOnlyAsideUsesBoundScopeAndRejectsMismatchedReply() = runBlocking<Unit> {
        MockWebServer().use { server ->
            val api = HttpProductApi.fixture(server.url("/"))
            val message = Message("a", "assistant", "回答", 1, projectId = "demo")
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""{"id":"a","epoch":2,"page":{"id":"s","text":"原件","offset":7,"nextOffset":9},"sources":["s"]}"""))
            val page = api.aside("losna", "host", 2, message, AsideRequest("evidence"))
            assertEquals(7, page.offset)
            assertEquals(9, page.next)
            assertEquals("原件", page.text)
            val request = server.takeRequest()
            assertTrue(request.path!!.endsWith("follow-up"))
            val body = org.json.JSONObject(request.body.readUtf8())
            assertTrue(body.getBoolean("evidence"))
            assertFalse(body.has("offset"))
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""{"id":"a","epoch":2,"page":{"id":"other","text":"无关资料"},"sources":["s"]}"""))
            assertTrue(runCatching { api.aside("losna", "host", 2, message,
                AsideRequest("evidence", sourceId = "s", offset = 0)) }.exceptionOrNull() is ApiFailure)
            assertEquals(0, org.json.JSONObject(server.takeRequest().body.readUtf8()).getInt("offset"))
            assertEquals("demo", body.getString("projectId"))
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""{"id":"a","epoch":2,"question":"为什么","text":"解释","proof":"proof"}"""))
            val first = api.aside("losna", "host", 2, message, AsideRequest(question = "为什么"))
            assertEquals("解释", first.turn?.text)
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""{"id":"other","epoch":2}"""))
            assertTrue(runCatching { api.aside("losna", "host", 2, message,
                AsideRequest(question = "再解释", history = listOf(requireNotNull(first.turn)))) }.exceptionOrNull() is ApiFailure)
        }
    }

    @Test fun workShowsPartialDeliveryAndRelatedEvidence() = runBlocking<Unit> {
        MockWebServer().use { server ->
            val api = HttpProductApi.fixture(server.url("/"))
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(
                """{"id":"w","plan":[],"runs":[],"artifacts":[],"allowedActions":[],"recovery":{"parts":{"text":"sent","attachments":"undelivered"}},"related":[{"label":"原话 · 合成委托"}]}"""))
            val detail = api.work("w", "losna")
            assertEquals(mapOf("text" to "sent", "attachments" to "undelivered"), detail.deliveryParts)
            assertEquals(listOf("原话 · 合成委托"), detail.related)
            assertTrue(detail.timeline.events.isEmpty())
            assertTrue(detail.work.nativeActivity.isEmpty())
        }
    }

    @Test fun timelineBoundsRecentEventsAndKeepsZeroValuesAndServerOrdering() = runBlocking<Unit> {
        MockWebServer().use { server ->
            val api = HttpProductApi.fixture(server.url("/"))
            val prior = (1..60).joinToString(",") { """{"at":$it,"kind":"run","label":"执行 $it"}""" }
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""
                {"id":"w","state":"waiting","outcomeStatus":"partial","plan":[],"runs":[],"artifacts":[],"allowedActions":[],
                 "nativeActivity":{"jobs":{"completed":2,"failed":-1},"other":{"running":9}},
                 "timeline":{"events":[$prior,null,{"at":-1,"label":"无效"},{"at":90,"label":null},
                   {"at":91,"kind":"pause","label":"部分完成，等待跟进","revision":2,"steps":0,"durationMs":0,
                    "files":1,"activity":{"research":{"interrupted":1},"compaction":{"running":"bad"}}},
                   {"at":91,"kind":"delivery","label":"正文已送达"}]}}
            """.trimIndent()))
            val detail = api.work("w", "losna")
            assertEquals("partial", detail.work.outcomeStatus)
            assertEquals(listOf(WorkActivity(ActivityKind.Jobs, 0, 2, 0, 0)), detail.work.nativeActivity)
            assertTrue(detail.timeline.truncated)
            val events = detail.timeline.events
            assertEquals(6L, events.first().at)
            assertEquals(WorkEvent(91, "pause", "部分完成，等待跟进", 2, 0, 0, 1,
                listOf(WorkActivity(ActivityKind.Research, 0, 0, 0, 1))), events[events.lastIndex - 1])
            assertEquals(WorkEvent(91, "delivery", "正文已送达"), events.last())
        }
    }

    @Test fun snapshotRedraftIsAnExplicitUserPermissionAndUnboundEventsKeepTheirActions() = runBlocking<Unit> {
        MockWebServer().use { server ->
            val api = HttpProductApi.fixture(server.url("/"))
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""
              {"generation":"host","cursor":1,"conversation":{"id":"c"},"entryWorks":[],
               "messages":[{"id":"1","role":"user","channel":"web","canRedraft":true,"text":"修改"},
               {"id":"2","role":"assistant","channel":"web","canRedraft":true},
               {"id":"3","role":"user","channel":"web"},{"id":"4","role":"user","channel":"qq","canRedraft":true}]}
            """.trimIndent()))
            assertEquals(listOf(true, false, false, false), api.snapshot("losna").messages.map { it.canRedraft })
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""
                {"entryId":"losna","generation":"host","epoch":1,"revision":"r","hasMore":false,
                 "items":[{"id":"c","entryId":"losna","goal":"合成事件","state":"paused","kind":"commitment",
                    "completion":"ongoing","version":1,"eventBinding":"unbound","allowedActions":["commitment.cancel"]}]}
            """.trimIndent()))
            val item = api.commitments("losna", null).items.single()
            assertEquals("unbound", item.eventBinding)
            assertEquals(setOf("commitment.cancel"), item.allowedActions)
        }
    }

    @Test fun liveStagesHaveNoMessageTextAndOldRepliesStillRender() = runBlocking {
        MockWebServer().use { server ->
            val api = HttpProductApi.fixture(server.url("/"))
            for (stage in listOf("queued", "thinking", "tool_running", "generating", "unknown")) {
                server.enqueue(MockResponse().setHeader("Content-Type","application/json").setBody(
                    """{"entryId":"losna","generation":"host","reply":{"id":"id","state":"$stage","text":"preview"}}"""))
                val reply = requireNotNull(api.live("losna").reply)
                assertEquals(if (stage == "unknown") "thinking" else stage, reply.state)
                assertEquals(if (stage == "generating") "preview" else "", reply.text)
            }
        }
    }

    @Test fun uncertainSendAcceptsOnlyAnExactPositiveReceipt() = runBlocking {
        MockWebServer().use { server ->
            val api = HttpProductApi.fixture(server.url("/"))
            val command = PendingCommand("request_123", "losna", "测试", 1)
            for (entry in listOf("other", "losna")) {
                server.enqueue(MockResponse().setResponseCode(502))
                server.enqueue(MockResponse().setHeader("Content-Type","application/json").setBody(
                    """{"entryId":"$entry","requestId":"request_123","accepted":true,"sourceId":"original"}"""))
                val result = runCatching { api.send(command, "gen") }
                if (entry == "other") assertTrue(result.isFailure) else assertEquals("original", result.getOrThrow())
                assertEquals("POST", server.takeRequest().method)
                assertTrue(server.takeRequest().path!!.endsWith("receipt?entryId=losna&requestId=request_123"))
            }
        }
    }

    @Test fun uncertainControlRequiresTheMatchingAction() = runBlocking {
        MockWebServer().use { server ->
            val api = HttpProductApi.fixture(server.url("/"))
            val command = PendingCommand("request_123", "losna", "", 1, action = "work.cancel", workId = "w", expectedVersion = 3)
            for (action in listOf("commitment.pause", "work.cancel")) {
                server.enqueue(MockResponse().setResponseCode(502))
                server.enqueue(MockResponse().setHeader("Content-Type","application/json").setBody(
                    """{"entryId":"losna","requestId":"request_123","accepted":true,"sourceId":"original","action":"$action"}"""))
                val result = runCatching { api.send(command, "gen") }
                if (action == command.action) assertEquals("original", result.getOrThrow()) else assertTrue(result.isFailure)
                assertEquals("POST", server.takeRequest().method)
                assertEquals("GET", server.takeRequest().method)
            }
        }
    }

    @Test fun snapshotCountsOnlyThisContactsPendingBrowserSessionsAndReadsReplyArtifacts() = runBlocking {
        MockWebServer().use { server ->
            val api = HttpProductApi.fixture(server.url("/"))
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""{
                "generation":"host","cursor":8,"conversation":{"id":"c"},"entryWorks":[],
                "messages":[{"id":"m","role":"assistant","text":"结果","artifactId":"artifact-test","tripConfirmation":{"code":"abcd1234ef56","until":2000000000000}}],
                "browserSessions":[{"id":"visible","entryId":"losna","state":"handoff"},
                    {"id":"visible","entryId":"losna","state":"handoff"},
                    {"id":"busy","entryId":"losna","state":"running"},
                    {"id":"other","entryId":"doll","state":"handoff"}]
            }"""))
            val snapshot = api.snapshot("losna")
            assertEquals(1, snapshot.browserHandoffCount)
            assertEquals("artifact-test", snapshot.messages.single().artifactId)
            assertEquals(TripConfirmation("abcd1234ef56", 2000000000000), snapshot.messages.single().tripConfirmation)
        }
    }

    @Test fun displaysNativeValidationErrorsWithoutShowingUpstreamOrAuthenticationBodies() = runBlocking {
        MockWebServer().use { server ->
            val api = HttpProductApi.fixture(server.url("/"))
            fun response(status: Int, type: String, body: String) {
                server.enqueue(MockResponse().setResponseCode(status).setHeader("Content-Type", type).setBody(body))
            }
            suspend fun error() = runCatching { api.handshake() }.exceptionOrNull() as ApiFailure

            response(422, "application/json", """{"error":"请填写伙伴名称。"}""")
            assertEquals("请填写伙伴名称。", error().message)
            response(401, "application/json", """{"error":"private auth diagnostic"}""")
            assertEquals("登录已过期，请重新连接。", error().message)
            response(400, "text/html", "<html>proxy diagnostics</html>")
            assertEquals("服务暂时不可用（400）。", error().message)
            response(400, "application/json", """{"error":"${"x".repeat(5000)}"}""")
            assertEquals("服务暂时不可用（400）。", error().message)
        }
    }

    @Test fun attachmentLimitIsCheckedWithBoundedReads() {
        fun source(bytes: Long) = AttachmentSource {
            object : java.io.InputStream() {
                var remaining = bytes
                override fun read() = error("whole-file read")
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    require(length <= 65536)
                    if (remaining == 0L) return -1
                    val count = minOf(remaining, length.toLong()).toInt()
                    remaining -= count
                    return count
                }
            }
        }
        assertEquals(AttachmentSource.MAX_BYTES, source(AttachmentSource.MAX_BYTES).inspect().first)
        assertThrows(IllegalArgumentException::class.java) { source(AttachmentSource.MAX_BYTES + 1).inspect() }
        assertThrows(IllegalArgumentException::class.java) { source(0).inspect() }
    }

    @Test fun conditionalBrowseKeepsLatestWatchChecksSeparateFromTheControlVersion() = runBlocking {
        MockWebServer().use { server ->
            val api = HttpProductApi.fixture(server.url("/proxy/"))
            val checks = (1..22).joinToString(",") { """{"at":$it,"status":"unavailable","failure":"timeout"}""" }
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""
                {"entryId":"losna","generation":"host","epoch":2,"revision":"new","hasMore":false,
                 "items":[{"id":"watch","entryId":"losna","goal":"看展","state":"waiting","kind":"page_watch",
                 "completion":"deliverable","version":7,"allowedActions":[],"lastSuccessAt":1,"checks":[$checks]}]}
            """.trimIndent()))
            val page = api.commitmentPage("losna", "", "ongoing", null, "previous", 50)
            val item = page.items.single()
            assertEquals("new", page.revision)
            assertEquals(7L, item.version)
            assertEquals(1L, item.lastSuccessAt)
            assertEquals(20, item.checks.size)
            assertEquals(3L, item.checks.first().at)
            assertEquals(WatchCheck(22L, "unavailable", "timeout"), item.checks.last())
        }
    }

    @Test fun commitmentsUseScopedConditionalReadAndOriginalCommandTarget() = runBlocking {
        MockWebServer().use { server ->
            val api = HttpProductApi.fixture(server.url("/proxy/"))
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""{"entryId":"losna","generation":"host","epoch":2,"revision":"rev","hasMore":true,"items":[{"id":"c","entryId":"losna","goal":"阅读目标","state":"waiting","kind":"commitment","completion":"user_judgment","version":7,"result":"第一篇完成","resultTruncated":true,"waitKind":"user_input","waitReason":"等待材料","nextCheckAt":1234,"workId":"w","allowedActions":["commitment.pause","commitment.complete"]}]}"""))
            val page = api.commitments("losna", "old")
            assertEquals("/proxy/losna/agent/api/commitments?entryId=losna&ifRevision=old", server.takeRequest().path)
            assertTrue(page.hasMore); assertEquals(1234L, page.items.single().nextCheckAt); assertTrue(page.items.single().resultTruncated)
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""{"accepted":true,"sourceId":"s"}"""))
            api.send(PendingCommand("command-one", "losna", "", 1, action = "commitment.pause", commitmentId = "c", expectedVersion = 7), "host")
            val body = org.json.JSONObject(server.takeRequest().body.readUtf8())
            assertEquals("c", body.getString("commitmentId")); assertEquals(7L, body.getLong("expectedVersion")); assertFalse(body.has("workId"))
        }
    }
    @Test fun mountsHeadersAndCommandPayloadMatchProductProtocol() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""{"accepted":true,"sourceId":"source-one"}"""))
            val api = HttpProductApi.fixture(server.url("/dsh/"))
            assertEquals("source-one", api.send(PendingCommand("command-one", "doll", "中文正文", 123), "host-one"))
            val request = server.takeRequest()
            assertEquals("/dsh/losna/agent/api/commands", request.path)
            assertEquals("1", request.getHeader("X-Losna-Request"))
            val body = org.json.JSONObject(request.body.readUtf8())
            assertEquals("doll", body.getString("entryId")); assertEquals("command-one", body.getString("id"))
            assertEquals("host-one", body.getString("generation")); assertEquals("中文正文", body.getString("text"))
        }
    }
    @Test fun loginPersistsOnlyCookieAndRedirectsAreNeverFollowed() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "https://other.example.com/")
                .setHeader("Set-Cookie", "dsh-auth-test=signed; Path=/dsh/; HttpOnly; Max-Age=3600"))
            val api = HttpProductApi.fixture(server.url("/dsh/"))
            api.login("synthetic-token")
            assertEquals(1, server.requestCount)
            assertFalse(StateCodec.encode(SavedState(api.session())).contains("synthetic-token"))
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""{"protocolVersion":1,"generation":"host","capabilities":{"chat":true},"conversations":[]}"""))
            api.handshake(); server.takeRequest()
            assertTrue(server.takeRequest().getHeader("Cookie")!!.contains("dsh-auth-test=signed"))
        }
    }
    @Test fun rejectsInsecureCredentialBearingAndUnsupportedEndpoints() = runBlocking {
        for (url in listOf("http://example.com", "https://me:secret@example.com", "https://example.com/?token=x", "https://example.com/#x")) {
            assertThrows(IllegalArgumentException::class.java) { HttpProductApi.normalizeBase(url) }
        }
        assertEquals("https://example.com/dsh/", HttpProductApi.normalizeBase("https://example.com/dsh"))
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(401).setBody("private response"))
            try { HttpProductApi.fixture(server.url("/")).handshake(); fail("must reject") }
            catch (error: ApiFailure) { assertEquals(401, error.status); assertFalse(error.message!!.contains("private response")) }
        }
    }
    @Test fun attachmentUploadAndDownloadValidateBytesAndSendOnlyReferences() = runBlocking<Unit> {
        MockWebServer().use { server ->
            val bytes = "original document".toByteArray()
            val sha = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            val value = Attachment("upload-001", "文档.pdf", "application/pdf", bytes.size.toLong(), sha, "assetv_document")
            val json = attachmentJson(value).toString()
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(json))
            val api = HttpProductApi.fixture(server.url("/dsh/"))
            assertEquals(value, api.uploadAttachment(value.id, "doll", value.name, value.mediaType, bytes))
            val upload = server.takeRequest()
            assertEquals("1", upload.getHeader("X-Losna-Request"))
            assertEquals("application/pdf", upload.getHeader("Content-Type"))
            assertEquals("doll", upload.requestUrl!!.queryParameter("entryId"))
            assertArrayEquals(bytes, upload.body.readByteArray())
            server.enqueue(MockResponse().setBody(okio.Buffer().write(bytes)))
            assertArrayEquals(bytes, api.attachmentContent(value, "doll")); server.takeRequest()
            server.enqueue(MockResponse().setBody("corrupt"))
            try { api.attachmentContent(value, "doll"); fail("must reject corrupted content") } catch (_: IllegalArgumentException) { }
            server.takeRequest()
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""{"accepted":true,"sourceId":"source"}"""))
            api.send(PendingCommand("message-file", "doll", "", 1, attachments = listOf(value)), "host")
            val command = org.json.JSONObject(server.takeRequest().body.readUtf8())
            assertEquals(value.id, command.getJSONArray("attachmentIds").getString(0))
            assertFalse(command.has("attachments")); assertFalse(command.toString().contains("assetv_document"))
        }
    }

    @Test fun artifactDownloadChecksSizeDigestAndRejectsWithdrawal() = runBlocking<Unit> {
        MockWebServer().use { server ->
            val api = HttpProductApi.fixture(server.url("/dsh/"))
            val empty = Artifact("empty-file", "empty.txt", 0, "text/plain", true,
                "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", true)
            server.enqueue(MockResponse().setBody("")); assertArrayEquals(byteArrayOf(), api.artifactContent(empty, "losna"))
            assertEquals("/dsh/losna/agent/api/artifact-content/empty-file?entryId=losna", server.takeRequest().path)
            server.enqueue(MockResponse().setBody("unexpected"))
            try { api.artifactContent(empty, "losna"); fail("oversized content") } catch (_: IllegalArgumentException) { }
            server.takeRequest(); server.enqueue(MockResponse().setResponseCode(404))
            try { api.artifactContent(empty, "losna"); fail("withdrawn") } catch (error: ApiFailure) { assertEquals(404, error.status) }
        }
    }
    @Test fun chunkedArtifactMustFillTheDeclaredSizeExactlyAndMatchItsDigest() = runBlocking<Unit> {
        MockWebServer().use { server ->
            val api = HttpProductApi.fixture(server.url("/dsh/"))
            val text = "abc".repeat(10_000)
            val bytes = text.toByteArray()
            val hash = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            val file = Artifact("report", "report.txt", bytes.size.toLong(), "text/plain", true, hash, true)
            server.enqueue(MockResponse().setChunkedBody(text, 379))
            assertArrayEquals(bytes, api.artifactContent(file, "losna"))
            for (body in listOf(text.dropLast(1), text + "x", text.dropLast(1) + "x")) {
                server.enqueue(MockResponse().setChunkedBody(body, 379))
                try { api.artifactContent(file, "losna"); fail("mismatched file") }
                catch (_: IllegalArgumentException) { }
            }
        }
    }

    @Test fun contextEncodesAnchorAndDirectionWithoutChangingMessageIdentity() = runBlocking<Unit> {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""{"generation":"host","entryId":"doll","epoch":7,"anchor":{"id":"a+/中文","role":"user"},"before":null,"after":"next","items":[{"id":"a+/中文","role":"user","text":"上下文","at":3}]}"""))
            val page = HttpProductApi.fixture(server.url("/dsh/")).messageContext("doll", MessageRef("a+/中文", "user"), 7, before = "opaque+/=", limit = 5)
            val request = server.takeRequest(); val url = request.requestUrl!!
            assertEquals("/dsh/losna/agent/api/message-context", url.encodedPath)
            assertEquals("a+/中文", url.queryParameter("id")); assertEquals("opaque+/=", url.queryParameter("before"))
            assertNull(url.queryParameter("after")); assertEquals("7", url.queryParameter("epoch")); assertEquals("5", url.queryParameter("limit"))
            assertEquals(page.anchor.id, page.items.single().id); assertEquals("next", page.after); assertNull(page.before)
        }
    }

    @Test fun workPagePreservesLiteralSearchCursorAndProxyPrefix() = runBlocking<Unit> {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""{"generation":"host","entryId":"doll","epoch":7,"query":"报告 + 100% _","status":"ended","revision":"r1","items":[{"id":"old","entryId":"doll","goal":"old report","state":"completed","match":"报告 + 100% _","version":4}],"next":null,"total":1}"""))
            val page = HttpProductApi.fixture(server.url("/dsh/")).workPage("doll", query = "报告 + 100% _", status = "ended", before = "opaque+/=", limit = 17)
            val url = server.takeRequest().requestUrl!!
            assertEquals("/dsh/losna/agent/api/work-page", url.encodedPath)
            assertEquals("报告 + 100% _", url.queryParameter("query")); assertEquals("ended", url.queryParameter("status"))
            assertEquals("opaque+/=", url.queryParameter("before")); assertEquals("17", url.queryParameter("limit"))
            assertEquals(1, page.total); assertEquals(4L, page.items.single().version); assertEquals(page.query, page.items.single().match)
        }
    }

    @Test fun growthDecodesConditionalMetadataAndLegacyProjectionWithoutGuessingMaturity() = runBlocking<Unit> {
        MockWebServer().use { server ->
            val body = """{"entryId":"doll","persona":{"id":"warm","name":"合成人格"},"habits":[{"text":"简短回复","quote":"今天短点","scope":"day"}],"views":[{"topic":"阅读","text":"合成看法","maturity":"developing","evidenceQuote":"合成摘录","sourceTitle":"材料"}]}"""
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(body))
            val api = HttpProductApi.fixture(server.url("/dsh/")); val page = api.growth("doll")
            assertEquals("/dsh/losna/agent/api/growth?entryId=doll", server.takeRequest().path)
            assertNull(page.revision); assertNull(page.epoch); assertEquals("day", page.habits.single().scope)
            assertEquals("developing", page.views.single().maturity)
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""{"entryId":"doll","persona":{"id":"warm","name":"合成人格"},"habits":[],"views":[],"generation":"host","epoch":9,"revision":"r1","unchanged":true}"""))
            val unchanged = api.growth("doll", "r1")
            assertEquals("r1", server.takeRequest().requestUrl!!.queryParameter("ifRevision"))
            assertEquals(9L, unchanged.epoch); assertTrue(unchanged.unchanged)
        }
    }

    @Test fun nativeBearerAppliesToJsonAndFilesWithoutRedirectOrWriteReplay() = runBlocking<Unit> {
        MockWebServer().use { server ->
            var calls = 0
            val api = HttpProductApi.fixture(server.url("/dsh/"), BearerTokens { calls++; "synthetic-access" })
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setHeader("Set-Cookie", "must-not-mix=one; Path=/").setBody("""{"issuer":"https://auth.example.com","sub":"owner"}"""))
            assertEquals("owner", api.nativeIdentity().getString("sub"))
            val first = server.takeRequest(); assertEquals("Bearer synthetic-access", first.getHeader("Authorization")); assertNull(first.getHeader("Cookie"))
            server.enqueue(MockResponse().setResponseCode(401))
            try { api.send(PendingCommand("stable-id", "losna", "hello", 1), "host"); fail() } catch (error: ApiFailure) { assertEquals(401, error.status) }
            val write = server.takeRequest(); assertEquals("Bearer synthetic-access", write.getHeader("Authorization")); assertNull(write.getHeader("Cookie"))
            assertEquals(2, server.requestCount)
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "https://other.example.com/"))
            val artifact = Artifact("empty", "empty.txt", 0, "text/plain", true, "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", true)
            try { api.artifactContent(artifact, "losna"); fail() } catch (error: ApiFailure) { assertEquals(302, error.status) }
            assertEquals("Bearer synthetic-access", server.takeRequest().getHeader("Authorization")); assertEquals(3, server.requestCount); assertEquals(3, calls)
        }
    }

}
