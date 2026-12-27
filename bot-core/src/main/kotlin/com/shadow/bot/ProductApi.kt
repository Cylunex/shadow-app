package com.shadow.bot

import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

private suspend fun <T> okhttp3.Call.readResponse(read: (okhttp3.Response) -> T): T =
    kotlinx.coroutines.suspendCancellableCoroutine { result ->
        result.invokeOnCancellation { cancel() }
        enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: IOException) {
                result.resumeWith(Result.failure(e))
            }
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                response.use {
                    if (result.isActive) result.resumeWith(runCatching { read(it) })
                }
            }
        })
    }

class ApiFailure(val status: Int, message: String, val accountDenied: Boolean = false) : IOException(message)
interface ProductApi {
    suspend fun novelContents(book: ResourceRef, version: String?, offset: Int): NovelContents =
        throw ApiFailure(404, "当前服务尚未提供小说阅读。")
    suspend fun novelText(book: ResourceRef, version: String, chapter: String, part: Int, hash: String?): NovelText =
        throw ApiFailure(404, "当前服务尚未提供小说阅读。")
    suspend fun lifeSource(): String = throw ApiFailure(404, "当前服务未提供生活数据来源。")
    suspend fun projectActivity(directory: ProjectDirectory, project: EcosystemProject): ProjectActivity =
        throw ApiFailure(404, "当前服务尚未开放项目活动。")
    suspend fun resourceList(project: EcosystemProject, cursor: String?): ResourceListPage = throw ApiFailure(404, "当前服务尚未开放记录列表。")
    suspend fun resource(ref: ResourceRef): ResourcePage = throw ApiFailure(404, "当前服务尚未开放原生记录。")
    suspend fun projectPreview(project: EcosystemProject): ProjectPreview = throw ApiFailure(404, "当前服务尚未开放项目预览。")
    suspend fun enrollDevice(name: String): DeviceGrant = throw ApiFailure(503, "设备会话尚未启用。")
    suspend fun devices(): List<BotDevice> = throw ApiFailure(503, "设备会话尚未启用。")
    suspend fun revokeDevice(device: BotDevice) { throw ApiFailure(503, "设备会话尚未启用。") }
    suspend fun pushConfig(): PushConfig = throw ApiFailure(503, "实时通知尚未启用。")
    suspend fun configurePush(subscription: PushSubscription?, version: Long) { throw ApiFailure(503, "实时通知尚未启用。") }
    suspend fun playback(entryId: String): Playback = throw ApiFailure(503, "伙伴音色尚未启用。")
    suspend fun playbackCommand(state: Playback, action: String, messageId: String = state.messageId, positionMs: Int = state.positionMs, id: String = java.util.UUID.randomUUID().toString()): Playback = throw ApiFailure(503, "伙伴音色尚未启用。")
    suspend fun playbackAudio(state: Playback): ByteArray = throw ApiFailure(503, "伙伴音色尚未启用。")
    suspend fun browserSessions(entryId: String): BrowserSessions = throw ApiFailure(503, "当前服务尚未开放手机浏览器接手。")
    suspend fun browser(entryId: String, generation: String, sessionId: String, version: Long, action: String,
        commandId: String? = null, ref: String? = null, text: String? = null): BrowserView = throw ApiFailure(503, "浏览器接手暂不可用。")
    suspend fun commitmentPage(entryId: String, query: String = "", status: String = "", before: String? = null, ifRevision: String? = null, limit: Int = 50): CommitmentPage =
        throw ApiFailure(503, "当前服务尚未开放持续事项检索。")
    suspend fun commitments(entryId: String, ifRevision: String? = null): CommitmentPage = throw ApiFailure(503, "当前服务尚未开放持续事项管理。")
    suspend fun agenda(entryId: String): AgendaPage = throw ApiFailure(503, "当前服务尚未开放今日安排。")
    suspend fun growth(entryId: String, ifRevision: String? = null): GrowthPage = throw ApiFailure(503, "当前服务尚未开放成长手记。")
    suspend fun workPage(entryId: String, query: String = "", status: String = "", before: String? = null, ifRevision: String? = null, limit: Int = 50): WorkPage =
        throw ApiFailure(503, "当前服务尚未开放事项检索。")
    suspend fun messageContext(entryId: String, anchor: MessageRef, epoch: Long, before: String? = null, after: String? = null, limit: Int = 30): MessageContextPage = throw ApiFailure(503, "当前服务尚未开放消息定位。")
    suspend fun uploadAttachmentSource(id: String, entryId: String, name: String, mediaType: String, source: AttachmentSource): Attachment =
        uploadAttachment(id, entryId, name, mediaType, source.open().use(::readAttachmentBytes))
    suspend fun uploadAttachment(id: String, entryId: String, name: String, mediaType: String, bytes: ByteArray): Attachment = throw ApiFailure(503, "附件上传暂不可用。")
    suspend fun copyAttachment(attachment: Attachment, entryId: String, target: java.io.OutputStream) {
        target.write(attachmentContent(attachment, entryId))
    }
    suspend fun attachmentContent(attachment: Attachment, entryId: String): ByteArray = throw ApiFailure(503, "附件暂不可用。")
    suspend fun live(entryId: String): LiveReplyState = throw ApiFailure(503, "当前服务尚未开放生成预览。")
    suspend fun history(entryId: String, before: String? = null, query: String = ""): MessagePage = throw ApiFailure(503, "当前服务尚未开放历史检索。")
    suspend fun artifactContent(artifact: Artifact, entryId: String): ByteArray = throw ApiFailure(503, "当前服务尚未开放成果下载。")
    suspend fun createRole(id: String, name: String): String
    suspend fun inbox(): Inbox
    suspend fun aside(entryId: String, generation: String, epoch: Long, message: Message, query: AsideRequest): AsideResponse =
        throw ApiFailure(503, "当前服务尚未开放只读追问。")
    suspend fun work(id: String, entryId: String): WorkDetail
    suspend fun artifact(id: String, entryId: String): ArtifactText
    suspend fun handshake(): Handshake
    suspend fun snapshot(entryId: String): Snapshot
    suspend fun events(after: Long): Events
    suspend fun reviewWork(work: Work, generation: String, epoch: Long): String =
        throw ApiFailure(409, "当前服务不支持只读复核。")
    suspend fun temporary(entry: String, generation: String, question: String, item: ChatMaterial): String =
        throw ApiFailure(409, "当前服务不支持临时材料。")
    suspend fun send(message: PendingCommand, generation: String): String
    suspend fun personas(entryId: String): PersonaSettings
    suspend fun savePersona(settings: PersonaSettings): PersonaSettings
    suspend fun saveContact(role: BotRole, archived: Boolean) { throw ApiFailure(503, "当前服务尚未开放联系人归档。") }
    suspend fun memory(id: String): MemoryDetail = throw ApiFailure(503, "当前服务尚未开放记忆详情。")
    suspend fun memories(): List<MemoryItem>
    suspend fun memoryPage(query: String = "", kind: String = "", before: String? = null, ifRevision: String? = null, limit: Int = 50): MemoryPage =
        throw ApiFailure(503, "当前服务尚未开放记忆检索。")
}

fun interface BearerTokens { suspend fun token(): String }

class HttpProductApi private constructor(private val base: HttpUrl, cookies: List<String>, private val bearer: BearerTokens? = null,
    private val gateway: GatewayAccess? = null) : ProductApi {
    private val connectionId = java.util.UUID.randomUUID().toString()
    private val apiRoot = if (gateway != null) base else requireNotNull(base.resolve("losna/agent/api/"))
    private val jar = object : CookieJar {
        val values = cookies.mapNotNull { Cookie.parse(base, it) }.toMutableList()
        override fun loadForRequest(url: HttpUrl): List<Cookie> = synchronized(values) {
            values.filter { it.matches(url) && it.expiresAt > System.currentTimeMillis() }
        }
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = synchronized(values) {
            for (cookie in cookies) {
                values.removeAll { it.name == cookie.name && it.domain == cookie.domain && it.path == cookie.path }
                values.add(cookie)
            }
        }
    }
    // Never forward credentials to redirect destinations or silently retry a POST.
    private val client = OkHttpClient.Builder().cookieJar(if (bearer == null) jar else CookieJar.NO_COOKIES).followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).connectTimeout(15, TimeUnit.SECONDS).callTimeout(30, TimeUnit.SECONDS).build()
    private suspend fun authorized(request: Request): Request {
        val tokens = bearer ?: return request
        val url = request.url
        require(url.scheme == apiRoot.scheme && url.host == apiRoot.host && url.port == apiRoot.port &&
            url.encodedPath.startsWith(apiRoot.encodedPath)) { "请求超出当前服务范围。" }
        val token = tokens.token()
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        return request.newBuilder().header("Authorization", "Bearer $token").removeHeader("Cookie").build()
    }
    private fun endpoint(path: String) = requireNotNull(apiRoot.resolve(path))
    private suspend fun request(path: String, body: JSONObject? = null, timeout: Long = 30): JSONObject = withContext(Dispatchers.IO) {
        val builder = Request.Builder().url(endpoint(path)).header("Accept", "application/json")
        if (body != null) builder.header("X-Losna-Request", "1").post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        client.newBuilder().callTimeout(timeout, TimeUnit.SECONDS).readTimeout(timeout, TimeUnit.SECONDS).build().newCall(authorized(builder.build())).readResponse { response ->
            if (!response.isSuccessful) throw ApiFailure(response.code, productError(response) ?: when (response.code) {
                401 -> "登录已过期，请重新连接。"
                403 -> "服务拒绝了当前请求，请检查入口配置。"
                404 -> "内容已不可用，可能已被移除或遗忘。"
                409 -> when {
                    path.startsWith("speech") -> "播放已转移或更新，请重新读取。"
                    path.startsWith("auth/devices") -> "设备状态已更新或数量已达上限，请刷新设备列表。"
                    path == "push" -> "通知登记已更新，请重新连接推送服务。"
                    else -> "事项已更新。请查看最新状态，再决定是否提交新的操作；原记录不会自动覆盖新版本。"
                }
                415 -> "此成果暂不支持文本预览。"
                413 -> if (path == "speech") "这段回复较长，请使用手机朗读。" else "消息过长，请缩短后发送。"
                else -> "服务暂时不可用（${response.code}）。"
            })
            if (response.body?.contentType()?.subtype != "json") throw IOException("地址未返回助手数据，请检查服务地址与路径。")
            val jsonBody = requireNotNull(response.body)
            val limit = when {
                path.startsWith("project-activity?") -> 384 * 1024L
                path.startsWith("resource?") -> 640 * 1024L // A meal can contain 100 foods with names and nutrition.
                path.startsWith("project-preview/") || path.startsWith("resource-list?") -> 64 * 1024L
                else -> null
            }
            if (limit != null) require(!jsonBody.source().request(limit + 1)) { "项目数据超出读取范围。" }
            JSONObject(jsonBody.string())
        }
    }
    private fun productError(response: okhttp3.Response): String? {
        if (gateway != null || response.code !in setOf(400, 404, 409, 422) ||
            response.body?.contentType()?.subtype != "json") return null
        return runCatching {
            val body = response.peekBody(4097).string().takeIf { it.length <= 4096 } ?: return null
            (JSONObject(body).opt("error") as? String)?.trim()?.takeIf { message ->
                message.length in 1..240 && message.none { it.isISOControl() }
            }
        }.getOrNull()
    }
    override suspend fun enrollDevice(name: String): DeviceGrant = request("auth/devices", JSONObject().put("name", name)).let { DeviceGrant(it.getString("id"), it.getString("token"), it.getLong("expiresAt")) }
    override suspend fun devices(): List<BotDevice> = request("auth/devices").getJSONArray("items").objects().map(::parseDevice)
    override suspend fun revokeDevice(device: BotDevice) { request("auth/devices/revoke", JSONObject().put("id", device.id).put("revision", device.revision)) }
    override suspend fun pushConfig(): PushConfig = request("push/config").let { PushConfig(it.getBoolean("enabled"), it.string("vapid").takeIf(String::isNotEmpty)) }
    override suspend fun configurePush(subscription: PushSubscription?, version: Long) {
        request("push", JSONObject().put("enabled", subscription != null).put("version", version).apply { subscription?.let {
            put("endpoint", it.endpoint); put("keys", JSONObject().put("p256dh", it.publicKey).put("auth", it.auth))
        } })
    }
    override suspend fun playback(entryId: String) = parsePlayback(request("speech?entryId=${encode(entryId)}", timeout = 5))
    override suspend fun playbackCommand(state: Playback, action: String, messageId: String, positionMs: Int, id: String) = parsePlayback(request("speech",
        JSONObject().put("entryId", state.entryId).put("generation", state.generation).put("revision", state.revision).put("id", id).put("action", action).put("messageId", messageId).put("positionMs", positionMs), timeout = if (action == "play") 70 else 5))
    override suspend fun playbackAudio(state: Playback): ByteArray = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(endpoint("speech/audio?entryId=${encode(state.entryId)}&audioId=${encode(state.audioId)}&revision=${state.revision}")).build()
        client.newBuilder().callTimeout(5, TimeUnit.SECONDS).build().newCall(authorized(request)).readResponse { response ->
            if (!response.isSuccessful) throw ApiFailure(response.code, "播放已转移或过期，请重新读取。")
            val body = requireNotNull(response.body)
            require(body.contentLength() in 100..5 * 1024 * 1024 && body.contentType()?.toString() == "audio/mpeg")
            val bytes = body.byteStream().use { it.readNBytes(5 * 1024 * 1024 + 1) }
            require(bytes.size <= 5 * 1024 * 1024 && sha256(bytes) == response.header("x-shadow-sha256"))
            bytes
        }
    }
    suspend fun nativeLoginConfig(): JSONObject = request("auth/native/config")
    suspend fun nativeIdentity(): JSONObject = request("auth/me")
    override suspend fun createRole(id: String, name: String): String = request("roles", JSONObject().put("id", id).put("name", name)).getString("entryId")
    override suspend fun browserSessions(entryId: String): BrowserSessions {
        val row = request("browser-sessions?entryId=${encode(entryId)}")
        return BrowserSessions(row.getString("entryId"), row.getString("generation"), row.getLong("epoch"), row.getJSONArray("items").objects().map {
            check(it.getString("state") == "handoff")
            BrowserSession(it.getString("id"), it.getString("workId"), it.getString("entryId"), it.getLong("version"), it.string("goal"))
        })
    }
    override suspend fun browser(entryId: String, generation: String, sessionId: String, version: Long, action: String,
        commandId: String?, ref: String?, text: String?): BrowserView {
        val row = request("browser/${encode(sessionId)}", JSONObject().put("entryId", entryId).put("generation", generation)
            .put("expectedVersion", version).put("action", action).put("commandId", commandId).put("ref", ref).put("text", text))
        return BrowserView(row.getString("sessionId"), row.getString("workId"), row.getString("entryId"), row.getString("generation"), row.getLong("epoch"),
            if (row.has("version")) row.getLong("version") else null, row.getString("state"), row.string("title"), row.string("text"), row.string("screenshot"),
            (row.optJSONArray("controls") ?: JSONArray()).objects().map { BrowserControl(it.getString("ref"), it.string("label"), it.getString("tag"), it.string("type"), it.optBoolean("fillable"), it.optBoolean("disabled")) })
    }
    override suspend fun commitments(entryId: String, ifRevision: String?): CommitmentPage {
        val row = request("commitments?entryId=${encode(entryId)}" + (ifRevision?.let { "&ifRevision=${encode(it)}" } ?: ""))
        return parseCommitments(row)
    }
    override suspend fun commitmentPage(entryId: String, query: String, status: String, before: String?, ifRevision: String?, limit: Int): CommitmentPage =
        parseCommitments(request("commitment-page?entryId=${encode(entryId)}&query=${encode(query)}&status=${encode(status)}&limit=$limit" +
            (before?.let { "&before=${encode(it)}" } ?: "") + (ifRevision?.let { "&ifRevision=${encode(it)}" } ?: "")))
    private fun parseCommitments(row: JSONObject): CommitmentPage {
        return CommitmentPage(row.getString("entryId"), row.getString("generation"), row.getLong("epoch"), row.getString("revision"),
            row.getJSONArray("items").objects().map { item ->
                val actions = item.getJSONArray("allowedActions")
                Commitment(item.getString("id"), item.getString("entryId"), item.getString("goal"), item.getString("state"), item.getString("kind"),
                    item.getString("completion"), item.getLong("version"), item.string("result"), item.optBoolean("resultTruncated"),
                    item.string("waitKind"), item.string("waitReason"), if (item.has("nextCheckAt") && !item.isNull("nextCheckAt")) item.getLong("nextCheckAt") else null,
                    item.string("workId").takeIf(String::isNotEmpty), (0 until actions.length()).map(actions::getString).toSet(), item.string("match"),
                    checks = item.optJSONArray("checks")?.let { rows ->
                        (maxOf(0, rows.length() - 20) until rows.length()).mapNotNull { index ->
                            val check = rows.optJSONObject(index) ?: return@mapNotNull null
                            val at = check.optLong("at")
                            if (at > 0) WatchCheck(at, check.string("status"), check.string("failure")) else null
                        }
                    }.orEmpty(), lastSuccessAt = item.optLong("lastSuccessAt").takeIf { it > 0 },
                    eventBinding = item.string("eventBinding"))
            }, row.getBoolean("hasMore"), row.optBoolean("unchanged"), row.string("query"), row.string("status"), row.string("next").takeIf(String::isNotEmpty), row.optInt("total", row.getJSONArray("items").length()))
    }
    override suspend fun agenda(entryId: String): AgendaPage {
        val row = request("agenda?entryId=${encode(entryId)}")
        require(row.getString("entryId") == entryId && row.getString("timeZone") == AgendaPage.zone.id)
        val rows = row.getJSONArray("items")
        require(rows.length() <= 20)
        val items = List(rows.length()) { index ->
            val item = rows.getJSONObject(index)
            val kind = when (item.getString("kind")) {
                "reminder" -> AgendaKind.Reminder
                "commitment" -> AgendaKind.Commitment
                else -> throw IllegalArgumentException("无法识别这条安排。")
            }
            AgendaItem(item.getString("id"), kind, item.getString("title"), item.getLong("nextAt"))
        }
        return AgendaPage(entryId, java.time.LocalDate.parse(row.getString("date")), items, row.getBoolean("hasMore"))
    }
    override suspend fun growth(entryId: String, ifRevision: String?): GrowthPage {
        val row = request("growth?entryId=${encode(entryId)}" + (ifRevision?.let { "&ifRevision=${encode(it)}" } ?: ""))
        val persona = row.getJSONObject("persona")
        return GrowthPage(row.getString("entryId"), persona.getString("id"), persona.getString("name"),
            row.getJSONArray("habits").objects().map { GrowthHabit(it.getString("text"), it.string("quote"), it.string("scope")) },
            row.getJSONArray("views").objects().map { GrowthView(it.getString("topic"), it.getString("text"), it.string("maturity"), it.string("evidenceQuote"), it.string("sourceTitle"), it.string("previousText").take(4000)) },
            row.string("generation").takeIf(String::isNotEmpty), if (row.has("epoch")) row.getLong("epoch") else null,
            row.string("revision").takeIf(String::isNotEmpty), row.optBoolean("unchanged"))
    }
    override suspend fun novelContents(book: ResourceRef, version: String?, offset: Int): NovelContents {
        require(book.kind == "novel.book" && offset >= 0 && (version == null || novelIdPattern.matches(version)) && (offset == 0 || version != null))
        val path = "novel/contents?work=${encode(book.id)}&offset=$offset" + version?.let { "&version=${encode(it)}" }.orEmpty()
        return parseNovelContents(book, version, offset, request(path))
    }
    override suspend fun novelText(book: ResourceRef, version: String, chapter: String, part: Int, hash: String?): NovelText {
        require(book.kind == "novel.book" && novelIdPattern.matches(version) && novelIdPattern.matches(chapter) && part >= 0 &&
            (hash == null || hash.matches(Regex("[a-f0-9]{64}"))) && (part == 0 || hash != null))
        val path = "novel/chapter?work=${encode(book.id)}&version=${encode(version)}&chapter=${encode(chapter)}&part=$part" +
            hash?.let { "&hash=$it" }.orEmpty()
        return parseNovelText(book, version, chapter, part, hash, request(path))
    }

    override suspend fun lifeSource(): String = request("project-source/life").getString("scope").also {
        require(it.matches(Regex("[0-9a-f]{64}"))) { "生活数据来源无效。" }
    }

    override suspend fun projectActivity(directory: ProjectDirectory, project: EcosystemProject): ProjectActivity =
        parseProjectActivity(directory, project, request("project-activity?projectId=${encode(project.id)}"))

    override suspend fun resourceList(project: EcosystemProject, cursor: String?): ResourceListPage {
        cursor?.let(::requireResourceCursor)
        val path = "resource-list?projectId=${encode(project.id)}" + cursor?.let { "&cursor=${encode(it)}" }.orEmpty()
        return parseResourceList(project, request(path))
    }

    override suspend fun resource(ref: ResourceRef): ResourcePage {
        require(ref.weightThrough == null || ref.lifeSourceScope != null) { "体重趋势卡缺少生活账号来源。" }
        return parseResourcePage(ref, request("resource?kind=${encode(ref.kind)}&id=${encode(ref.id)}" +
            ref.lifeSourceScope?.let { "&lifeSourceScope=$it" }.orEmpty() + ref.parentId?.let { "&parentId=${encode(it)}" }.orEmpty()))
    }

    override suspend fun projectPreview(project: EcosystemProject): ProjectPreview {
        requireNotNull(project.preview) { "项目未提供数据预览。" }
        return parseProjectPreview(project, request("project-preview/${project.id}"))
    }
    override suspend fun handshake(): Handshake = parseHandshake(request("handshake"))
    private fun gatewayAccount(row: JSONObject): String? {
        if (row.isNull("accountId")) return null
        val account = row.get("accountId")
        if (account !is String || account.isBlank() || account.length > 256) throw ApiFailure(403, "网关账号标识无效，请重新连接。")
        return account
    }
    private fun parseHandshake(row: JSONObject): Handshake {
        require(row.getInt("protocolVersion") == 1) { "服务协议不兼容，请更新客户端。" }
        if (gateway?.accountId != null && gateway.accountId != gatewayAccount(row)) throw ApiFailure(403, "网关账号已变化，请重新连接。")
        val capabilities = row.getJSONObject("capabilities")
        val enabled = capabilities.keys().asSequence().filter { capabilities.optBoolean(it) }.toMutableSet()
        if (gateway != null && "work" !in enabled) enabled.removeAll(setOf("workDetails", "workBrowse", "workTimeline", "artifactText", "artifactDownload"))
        if (gateway != null && "memories" !in enabled) enabled.removeAll(setOf("memoryActions", "memoryBrowse"))
        return Handshake(row.getString("generation"), row.getJSONArray("conversations").objects().map {
            BotRole(it.getString("entryId"), it.getString("id"), it.getString("name"), it.string("personaId"), archived = it.optBoolean("archived"), contactVersion = it.optLong("contactVersion"))
        }, enabled, row.optLong("memoryEpoch"), parseProjects(row.optJSONArray("projects")))
    }
    override suspend fun snapshot(entryId: String): Snapshot {
        val row = request("snapshot?entryId=${encode(entryId)}")
        val sessions = row.optJSONArray("browserSessions") ?: JSONArray()
        val handoffs = (0 until sessions.length()).mapNotNull(sessions::optJSONObject)
            .filter { it.optString("state") == "handoff" && it.optString("entryId") == entryId }
            .mapNotNull { it.string("id").takeIf(String::isNotBlank) }.distinct().size
        return Snapshot(row.getString("generation"), row.getJSONObject("conversation").getString("id"),
            row.getJSONArray("messages").objects().map(::parseMessage),
            (row.optJSONArray("entryWorks") ?: row.getJSONArray("works")).objects().map(::parseWork), row.getLong("cursor"), row.string("historyCursor").takeIf(String::isNotEmpty), row.optLong("memoryEpoch"), handoffs)
    }
    override suspend fun live(entryId: String): LiveReplyState = request("live?entryId=${encode(entryId)}").let { row ->
        LiveReplyState(row.getString("generation"), row.getString("entryId"), row.optJSONObject("reply")?.let {
            val stage = when (val value = it.string("state")) {
                "", "generating" -> "generating"
                "queued", "tool_running" -> value
                else -> "thinking"
            }
            LiveReply(it.getString("id"), if (stage == "generating") it.getString("text") else "", stage)
        })
    }
    private fun parseMessage(it: JSONObject) = Message(it.getString("id"), it.getString("role"), it.string("text"), it.optLong("at"), it.string("personaName"), it.string("state"),
        (it.optJSONArray("attachments") ?: JSONArray()).objects().map(::parseAttachment), parseResourceRef(it.optJSONObject("resourceRef"), it.opt("lifeSourceScope")),
        it.string("resourceTitle").take(160), it.string("artifactId").takeIf { id -> id.length in 1..256 },
        it.optJSONObject("tripConfirmation")?.takeIf { _ -> it.getString("role") == "assistant" }?.let { preview ->
            val code = preview.string("code")
            val until = preview.optLong("until")
            if (code.matches(Regex("[a-f0-9]{12}")) && until > 0) TripConfirmation(code, until) else null
        }, it.string("projectId").takeIf(String::isNotBlank),
        version = if (it.has("version")) it.getLong("version") else null, canRedraft = it.opt("canRedraft") == true && it.string("role") == "user" && it.string("channel") == "web")
    override suspend fun history(entryId: String, before: String?, query: String): MessagePage {
        val row = request("history?entryId=${encode(entryId)}&query=${encode(query)}" + (before?.let { "&before=${encode(it)}" } ?: ""))
        return MessagePage(row.getString("generation"), row.getString("entryId"), row.getLong("epoch"), row.getString("query"),
            row.getJSONArray("items").objects().map(::parseMessage), row.string("next").takeIf(String::isNotEmpty))
    }
    override suspend fun messageContext(entryId: String, anchor: MessageRef, epoch: Long, before: String?, after: String?, limit: Int): MessageContextPage {
        val row = request("message-context?entryId=${encode(entryId)}&id=${encode(anchor.id)}&role=${encode(anchor.role)}&epoch=$epoch&limit=$limit" +
            (before?.let { "&before=${encode(it)}" } ?: "") + (after?.let { "&after=${encode(it)}" } ?: ""))
        val ref = row.getJSONObject("anchor")
        return MessageContextPage(row.getString("generation"), row.getString("entryId"), row.getLong("epoch"), MessageRef(ref.getString("id"), ref.getString("role")),
            row.getJSONArray("items").objects().map(::parseMessage), row.string("before").takeIf(String::isNotEmpty), row.string("after").takeIf(String::isNotEmpty))
    }
    override suspend fun artifactContent(artifact: Artifact, entryId: String): ByteArray = withContext(Dispatchers.IO) {
        require(artifact.downloadable && artifact.size in 0..20L * 1024 * 1024 && Regex("[a-f0-9]{64}").matches(artifact.sha256))
        val request = Request.Builder().url(endpoint("artifact-content/${encode(artifact.id)}?entryId=${encode(entryId)}")).build()
        client.newCall(authorized(request)).readResponse { response ->
            if (!response.isSuccessful) throw ApiFailure(response.code, "成果暂不可用，请返回事项刷新。")
            val bytes = ByteArray(artifact.size.toInt())
            response.body!!.byteStream().use { input ->
                var offset = 0
                while (offset < bytes.size) {
                    val count = input.read(bytes, offset, bytes.size - offset)
                    require(count > 0) { "成果大小不匹配。" }
                    offset += count
                }
                require(input.read() == -1) { "成果大小不匹配。" }
            }
            require(sha256(bytes) == artifact.sha256) { "成果校验失败，请重试。" }
            bytes
        }
    }
    override suspend fun events(after: Long): Events = request("events?after=$after").let {
        Events(it.getString("generation"), it.getLong("cursor"), it.getJSONArray("items").length() > 0, it.optBoolean("resetRequired"), it.optBoolean("hasMore"))
    }
    override suspend fun reviewWork(work: Work, generation: String, epoch: Long): String {
        val result = request("follow-up", JSONObject().put("entryId", work.entryId).put("generation", generation)
            .put("reviewWorkId", work.id).put("version", work.version).put("epoch", epoch), timeout = 40)
        require(result.getString("generation") == generation && result.getLong("epoch") == epoch)
        return result.getString("text")
    }
    override suspend fun temporary(entry: String, generation: String, question: String, item: ChatMaterial): String {
        val result = request("follow-up", JSONObject().put("entryId", entry).put("generation", generation)
            .put("question", question).put("material", item.json()), timeout = 40)
        require(result.getString("generation") == generation && result.getLong("epoch") == item.epoch)
        return result.getString("text")
    }
    override suspend fun send(message: PendingCommand, generation: String): String {
        val body = JSONObject().put("id", message.id).put("generation", generation).put("action", message.action).put("entryId", message.entryId)
        if (message.action !in setOf("work.cancel", "work.confirm")) body.put("text", message.text)
        message.sourceToForget?.let { body.put("sourceToForget", it) }
        message.material?.let { body.put("material", it.json()) }
        message.workId?.let { body.put("workId", it).put("expectedVersion", message.expectedVersion) }
        message.commitmentId?.let { body.put("commitmentId", it).put("expectedVersion", message.expectedVersion) }
        message.memoryId?.let { body.put("memoryId", it).put("expectedVersion", message.expectedVersion) }
        if (message.attachments.isNotEmpty()) body.put("attachmentIds", JSONArray(message.attachments.map { it.id }))
        message.resource?.let { body.put("resourceRef", it.ref.wireJson()).put("lifeSourceScope", it.ref.lifeSourceScope) }
        val result = try {
            request("commands", body)
        } catch (error: IOException) {
            if (error is ApiFailure && error.status < 500) throw error
            val control = message.action !in setOf("message", "work.resume", "commitment.resume", "commitment.update")
            // A lost response may follow a committed write. Only a positive, matching receipt resolves it.
            val receipt = try {
                request("receipt?entryId=${encode(message.entryId)}&requestId=${encode(message.id)}", timeout = 8)
            } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
            catch (failure: ApiFailure) { if (failure.status in setOf(401, 403)) throw failure else throw error }
            catch (_: Exception) { throw error }
            if (control && receipt.string("action") != message.action) throw error
            if (!receipt.optBoolean("accepted") || receipt.string("requestId") != message.id ||
                receipt.string("entryId") != message.entryId || receipt.string("sourceId").isBlank()) throw error
            receipt
        }
        check(result.optBoolean("accepted")) { "消息尚未被接收。" }
        return result.getString("sourceId")
    }
    override suspend fun inbox(): Inbox = request("inbox").let { row ->
        Inbox(row.getString("generation"), row.getJSONArray("items").objects().map {
            val last = it.optJSONObject("lastMessage")
            InboxItem(it.getString("entryId"), last?.string("text").orEmpty(), last?.optLong("at") ?: 0, it.optInt("activeWorks"), last?.string("id").orEmpty(), last?.string("role").orEmpty(), it.optLong("workSequence"), it.optLong("attentionSequence"), it.string("attentionKey"), it.optLong("attentionVersion"),
                it.optJSONArray("attentionItems")?.objects()?.map { target ->
                    AttentionItem(target.getString("key"), target.getLong("sequence"), target.getLong("version"))
                }.orEmpty())
        })
    }
    private fun parseWork(row: JSONObject) = Work(row.getString("id"), row.optString("entryId", "losna"), row.string("goal"), row.string("state"),
        row.string("result"), row.string("nextStep"), row.optLong("version"), row.optBoolean("paused"), row.string("match"),
        row.string("waitingReason").ifBlank { row.optJSONObject("wait")?.string("reason").orEmpty() }.take(600),
        row.optInt("artifactCount").coerceAtLeast(0), row.string("projectId"), row.string("inputQuestion").take(400),
        row.optJSONObject("wait")?.string("kind").orEmpty(), row.string("planId"), row.string("stopReason"),
        outcomeStatus = row.string("outcomeStatus"), nativeActivity = row.optJSONObject("nativeActivity").activityCounts(),
        waitDetail = row.optJSONObject("wait")?.string("reason").orEmpty().take(600).takeUnless {
            it == row.string("waitingReason")
        }.orEmpty())
    override suspend fun workPage(entryId: String, query: String, status: String, before: String?, ifRevision: String?, limit: Int): WorkPage {
        val row = request("work-page?entryId=${encode(entryId)}&query=${encode(query)}&status=${encode(status)}&limit=$limit" +
            (before?.let { "&before=${encode(it)}" } ?: "") + (ifRevision?.let { "&ifRevision=${encode(it)}" } ?: ""))
        return WorkPage(row.getString("generation"), row.getLong("epoch"), row.getString("entryId"), row.getString("query"), row.getString("status"),
            row.getString("revision"), row.getJSONArray("items").objects().map(::parseWork), row.string("next").takeIf(String::isNotEmpty), row.getInt("total"), row.optBoolean("unchanged"))
    }
    override suspend fun aside(entryId: String, generation: String, epoch: Long, message: Message, query: AsideRequest): AsideResponse {
        require(message.role == "assistant" && message.tripConfirmation == null && query.history.size <= 2)
        val body = JSONObject().put("entryId", entryId).put("generation", generation).put("epoch", epoch)
            .put("id", message.id).put("projectId", message.projectId).put("version", message.version)
        if (query.mode == "ask") {
            require(query.question.isNotBlank() && query.question.length <= 1000)
            body.put("selection", query.selection).put("question", query.question).put("history", JSONArray(query.history.map {
                JSONObject().put("question", it.question).put("text", it.text).put("proof", it.proof)
            }))
        } else {
            require(query.mode in setOf("original", "evidence", "answerPage"))
            body.put(query.mode, true).put("sourceId", query.sourceId)
            query.offset?.let { body.put("offset", it) }
        }
        val row = request("follow-up", body, timeout = 35)
        if (row.getString("id") != message.id || row.getLong("epoch") != epoch) throw ApiFailure(409, "原回答已变化。")
        if (query.mode == "ask") return AsideResponse(turn = AsideTurn(row.getString("question"), row.getString("text"), row.getString("proof")))
        val page = row.getJSONObject("page")
        val sources = row.getJSONArray("sources")
        val ids = (0 until sources.length()).map(sources::getString)
        val id = page.getString("id")
        val start = page.optInt("offset", query.offset ?: 0)
        if (start < 0 || query.sourceId != null && query.sourceId != id ||
            (if (query.mode == "answerPage") id != message.id else id !in ids)) throw ApiFailure(409, "引用依据已变化。")
        return AsideResponse(text = page.getString("text"), sources = ids, sourceId = id, offset = start,
            next = page.optInt("nextOffset", -1).takeIf { it > start })
    }

    override suspend fun work(id: String, entryId: String): WorkDetail = request("work-detail/${encode(id)}?entryId=${encode(entryId)}").let { row ->
        val actions = row.getJSONArray("allowedActions")
        WorkDetail(parseWork(row), row.getJSONArray("plan").objects().map { PlanStep(it.string("content"), it.string("status")) },
            row.getJSONArray("runs").objects().map { WorkRun(it.getString("id"), it.string("state"), it.optLong("startedAt"), it.optLong("finishedAt"), it.string("result"), it.optBoolean("resultTruncated")) },
            row.getJSONArray("artifacts").objects().map { Artifact(it.getString("id"), it.string("name"), it.optLong("size"), it.string("type"), it.optBoolean("textPreview"), it.string("sha256"), it.optBoolean("downloadable"), it.optLong("createdAt")) },
            (0 until actions.length()).map(actions::getString).toSet(), row.optBoolean("resultTruncated"), row.optBoolean("planTruncated"), row.string("resultDetail").take(64_000),
            row.optJSONObject("recovery")?.optJSONObject("parts")?.let { parts ->
                listOf("text", "attachments").associateWith { parts.string(it) }.filterValues { it.isNotBlank() && it != "none" }
            }.orEmpty(), row.optJSONArray("related")?.objects()?.map { it.string("label") }.orEmpty(),
            timeline = row.optJSONObject("timeline").workTimeline(),
            inputProgress = row.optJSONArray("inputs")?.objects()?.map {
                "第" + it.optInt("order") + "条 · 修订 " + it.optInt("revision") + " · " + it.string("phase") +
                    it.string("runId").takeIf(String::isNotBlank)?.let { run -> " · " + run }.orEmpty()
            }.orEmpty(),
            dependencyIds = row.optJSONObject("recovery")?.optJSONArray("steps")?.objects()?.map { it.string("workId") }.orEmpty(),
            dependencyProgress = row.optJSONObject("recovery")?.optJSONArray("steps")?.objects()?.map {
                it.string("step").ifBlank { "前置步骤" } + " · " + (if (it.has("usedRevision")) "使用 v" + it.optInt("usedRevision") + " / " else "") +
                    "当前 v" + it.optInt("revision") + (if (it.string("state") == "ready") " · 可用" else " · 待复核") +
                    if (it.string("oldResult") != it.string("currentResult"))
                        "\n原依据摘录：" + it.string("oldResult").ifBlank { "不可用" } +
                        "\n当前摘录：" + it.string("currentResult").ifBlank { "不可用" } else ""
            }.orEmpty(), confirmed = row.optBoolean("confirmed"), nextAction = row.optJSONObject("recovery")?.string("next").orEmpty())
    }
    override suspend fun artifact(id: String, entryId: String): ArtifactText = request("artifact-text/${encode(id)}?entryId=${encode(entryId)}").let {
        ArtifactText(it.getString("id"), it.getString("workId"), it.getString("name"), it.getString("text"), it.getBoolean("truncated"))
    }
    override suspend fun personas(entryId: String) = parsePersona(request("persona?entryId=${encode(entryId)}"))
    override suspend fun savePersona(settings: PersonaSettings): PersonaSettings = parsePersona(request("persona", JSONObject()
        .put("entryId", settings.entryId).put("revision", settings.revision).put("active", settings.active).put("contactEnabled", settings.contactEnabled)
        .put("cards", JSONArray(settings.cards.map { JSONObject().put("id", it.id).put("name", it.name).put("displayName", it.displayName)
            .put("instructions", it.instructions).put("inheritIdentity", it.inheritIdentity) }))))
    private fun parseMemory(row: JSONObject) = MemoryItem(row.getString("id"), row.getString("text"),
        row.getString("kind"), row.optLong("version"), row.string("validTo"), row.optBoolean("overridden"))
    override suspend fun memories(): List<MemoryItem> = request("memories").getJSONArray("items").objects().map {
        parseMemory(it)
    }
    override suspend fun memoryPage(query: String, kind: String, before: String?, ifRevision: String?, limit: Int): MemoryPage {
        val row = request("memories?query=${encode(query)}&kind=${encode(kind)}&limit=$limit" +
            (before?.let { "&before=${encode(it)}" } ?: "") + (ifRevision?.let { "&ifRevision=${encode(it)}" } ?: ""))
        return MemoryPage(row.getString("generation"), row.getLong("epoch"), row.getString("query"), row.getString("kind"),
            row.getString("revision"), row.getJSONArray("items").objects().map {
                parseMemory(it)
            }, row.string("next").takeIf(String::isNotEmpty), row.optBoolean("unchanged"))
    }
    override suspend fun memory(id: String): MemoryDetail = request("memory/${encode(id)}").let { row ->
        MemoryDetail(parseMemory(row),
            row.getJSONArray("sources").objects().map { MemorySource(it.getString("id"), it.string("text"), it.string("at"), it.optBoolean("truncated"), it.string("speaker")) },
            row.optBoolean("canUndo"), row.string("learnedAt"), row.optInt("evidenceCount", -1))
    }
    override suspend fun saveContact(role: BotRole, archived: Boolean) {
        request("contact", JSONObject().put("entryId", role.id).put("version", role.contactVersion).put("archived", archived))
    }
    private fun parsePersona(row: JSONObject) = PersonaSettings(row.getString("entryId"), row.getInt("revision"), row.getString("active"), row.getBoolean("contactEnabled"),
        row.getJSONArray("cards").objects().map { PersonaCard(it.getString("id"), it.getString("name"), it.optString("displayName", row.string("baseName")), it.getString("instructions"), it.optBoolean("inheritIdentity", true)) })
    fun session(): Session {
        check(gateway == null && bearer == null)
        return Session(base.toString(), synchronized(jar.values) { jar.values.map(Cookie::toString) }, id = connectionId)
    }
    suspend fun verifyGateway(): Session {
        val access = requireNotNull(gateway)
        val row = request("handshake")
        parseHandshake(row)
        return Session(base.toString(), emptyList(), id = connectionId, gateway = access.copy(accountId = gatewayAccount(row)))
    }
    override suspend fun uploadAttachment(id: String, entryId: String, name: String, mediaType: String, bytes: ByteArray): Attachment =
        uploadAttachmentSource(id, entryId, name, mediaType, AttachmentSource { bytes.inputStream() })

    override suspend fun uploadAttachmentSource(id: String, entryId: String, name: String, mediaType: String, source: AttachmentSource): Attachment = withContext(Dispatchers.IO) {
        val (size, hash) = source.inspect()
        val body = object : okhttp3.RequestBody() {
            override fun contentType() = mediaType.toMediaType()
            override fun contentLength() = size
            override fun writeTo(sink: okio.BufferedSink) {
                source.open().use { input -> check(input.copyTo(sink.outputStream(), 65536) == size) }
            }
        }
        val url = endpoint("attachments").newBuilder().addQueryParameter("id", id).addQueryParameter("entryId", entryId).addQueryParameter("name", name).build()
        val request = Request.Builder().url(url).header("X-Losna-Request", "1").post(body).build()
        client.newBuilder().callTimeout(120, TimeUnit.SECONDS).readTimeout(120, TimeUnit.SECONDS).build().newCall(authorized(request)).readResponse { response ->
            if (!response.isSuccessful) throw ApiFailure(response.code, if (response.code == 401) "登录已过期，请重新连接后重试附件。" else "附件上传未完成（${response.code}），请重试。")
            val receipt = parseAttachment(JSONObject(response.body!!.string()))
            require(receipt.id == id && receipt.name == name && receipt.bytes == size && receipt.sha256 == hash) { "附件回执不匹配，请重试原附件。" }
            receipt
        }
    }
    override suspend fun attachmentContent(attachment: Attachment, entryId: String): ByteArray =
        java.io.ByteArrayOutputStream().also { copyAttachment(attachment, entryId, it) }.toByteArray()
    override suspend fun copyAttachment(attachment: Attachment, entryId: String, target: java.io.OutputStream): Unit = withContext(Dispatchers.IO) {
        require(attachment.bytes in 1..20L * 1024 * 1024)
        val request = Request.Builder().url(endpoint("attachments/${encode(attachment.id)}?entryId=${encode(entryId)}")).build()
        client.newCall(authorized(request)).readResponse { response ->
            if (!response.isSuccessful) throw ApiFailure(response.code, "附件暂不可用，请返回聊天刷新。")
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(65536)
            var size = 0L
            requireNotNull(response.body).byteStream().use { input ->
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    size += n
                    require(size <= attachment.bytes)
                    digest.update(buffer, 0, n)
                    target.write(buffer, 0, n)
                }
            }
            require(size == attachment.bytes && digest.digest().joinToString("") { "%02x".format(it) } == attachment.sha256) { "附件内容不完整，请重试。" }
        }
    }
    suspend fun login(token: String) = withContext(Dispatchers.IO) {
        check(gateway == null && bearer == null)
        require(token.isNotBlank()) { "请输入当前 DSH 启动口令。" }
        val url = base.newBuilder().addQueryParameter("token", token.trim()).build()
        client.newCall(Request.Builder().url(url).build()).readResponse { response ->
            if (response.code !in listOf(302, 303) || jar.loadForRequest(endpoint("handshake")).none { it.name.startsWith("dsh-auth-") })
                throw ApiFailure(response.code, "登录未成功，请检查 DSH 地址和当前启动口令。")
        }
    }
    companion object {
        fun normalizeBase(value: String): String {
            val url = runCatching { value.trim().toHttpUrl() }.getOrNull()
            require(url != null && url.isHttps && url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null) { "请填写不含凭据或参数的 HTTPS 服务地址。" }
            return url.newBuilder().encodedPath(url.encodedPath.trimEnd('/') + "/").build().toString()
        }
        fun from(session: Session, bearer: BearerTokens? = null): HttpProductApi {
            return clientFor(session, normalizeBase(session.baseUrl).toHttpUrl(), bearer)
        }
        private fun clientFor(session: Session, base: HttpUrl, bearer: BearerTokens?): HttpProductApi {
            session.gateway?.let { access ->
                require(bearer == null)
                return HttpProductApi(base, emptyList(), BearerTokens { access.token }, access)
            }
            val effective = bearer ?: session.device?.let { device -> BearerTokens { device.token } }
            require(session.oidc == null || effective != null) { "统一登录需要有效的令牌提供方。" }
            return HttpProductApi(base, if (effective != null) emptyList() else session.cookies, effective)
        }
        // Only synthetic loopback test fixtures bypass the production HTTPS requirement.
        internal fun fixture(base: HttpUrl, bearer: BearerTokens? = null) = HttpProductApi(base, emptyList(), bearer)
        internal fun fixture(session: Session) = clientFor(session, session.baseUrl.toHttpUrl(), null)
        private fun encode(value: String) = java.net.URLEncoder.encode(value, "UTF-8")
        private fun sha256(bytes: ByteArray) = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
