package com.shadow.app.life

import com.shadow.app.commitChanges
import com.shadow.life.InvestmentEvidence
import com.shadow.life.InvestmentScene
import com.shadow.life.ProductSession
import com.shadow.life.QueueCrypto
import com.shadow.life.ShadowApp
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

internal data class InvestmentSlice(val start: Int, val size: Int) {
    val endExclusive get() = start + size
    fun json() = JSONObject().put("first_row", start + 1).put("row_count", size)
}

internal data class InvestmentPages(
    val evidence: InvestmentEvidence,
    val screens: List<InvestmentSlice> = listOf(InvestmentSlice(0, evidence.rows.size)),
) {
    fun source(): JSONObject {
        val document = evidence.originalSource()
        if (screens.size > 1) document.put("screens", JSONArray(screens.map { it.json() }))
        return document
    }

    fun command(owner: ProductSession): Pair<String, JSONObject> {
        val (id, input) = evidence.command(owner)
        if (screens.size > 1) {
            val source = source().toString()
            require(source.length <= 20_000) { "已达单份资料容量，请先收存这些行。" }
            input.getJSONObject("source").put("original_text", source)
            input.put("text", "共 ${screens.size} 屏 · ${evidence.rows.size} 行\n\n" + input.getString("text"))
        }
        return id to input
    }

    /** Only compare the last screen's suffix with the new screen's prefix, preserving repeated fills. */
    fun next(page: InvestmentEvidence): InvestmentPages {
        require(evidence.scene == page.scene && evidence.columns == page.columns && evidence.date == page.date &&
            evidence.todayTrades == page.todayTrades) {
            "这屏的来源、列名或采集日期已变化。先收存现有草稿，再开始新列表。"
        }
        val last = screens.last()
        val previous = evidence.rows.subList(last.start, last.start + last.size)
        if (previous == page.rows) return this
        val matches = (1..minOf(previous.size, page.rows.size)).filter { count ->
            previous.takeLast(count) == page.rows.take(count)
        }
        val overlap = matches.singleOrNull()
        val orderId = evidence.columns.indexOfFirst { it.trim() == "成交编号" }
        val assetId = evidence.columns.indexOfFirst { it.trim() in setOf("证券代码", "股票代码", "基金代码", "代码") }
        // A single holding code or fill ID can identify one row. Price, quantity, and name alone cannot.
        val idColumn = if (page.scene == InvestmentScene.Trades) orderId else assetId
        val hasUniqueId = overlap != null && idColumn >= 0 && page.rows.take(overlap).any { row ->
            val id = row[idColumn]
            previous.count { it[idColumn] == id } == 1 && page.rows.count { it[idColumn] == id } == 1
        }
        require(overlap != null && (hasUniqueId || page.rows.take(overlap).distinct().size >= 2)) {
            "两屏接续位置不明确。请回来源列表，让上屏末尾两条不同记录留在本屏顶部，再摇一次。"
        }
        if (overlap == page.rows.size) return this
        val start = evidence.rows.size - overlap
        val result = copy(
            evidence = evidence.copy(rows = evidence.rows + page.rows.drop(overlap)),
            screens = screens + InvestmentSlice(start, page.rows.size),
        )
        require(result.evidence.rows.size <= 300 && result.source().toString().length <= 20_000) {
            "已达单份资料容量，请先收存现有草稿，再开始下一份。"
        }
        return result
    }

    companion object {
        fun restore(raw: String): InvestmentPages {
            val source = JSONObject(raw)
            val evidence = InvestmentEvidence.from(raw, source.getString("captured_on"))
            require(source.getString("package") == evidence.scene.pkg)
            val ranges = source.optJSONArray("screens") ?: return InvestmentPages(evidence)
            val screens = List(ranges.length()) { index ->
                val slice = ranges.getJSONObject(index)
                InvestmentSlice(slice.getInt("first_row") - 1, slice.getInt("row_count"))
            }
            require(screens.size in 2..300 && screens.first().start == 0 &&
                screens.all { it.start in evidence.rows.indices && it.size in 1..(evidence.rows.size - it.start) } &&
                screens.zipWithNext().all { (a,b) -> b.start >= a.start && b.start < a.start + a.size &&
                    b.start + b.size > a.start + a.size } && screens.last().start + screens.last().size == evidence.rows.size)
            return InvestmentPages(evidence, screens)
        }
    }
}

internal data class TradeCharges(val commission: String = "", val tax: String = "")

internal data class InvestmentImportOptions(
    val excludedRows: Set<Int> = emptySet(), val confirmedDate: LocalDate? = null,
    val charges: Map<Int, TradeCharges> = emptyMap(),
) {
    fun json() = JSONObject().put("excluded_rows", JSONArray(excludedRows.sorted()))
        .put("confirmed_date", confirmedDate?.toString())
        .put("charges", JSONObject().apply {
            charges.forEach { (index, fields) ->
                put(index.toString(), JSONObject().put("commission", fields.commission).put("tax", fields.tax))
            }
        })

    companion object {
        fun restore(value: JSONObject?) = if (value == null) InvestmentImportOptions() else {
            val rows = value.getJSONArray("excluded_rows")
            InvestmentImportOptions((0 until rows.length()).mapTo(mutableSetOf()) { rows.getInt(it) },
                value.optString("confirmed_date").takeIf(String::isNotBlank)?.let(LocalDate::parse),
                value.optJSONObject("charges")?.let { obj ->
                    obj.keys().asSequence().associate { key ->
                        val entry = obj.getJSONObject(key)
                        key.toInt() to TradeCharges(entry.getString("commission"), entry.getString("tax"))
                    }
                }.orEmpty())
        }
    }
}

internal data class InvestmentDraft(val version: String, val pages: InvestmentPages, val importOptions: InvestmentImportOptions)

// KTX edit returns Unit. Keep the durable commit result so failed saves leave the draft open.
@android.annotation.SuppressLint("UseKtx")
internal class InvestmentDraftStore(private val app: ShadowApp, private val owner: ProductSession, private val scene: InvestmentScene) {
    private val crypto = QueueCrypto()
    private val prefs = app.getSharedPreferences("investment_capture_drafts", 0)
    private val key = UUID.nameUUIDFromBytes(JSONArray(listOf(owner.apiBase, owner.issuer, owner.environmentId, owner.accountId, owner.subjectId, scene.pkg, scene.name))
        .toString().toByteArray(Charsets.UTF_8)).toString()

    private fun current(): InvestmentDraft? {
        app.checkLifeAccount(owner)
        val sealed = prefs.getString(key, null) ?: return null
        val json = JSONObject(crypto.decryptLocal(owner.accountId, owner.subjectId, key, sealed))
        val pages = InvestmentPages.restore(json.getString("source"))
        check(pages.evidence.scene == scene)
        val options = InvestmentImportOptions.restore(json.optJSONObject("import_options"))
        check((options.excludedRows + options.charges.keys).all { it in pages.evidence.rows.indices })
        return InvestmentDraft(json.getString("version"), pages, options)
    }

    suspend fun read() = lock.withLock { current() }

    suspend fun persist(version: String?, pages: InvestmentPages, options: InvestmentImportOptions = InvestmentImportOptions()) = lock.withLock {
        checkVersion(version)
        require(pages.evidence.scene == scene)
        require((options.excludedRows + options.charges.keys).all { it in pages.evidence.rows.indices })
        val newVersion = UUID.randomUUID().toString()
        val encoded = JSONObject().put("version", newVersion).put("source", pages.source().toString())
        if (options.excludedRows.isNotEmpty() || options.confirmedDate != null || options.charges.isNotEmpty()) encoded.put("import_options", options.json())
        val sealed = crypto.encryptLocal(owner.accountId, owner.subjectId, key, encoded.toString())
        check(prefs.commitChanges { putString(key, sealed) }) { "草稿未能保存到本机。" }
        newVersion
    }

    suspend fun finish(version: String?, action: suspend () -> Unit) = lock.withLock {
        checkVersion(version)
        action()
        if (version != null) removeDraft()
    }

    suspend fun clearSubmitted(version: String) = lock.withLock {
        if (current()?.version == version) removeDraft()
    }

    private fun removeDraft() {
        check(prefs.commitChanges { remove(key) }) { "未能清除已结束的草稿，请重试。" }
    }

    private fun checkVersion(version: String?) {
        check(current()?.version == version) { "另一页面已更新草稿，请返回来源重新打开。" }
    }

    private companion object { val lock = Mutex() }
}
