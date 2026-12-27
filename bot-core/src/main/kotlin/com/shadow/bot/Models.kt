package com.shadow.bot

import org.json.JSONArray
import org.json.JSONObject

// A contact owns a conversation; the selected persona may change independently.
data class BotRole(val id: String, val conversationId: String, val name: String, val personaId: String = "", val preview: String = "", val lastMessageAt: Long = 0, val activeWorks: Int = 0, val archived: Boolean = false, val contactVersion: Long = 0)
data class Attachment(val id: String, val name: String, val mediaType: String, val bytes: Long, val sha256: String, val assetVersionId: String) {
    init {
        require(Regex("[a-zA-Z0-9_-]{8,100}").matches(id) && name.isNotBlank() && name.length <= 240)
        require(bytes in 1..20L * 1024 * 1024 && Regex("[a-f0-9]{64}").matches(sha256))
        require(mediaType.length <= 160 && Regex("[a-z0-9!#$&^_.+-]+/[a-z0-9!#$&^_.+-]+").matches(mediaType))
        require(Regex("assetv_[a-zA-Z0-9_-]+").matches(assetVersionId))
    }
}
data class TripConfirmation(val code: String, val until: Long)
data class Message(val id: String, val role: String, val text: String, val at: Long, val personaName: String = "", val state: String = "", val attachments: List<Attachment> = emptyList(),
    val resourceRef: ResourceRef? = null, val resourceTitle: String = "", val artifactId: String? = null, val tripConfirmation: TripConfirmation? = null, val projectId: String? = null,
    val canRedraft: Boolean = false, val version: Long? = null)

data class AsideTurn(val question: String, val text: String, val proof: String)
data class AsideRequest(val mode: String = "ask", val question: String = "", val history: List<AsideTurn> = emptyList(),
    val sourceId: String? = null, val offset: Int? = null, val selection: String? = null)
data class AsideResponse(val turn: AsideTurn? = null, val text: String = "", val sources: List<String> = emptyList(),
    val sourceId: String? = null, val next: Int? = null, val offset: Int = 0)

data class ResourceDraft(val ref: ResourceRef, val title: String = "") {
    init { require(title.length <= 160) }
}

internal fun ResourceRef.wireJson() = JSONObject().put("kind", kind).put("id", id).put("parentId", parentId)
data class Work(val id: String, val entryId: String, val goal: String, val state: String, val result: String, val nextStep: String,
    val version: Long = 0, val paused: Boolean = false, val match: String = "", val waitingReason: String = "", val artifactCount: Int = 0,
    val projectId: String = "", val inputQuestion: String = "", val waitKind: String = "",
    val planId: String = "", val stopReason: String = "", val outcomeStatus: String = "",
    val nativeActivity: List<WorkActivity> = emptyList(), val waitDetail: String = "")
data class WorkPage(val generation: String, val epoch: Long, val entryId: String, val query: String, val status: String,
    val revision: String, val items: List<Work>, val next: String?, val total: Int, val unchanged: Boolean = false)
data class WorkBrowserState(val active: Boolean = false, val query: String = "", val status: String = "",
    val items: List<Work> = emptyList(), val next: String? = null, val revision: String? = null, val total: Int = 0,
    val loading: Boolean = false, val loaded: Boolean = false, val error: String? = null)
data class MemoryItem(val id: String, val text: String, val kind: String, val version: Long = 0, val validTo: String = "", val overridden: Boolean = false)
data class MemorySource(val id: String, val text: String, val at: String, val truncated: Boolean, val speaker: String = "")
data class MemoryDetail(val item: MemoryItem, val sources: List<MemorySource>, val canUndo: Boolean = false,
    val learnedAt: String = "", val evidenceCount: Int = -1)
data class MemoryPage(val generation: String, val epoch: Long, val query: String, val kind: String,
    val revision: String, val items: List<MemoryItem>, val next: String?, val unchanged: Boolean = false)
data class MemoryBrowserState(val active: Boolean = false, val query: String = "", val kind: String = "",
    val items: List<MemoryItem> = emptyList(), val next: String? = null, val revision: String? = null,
    val detail: MemoryDetail? = null, val loading: Boolean = false, val loaded: Boolean = false, val error: String? = null)
data class Handshake(val generation: String, val roles: List<BotRole>, val capabilities: Set<String>, val memoryEpoch: Long = 0, val projects: List<EcosystemProject>? = null)
data class Snapshot(val generation: String, val conversationId: String, val messages: List<Message>, val works: List<Work>, val cursor: Long,
    val historyCursor: String? = null, val memoryEpoch: Long = 0, val browserHandoffCount: Int = 0)
data class MessagePage(val generation: String, val entryId: String, val epoch: Long, val query: String, val items: List<Message>, val next: String?)
data class MessageRef(val id: String, val role: String)
data class MessageContextPage(val generation: String, val entryId: String, val epoch: Long, val anchor: MessageRef,
    val items: List<Message>, val before: String?, val after: String?)
data class LiveReply(val id: String, val text: String, val state: String = "generating")
data class LiveReplyState(val generation: String, val entryId: String, val reply: LiveReply?)
data class Events(val generation: String, val cursor: Long, val changed: Boolean, val resetRequired: Boolean, val hasMore: Boolean)
data class PendingCommand(val id: String, val entryId: String, val text: String, val createdAt: Long,
    val action: String = "message", val workId: String? = null, val expectedVersion: Long? = null, val attachments: List<Attachment> = emptyList(), val memoryId: String? = null, val commitmentId: String? = null,
    val resource: ResourceDraft? = null, val versionConflict: Boolean = false, val material: ChatMaterial? = null, val sourceToForget: String? = null) {
    init {
        require(action in setOf("message", "work.resume", "work.cancel", "work.confirm", "memory.correct", "memory.quiet", "memory.forget", "memory.undo", "memory.removeSource") + commitmentActions)
        require(when {
            action == "message" -> commitmentId == null && workId == null && memoryId == null && expectedVersion == null
            action.startsWith("commitment.") -> workId == null && memoryId == null && !commitmentId.isNullOrBlank() && expectedVersion != null && expectedVersion >= 0
            action.startsWith("memory.") -> commitmentId == null && workId == null && !memoryId.isNullOrBlank() && expectedVersion != null && expectedVersion >= 0
            else -> commitmentId == null && !workId.isNullOrBlank() && memoryId == null && expectedVersion != null && expectedVersion >= 0
        })
        require(attachments.size <= 8 && attachments.map { it.id }.distinct().size == attachments.size && (action == "message" || attachments.isEmpty()))
        require(action == "message" || resource == null)
        require(if (action == "memory.removeSource") !sourceToForget.isNullOrBlank() else sourceToForget == null)
        require(material == null || action == "message" && material.use == "task" && material.epoch != null)
    }
    val label: String get() = when (action) { "work.resume" -> "继续事项"; "work.cancel" -> "取消事项"; "work.confirm" -> "确认结果"; "memory.correct" -> "更正记忆"; "memory.undo" -> "撤销编辑"; "memory.removeSource" -> "移除记忆来源"; "memory.quiet" -> "以后少提"; "memory.forget" -> "遗忘记忆"; else -> if (action.startsWith("commitment.")) commitmentActionLabel(action) else "消息" }
}
data class AttentionItem(val key: String, val sequence: Long, val version: Long)
data class InboxItem(val entryId: String, val text: String, val at: Long, val activeWorks: Int, val messageId: String = "", val messageRole: String = "", val workSequence: Long = 0, val attentionSequence: Long = 0, val attentionKey: String = "", val attentionVersion: Long = 0,
    val attentionItems: List<AttentionItem> = emptyList())
fun PendingCommand.supportedBy(capabilities: Set<String>, directGateway: Boolean): Boolean = when {
    action == "message" -> (material == null || "scopedMaterial" in capabilities) && (!directGateway || "chat" in capabilities) && (attachments.isEmpty() || "attachments" in capabilities) &&
        (resource == null || "nativeResources" in capabilities && (resource.ref.lifeSourceScope == null || "lifeSource" in capabilities) &&
            resource.ref.supportsLifeCard(capabilities))
    action.startsWith("work.") -> (action != "work.confirm" || "resultConfirmation" in capabilities) && (!directGateway || "work" in capabilities) && "workDetails" in capabilities
    action.startsWith("commitment.") -> "commitmentDetails" in capabilities
    action == "memory.undo" || action == "memory.removeSource" -> "memoryRevisionActions" in capabilities
    else -> "memoryActions" in capabilities
}
data class Inbox(val generation: String, val items: List<InboxItem>)
data class PlanStep(val content: String, val status: String)
data class WorkRun(val id: String, val state: String, val startedAt: Long, val finishedAt: Long, val result: String, val truncated: Boolean)
data class Artifact(val id: String, val name: String, val size: Long, val type: String, val textPreview: Boolean,
    val sha256: String = "", val downloadable: Boolean = false, val createdAt: Long = 0)
data class WorkDetail(val work: Work, val plan: List<PlanStep>, val runs: List<WorkRun>, val artifacts: List<Artifact>,
    val allowedActions: Set<String>, val resultTruncated: Boolean, val planTruncated: Boolean, val resultDetail: String = "",
    val deliveryParts: Map<String, String> = emptyMap(), val related: List<String> = emptyList(),
    val timeline: WorkTimeline = WorkTimeline(), val inputProgress: List<String> = emptyList(),
    val dependencyProgress: List<String> = emptyList(), val nextAction: String = "", val confirmed: Boolean = false, val dependencyIds: List<String> = emptyList())
data class ArtifactText(val id: String, val workId: String, val name: String, val text: String, val truncated: Boolean)
data class PersonaCard(val id: String, val name: String, val displayName: String, val instructions: String, val inheritIdentity: Boolean)
data class PersonaSettings(val entryId: String, val revision: Int, val active: String, val contactEnabled: Boolean, val cards: List<PersonaCard>)
data class OidcSession(val issuer: String, val subject: String, val clientId: String, val name: String, val authState: String)
data class GatewayAccess(val token: String, val accountId: String? = null) {
    init {
        require(token.length in 1..8192 && token.all { it.code in 33..126 }) { "请输入有效的网关访问令牌。" }
        require(accountId == null || accountId.isNotBlank() && accountId.length <= 256) { "网关账号标识无效。" }
    }
    override fun toString() = "GatewayAccess(…)"
}
data class Session(val baseUrl: String, val cookies: List<String>, val oidc: OidcSession? = null, val id: String = "", val device: DeviceGrant? = null,
    val gateway: GatewayAccess? = null) {
    init { require(gateway == null || cookies.isEmpty() && oidc == null && device == null) }
}
fun Session.sameAccount(other: Session): Boolean {
    if (baseUrl != other.baseUrl) return false
    if (gateway != null || other.gateway != null) {
        if (gateway == null || other.gateway == null) return false
        if (gateway.accountId != null || other.gateway.accountId != null) return gateway.accountId == other.gateway.accountId
        return gateway.token == other.gateway.token
    }
    return oidc == null && other.oidc == null || oidc != null && other.oidc != null && oidc.issuer == other.oidc.issuer && oidc.subject == other.oidc.subject
}
fun Session.canKeepData(other: Session): Boolean = sameAccount(other) ||
    baseUrl == other.baseUrl && gateway == null && oidc == null && other.oidc != null
fun Session.sameConnection(other: Session?): Boolean = other != null && id == other.id && sameAccount(other)
data class AttachmentDraft(val id: String, val uri: String = "", val name: String = "正在读取附件…", val status: String = "queued",
    val error: String? = null, val uploaded: Attachment? = null, val mediaType: String = "application/octet-stream", val localReady: Boolean = false)
data class SavedState(val session: Session? = null, val pending: List<PendingCommand> = emptyList(),
    val drafts: Map<String, String> = emptyMap(), val workDrafts: Map<String, String> = emptyMap(),
    val attachmentDrafts: Map<String, List<AttachmentDraft>> = emptyMap(), val commitmentDrafts: Map<String, String> = emptyMap(),
    val resourceDrafts: Map<String, ResourceDraft> = emptyMap(), val parked: Map<String, String> = emptyMap())
interface StateStore {
    // Only single-process stores which invalidate across all writers can skip repeat identity reads.
    val stateRevision: Long? get() = null
    fun read(): SavedState
    fun write(state: SavedState)
    fun update(change: (SavedState) -> SavedState): SavedState = change(read()).also(::write)
    fun markAttention(session: Session, entryId: String, key: String, version: Long) {}
    fun markRead(session: Session, entryId: String, messageId: String, sequence: Long) {}
    fun readCache(): OfflineCache? = null
    fun writeCache(cache: OfflineCache) {}
    fun writeCacheIfUnchanged(previous: OfflineCache, cache: OfflineCache) {
        if (readCache() == previous) writeCache(cache)
    }
    fun clearCache() {}
    fun clearCacheFor(owner: Session): Boolean {
        if (!owner.sameConnection(read().session)) return false
        clearCache()
        return true
    }
}

val SavedState.hasAssistantDrafts: Boolean
    get() = drafts.values.any(String::isNotBlank) || workDrafts.values.any(String::isNotBlank) ||
        commitmentDrafts.values.any(String::isNotBlank) || attachmentDrafts.values.any { it.isNotEmpty() } || resourceDrafts.isNotEmpty()

private fun Session.archiveKey(): String? {
    val identity = when {
        oidc != null && oidc.subject.isNotBlank() -> listOf("oidc", oidc.issuer, oidc.subject, oidc.clientId)
        gateway?.accountId != null -> listOf("gateway", requireNotNull(gateway.accountId))
        else -> return null
    }
    return JSONArray(listOf(baseUrl) + identity).toString()
}

fun SavedState.parkForLogout(): SavedState {
    if (!hasAssistantDrafts && pending.isEmpty()) return SavedState(parked = parked)
    val key = requireNotNull(session?.archiveKey()) { "原连接缺少已验证的身份，请先处理待发消息和草稿。" }
    val data = StateCodec.encode(copy(session = null, parked = emptyMap()))
    return SavedState(parked = parked + (key to data))
}

/** Keep retry IDs and drafts bound to the identity that created them. */
fun SavedState.withConnection(next: Session): SavedState {
    if (session?.canKeepData(next) == true) return copy(session = next)
    require(pending.isEmpty()) { "请先用原账号处理待发记录，再切换连接。" }
    require(!hasAssistantDrafts) {
        "原连接还有草稿。请先保存或清空草稿，再切换连接。"
    }
    val key = next.archiveKey()
    val previous = key?.let(parked::get)
    if (key != null && previous != null) return StateCodec.decode(previous).copy(session = next, parked = parked - key)
    return SavedState(session = next, parked = parked)
}

internal fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }
internal fun JSONObject.string(key: String) = if (isNull(key)) "" else optString(key)

object StateCodec {
    private fun resourceJson(card: ResourceDraft) = JSONObject().put("ref", card.ref.wireJson()).put("title", card.title).put("lifeSourceScope", card.ref.lifeSourceScope)
    private fun readCard(row: JSONObject) = ResourceDraft(requireNotNull(parseResourceRef(row.getJSONObject("ref"), row.opt("lifeSourceScope"))) { "卡片资料格式无效。" }, row.getString("title"))
    fun encode(state: SavedState): String = JSONObject().apply {
        put("version", if (state.pending.any { it.material != null || it.action in setOf("work.confirm", "memory.undo", "memory.removeSource") }) 11 else 10)
        if (state.parked.isNotEmpty()) put("parked", JSONObject(state.parked))
        state.session?.let { session -> put("session", JSONObject().put("baseUrl", session.baseUrl).put("cookies", JSONArray(session.cookies)).put("id", session.id).apply {
            session.gateway?.let { put("gateway", JSONObject().put("token", it.token).put("accountId", it.accountId)) }
            session.device?.let { put("device", JSONObject().put("id", it.id).put("token", it.token).put("expiresAt", it.expiresAt)) }
            session.oidc?.let { put("oidc", JSONObject().put("issuer", it.issuer).put("subject", it.subject).put("clientId", it.clientId).put("name", it.name).put("authState", it.authState)) }
        }) }
        put("pending", JSONArray(state.pending.map { JSONObject().put("id", it.id).put("entryId", it.entryId).put("text", it.text).put("createdAt", it.createdAt).put("versionConflict", it.versionConflict).put("material", it.material?.json()).put("sourceToForget", it.sourceToForget).put("action", it.action).put("workId", it.workId).put("expectedVersion", it.expectedVersion).put("memoryId", it.memoryId).put("commitmentId", it.commitmentId).put("resource", it.resource?.let(::resourceJson)).put("attachments", JSONArray(it.attachments.map(::attachmentJson))) }))
        put("resourceDrafts", JSONObject().apply { state.resourceDrafts.forEach { (entry, card) -> put(entry, resourceJson(card)) } })
        put("drafts", JSONObject(state.drafts)); put("workDrafts", JSONObject(state.workDrafts)); put("commitmentDrafts", JSONObject(state.commitmentDrafts))
        put("attachmentDrafts", JSONObject().apply { state.attachmentDrafts.forEach { (entry, drafts) ->
            put(entry, JSONArray(drafts.map { draft -> JSONObject().put("id", draft.id).put("name", draft.name)
                .put("mediaType", draft.mediaType).put("localReady", draft.localReady)
                .apply { draft.uploaded?.let { put("uploaded", attachmentJson(it)) } } }))
        } })
    }.toString()
    fun decode(raw: String): SavedState {
        val json = JSONObject(raw)
        require(json.getInt("version") in 1..11) { "本地资料版本不受支持" }
        val session = json.optJSONObject("session")?.let { row ->
            val cookies = row.getJSONArray("cookies")
            Session(row.getString("baseUrl"), (0 until cookies.length()).map(cookies::getString), row.optJSONObject("oidc")?.let {
                OidcSession(it.getString("issuer"), it.getString("subject"), it.getString("clientId"), it.getString("name"), it.getString("authState"))
            }, row.optString("id", ""), row.optJSONObject("device")?.let { DeviceGrant(it.getString("id"), it.getString("token"), it.getLong("expiresAt")) },
                row.optJSONObject("gateway")?.let { GatewayAccess(it.getString("token"), it.string("accountId").ifEmpty { null }) })
        }
        return SavedState(session, json.getJSONArray("pending").objects().map {
            PendingCommand(it.getString("id"), it.getString("entryId"), it.getString("text"), it.getLong("createdAt"), it.optString("action", "message"),
                it.string("workId").takeIf(String::isNotEmpty), if (it.has("expectedVersion") && !it.isNull("expectedVersion")) it.getLong("expectedVersion") else null,
                (it.optJSONArray("attachments") ?: JSONArray()).objects().map(::parseAttachment), it.string("memoryId").takeIf(String::isNotEmpty), it.string("commitmentId").takeIf(String::isNotEmpty),
                if (it.isNull("resource")) null else readCard(it.getJSONObject("resource")), it.optBoolean("versionConflict"), it.optJSONObject("material")?.let { item -> ChatMaterial.read(item) }, it.string("sourceToForget").ifEmpty { null })
        }, parked = stringMap(json.optJSONObject("parked")), drafts = stringMap(json.optJSONObject("drafts")), workDrafts = stringMap(json.optJSONObject("workDrafts")), commitmentDrafts = stringMap(json.optJSONObject("commitmentDrafts")),
            resourceDrafts = json.optJSONObject("resourceDrafts")?.let { cards -> cards.keys().asSequence().associateWith { readCard(cards.getJSONObject(it)) } }.orEmpty(),
            attachmentDrafts = json.optJSONObject("attachmentDrafts")?.let { entries -> entries.keys().asSequence().associateWith { entry ->
                entries.getJSONArray(entry).objects().map { row ->
                    val uploaded = row.optJSONObject("uploaded")?.let(::parseAttachment)
                    AttachmentDraft(row.getString("id"), name = row.getString("name"), uploaded = uploaded,
                        mediaType = row.getString("mediaType"), localReady = row.optBoolean("localReady"),
                        status = if (uploaded != null) "ready" else "failed",
                        error = if (row.optBoolean("localReady")) "上传尚未完成，点击重试继续。" else "附件尚未读取完成，请移除后重新选择。")
                }
            } } ?: emptyMap())
    }
    private fun stringMap(json: JSONObject?): Map<String, String> = json?.let { row -> row.keys().asSequence().associateWith(row::getString) } ?: emptyMap()
}

internal fun attachmentJson(value: Attachment) = JSONObject().put("id", value.id).put("name", value.name).put("mediaType", value.mediaType)
    .put("bytes", value.bytes).put("sha256", value.sha256).put("assetVersionId", value.assetVersionId)
internal fun parseAttachment(row: JSONObject) = Attachment(row.getString("id"), row.getString("name"), row.getString("mediaType"),
    row.getLong("bytes"), row.getString("sha256"), row.getString("assetVersionId"))
