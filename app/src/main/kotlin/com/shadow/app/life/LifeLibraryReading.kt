package com.shadow.app.life

import android.net.Uri
import org.json.JSONObject
import org.json.JSONArray
import java.net.URI
import kotlin.math.roundToInt

internal data class LifeLibraryLink(val id: String, val revision: Long?) {
    companion object {
        private val link = Regex("""shadow://life/library/(library_[A-Za-z0-9_-]{1,120})(?:\?revision=([1-9][0-9]{0,9}))?""")
        fun parse(uri: Uri?): LifeLibraryLink? {
            val match = link.matchEntire(uri?.toString().orEmpty()) ?: return null
            return LifeLibraryLink(match.groupValues[1], match.groups[2]?.value?.toLong())
        }
    }
}

internal data class LifeOriginal(val id: String, val mime: String, val bytes: Long, val digest: String)
internal data class LibraryProvenance(val kind: String, val date: String?, val zone: String?, val text: String?, val original: String?)
internal data class LibraryJob(val id: String, val asset: String, val kind: String, val state: String, val processor: String, val tries: Int, val error: String?)
internal data class LibrarySnippet(val text: String, val revision: Long)
internal data class LifeArticle(
    val title: String, val revision: Long, val text: String?, val url: String?, val originals: List<LifeOriginal>,
    val tags: List<String>?, val notes: List<LibraryNote>, val reading: LibraryPosition?,
    val sources: List<LibraryProvenance> = emptyList(), val primaryOriginal: String? = null,
    val jobs: List<LibraryJob> = emptyList(), val snippets: List<LibrarySnippet> = emptyList(),
    val category:String?=null,val documentDate:String?=null,
)

internal class LibraryRevisionChanged(val latest: Long, expected: Long) :
    IllegalStateException("这条引用指向修订 $expected，资料已更新到修订 $latest。")

internal val LifeArticle.losnaScreenshot: Boolean
    get() = tags?.let { "截图收录" in it && "losna:process" in it && "losna:save-only" !in it } == true

internal fun LifeLibraryLink.resolve(data: JSONObject): LifeArticle {
    val item = data.getJSONObject("item")
    check(item.getString("id") == id && item.getString("state") == "active") { "这条资料已无法读取。" }
    val current = item.getLong("current_revision")
    if (revision != null && current != revision) throw LibraryRevisionChanged(current, revision)
    val revisions = data.getJSONArray("revisions")
    val snapshot = (0 until revisions.length()).map(revisions::getJSONObject)
        .firstOrNull { it.getString("item_id") == id && it.getLong("revision") == current }
        ?: error("当前修订的正文暂时不可用。")
    val sources = data.getJSONArray("sources")
    val assets = (0 until sources.length()).mapNotNull { index ->
        val asset = sources.getJSONObject(index).optJSONObject("asset") ?: return@mapNotNull null
        LifeOriginal(asset.getString("id"), asset.getString("media_type"), asset.getLong("byte_size"), asset.getString("sha256"))
    }.distinctBy { it.id }
    fun field(key: String) = if (snapshot.isNull(key)) null else snapshot.getString(key).takeIf(String::isNotBlank)
    val provenance = data.reviewRows("sources").mapNotNull { row ->
        val source = row.optJSONObject("source") ?: return@mapNotNull null
        val original = source.reviewText("asset_version_id")
        check(row.optJSONObject("asset")?.let { it.reviewText("id")==original } != false) { "资料来源与原件版本不符。" }
        LibraryProvenance(source.getString("kind"), source.reviewText("captured_at") ?: source.reviewText("captured_on"),
            source.reviewText("time_zone"), source.reviewText("original_text"), original)
    }
    val tags = snapshot.optJSONArray("tags")?.let { values -> (0 until values.length()).map(values::getString) }
    val notes = data.optJSONArray("annotations")?.let { rows -> (0 until rows.length()).map(rows::getJSONObject) }.orEmpty().map { row ->
        check(row.getString("item_id") == id) { "批注与资料不一致。" }
        val anchor = row.optJSONObject("anchor")
        val position = anchor?.takeIf { it.optString("kind") == "text_offset" && it.optString("encoding") == "utf16" }
        LibraryNote(row.getString("id"), row.getString("note"), anchor?.optLong("item_revision")?.takeIf { it > 0 },
            position?.optInt("offset", -1), position?.optInt("end", -1), LibraryPdfPlace.read(anchor))
    }
    val reading = data.optJSONObject("reading_state")?.let { LibraryPosition.read(id, it) }
    val primary = item.reviewText("source_id")?.let { sourceId -> data.reviewRows("sources").firstOrNull { it.optJSONObject("source")?.reviewText("id") == sourceId }?.optJSONObject("asset")?.reviewText("id") }
    val jobs = data.reviewRows("processing_jobs").map { row ->
        check(row.getString("item_id") == id)
        LibraryJob(row.getString("id"),row.getString("source_asset_version_id"),row.getString("kind"),row.getString("state"),
            row.reviewText("processor_version") ?: row.getString("requested_processor"),row.getInt("attempts"),row.reviewText("last_error"))
    }
    val snippets = data.reviewRows("snippets").map { row -> check(row.getString("item_id") == id); LibrarySnippet(row.getString("text"),row.getLong("item_revision")) }
    return LifeArticle(item.getString("title"), current, field("text"), field("url"), assets, tags, notes, reading, provenance, primary, jobs, snippets,field("category"),field("document_date"))
}

internal data class LibraryPdfPlace(val asset: String, val page: Int) {
    fun locator() = JSONObject().put("kind", "pdf_page").put("asset_version_id", asset).put("page", page)
    companion object {
        fun read(locator: JSONObject?): LibraryPdfPlace? {
            if (locator?.optString("kind") != "pdf_page") return null
            val page = locator.optInt("page", 0)
            val asset = locator.optString("asset_version_id").takeIf { it.isNotBlank() && it != "null" } ?: return null
            return if (page > 0) LibraryPdfPlace(asset, page) else null
        }
    }
}
internal data class LibraryNote(val id: String, val text: String, val revision: Long?, val start: Int? = null, val end: Int? = null, val pdf: LibraryPdfPlace? = null)
internal fun LibraryNote.textRange(article: LifeArticle): IntRange? {
    if (revision != article.revision || start == null || end == null || start !in 0 until end || end > article.text.orEmpty().length) return null
    return start until end
}
internal fun LibraryNote.textPart(article: LifeArticle, parts: List<LibraryPart>): Int? {
    val range = textRange(article) ?: return null
    return parts.indexOfLast { it.offset <= range.first }.takeIf { it >= 0 }
}
internal data class LibraryPart(val offset: Int, val text: String)
internal data class LibraryPosition(val revision: Long, val progress: Double, val offset: Int?, val pdf: LibraryPdfPlace? = null) {
    val percent get() = (progress * 100).roundToInt()

    companion object {
        fun read(id: String, row: JSONObject): LibraryPosition {
            check(row.getString("item_id") == id) { "阅读位置与资料不一致。" }
            val rev = row.getLong("item_revision")
            val fraction = row.getDouble("progress")
            check(rev > 0 && fraction in 0.0..1.0) { "阅读进度无效。" }
            val locator = row.optJSONObject("locator")
            val offset = locator?.takeIf { it.optString("kind") == "text_offset" && it.optString("encoding") == "utf16" }
                ?.optInt("offset", -1)?.takeIf { it >= 0 }
            return LibraryPosition(rev, fraction, offset, LibraryPdfPlace.read(locator))
        }
    }
}

private val libraryParagraphBreak = Regex("""(?:\r?\n[ \t]*){2,}""")

// Keep paragraph separators in the preceding part so saved UTF-16 offsets retain their meaning.
internal fun libraryParts(text: String): List<LibraryPart> = buildList {
    val breaks = libraryParagraphBreak.findAll(text).iterator()
    var nextBreak = if (breaks.hasNext()) breaks.next().range.last + 1 else text.length
    var offset = 0
    while (offset < text.length) {
        var end = minOf(offset + 900, nextBreak)
        if (end < nextBreak) {
            val line = text.lastIndexOf('\n', end - 1)
            if (line >= offset + 300) end = line + 1
            if (Character.isHighSurrogate(text[end - 1]) && Character.isLowSurrogate(text[end])) end--
        }
        add(LibraryPart(offset, text.substring(offset, end)))
        offset = end
        if (offset == nextBreak) nextBreak = if (breaks.hasNext()) breaks.next().range.last + 1 else text.length
    }
}

private val cjkCharacter = Regex("""[\p{sc=Han}\p{sc=Hiragana}\p{sc=Katakana}\p{sc=Hangul}]""")
private val readingWord = Regex("""[\p{L}\p{N}][\p{L}\p{N}\p{M}]*(?:['’_-][\p{L}\p{N}][\p{L}\p{N}\p{M}]*)*""")

internal fun LifeArticle.readingEstimate(): String? {
    val body = text ?: return null
    var cjk = 0
    val rest = cjkCharacter.replace(body) { cjk++; " " }
    val words = readingWord.findAll(rest).count()
    if (cjk + words == 0) return null
    val duration = (cjk * 4 + words * 7) / 1400.0
    val progress = reading?.takeIf { it.revision == revision }?.progress ?: 0.0
    val remaining = if (progress > 0 && progress < 1)
        " · 还需约 ${kotlin.math.ceil(duration * (1-progress) - 1e-9).toInt().coerceAtLeast(1)} 分钟" else ""
    return "约 ${cjk+words} 字词 · 预计 ${kotlin.math.ceil(duration).toInt()} 分钟$remaining"
}

internal enum class LibraryAction(val title: String, val capability: String) {
    Revise("修订资料", "library.revise"), Note("写笔记", "library.annotate"), Position("保存阅读位置", "library.set_reading_state"),
    Recognize("识别原件","library.queue_processing"), Retry("重新处理原件","library.retry_processing")
}

internal val visionFormats = setOf("application/pdf","image/png","image/jpeg","image/tiff","image/webp")

internal data class LibraryEdit(
    val action: LibraryAction, val revision: Long, val offset: Int = 0, val end: Int = 0,
    val title: String = "", val text: String = "", val url: String = "", val note: String = "",
    val pdf: LibraryPdfPlace? = null, val pages: Int = 0, val processor: String = "", val job: String = "",
    val category:String?=null,val documentDate:String?=null,val tagLines:String?=null,
    val wholeArticleProgress: Int? = null,
) {
    fun persisted(): String = JSONObject().put("action",action.name).put("revision",revision).put("offset",offset).put("end",end)
        .put("title",title).put("text",text).put("url",url).put("note",note).put("pdf",pdf?.locator()).put("pages",pages)
        .put("processor",processor).put("job",job).put("category",category).put("documentDate",documentDate).put("tagLines",tagLines)
        .put("wholeArticleProgress",wholeArticleProgress).toString()

    companion object {
        fun restore(value: String?): LibraryEdit? = value?.let { raw -> runCatching {
            val j=JSONObject(raw)
            LibraryEdit(LibraryAction.valueOf(j.getString("action")),j.getLong("revision"),j.getInt("offset"),j.getInt("end"),
                j.getString("title"),j.getString("text"),j.getString("url"),j.getString("note"),
                LibraryPdfPlace.read(j.optJSONObject("pdf")),j.getInt("pages"),j.getString("processor"),j.getString("job"),
                if(j.has("category"))j.getString("category") else null,if(j.has("documentDate"))j.getString("documentDate") else null,if(j.has("tagLines"))j.getString("tagLines") else null,
                if (j.has("wholeArticleProgress")) j.getInt("wholeArticleProgress") else null)
        }.getOrNull() }
    }

    fun command(id: String, article: LifeArticle): JournalCommand {
        require(revision == article.revision) { "资料已更新，请重新打开当前修订。" }
        val input = JSONObject().put("item_id", id)
        val length = article.text.orEmpty().length
        require(offset in 0..end && end <= length) { "阅读位置已过期，请重新打开资料。" }
        if (pdf != null) require(pdf.page in 1..pages && article.originals.any { it.id == pdf.asset && it.mime == "application/pdf" }) {
            "PDF 原件或页码与当前修订不符。"
        }
        when (action) {
            LibraryAction.Recognize -> {
                require(!article.losnaScreenshot) { "这份原图已交给 Losna，请在原件处理记录中查看进度。" }
                val asset = article.originals.firstOrNull { it.id == article.primaryOriginal && it.mime in visionFormats }
                require(asset != null && processor.isNotBlank() && processor.length <= 86) { "请选择当前可用的原件和识别模型。" }
                val model = "llm-vision-v1:" + processor
                require(article.jobs.none { it.asset == asset.id && it.kind == "vision" && it.processor == model }) { "这个模型的识别任务已存在。" }
                input.put("source_asset_version_id",asset.id).put("kind","vision").put("requested_processor",model)
            }
            LibraryAction.Retry -> {
                require(article.jobs.any { it.id == job && it.state == "failed" }) { "此处理任务已改变。" }
                return JournalCommand(action.capability,JSONObject().put("job_id",job))
            }
            LibraryAction.Revise -> {
                val heading = title.trim()
                require(heading.isNotEmpty() && heading.length <= 300) { "标题需要 1 至 300 个字。" }
                val link = url.trim()
                require(text.length <= 100_000 && (text.isNotBlank() || link.isNotEmpty())) { "请保留正文或链接，正文最多 10 万字。" }
                if (link.isNotEmpty()) {
                    val uri = runCatching { URI(link) }.getOrNull()
                    require(link.length <= 2000 && uri?.scheme in setOf("http", "https") && !uri?.rawAuthority.isNullOrBlank()) { "请填写完整的 HTTP 或 HTTPS 链接。" }
                    input.put("url", link)
                }
                if (text.isNotEmpty()) input.put("text", text)
                val sourceTags=requireNotNull(article.tags) { "无法读取本修订的标签。" }
                val tags=if(tagLines==null || tagLines==sourceTags.joinToString("\n"))sourceTags else tagLines.lines().map(String::trim).filter(String::isNotEmpty)
                require(tags.size<=30 && tags.all{it.length in 1..64}) { "最多 30 个标签，每个 1 至 64 字。" }
                if(category!=null && category.trim()!=article.category.orEmpty()) {
                    require(category.trim().length<=80) { "分类最多 80 字。" }
                    input.put("category",category.trim().takeIf(String::isNotEmpty) ?: JSONObject.NULL)
                }
                if(documentDate!=null && documentDate.trim()!=article.documentDate.orEmpty()) {
                    val date=documentDate.trim().takeIf(String::isNotEmpty)
                    require(date==null || runCatching{java.time.LocalDate.parse(date)}.isSuccess) { "资料日期请按年-月-日填写。" }
                    input.put("document_date",date ?: JSONObject.NULL)
                }
                require(heading!=article.title || text!=article.text.orEmpty() || link!=article.url.orEmpty() ||
                    tags!=sourceTags || input.has("category") || input.has("document_date")) { "资料内容尚未改动。" }
                val reason = note.trim()
                require(reason.length <= 500) { "修订说明最多 500 字。" }
                input.put("expected_revision", revision).put("title", heading)
                    .put("tags", JSONArray(tags))
                    .put("reason", reason.ifEmpty { "用户修订资料" })
            }
            LibraryAction.Note -> {
                val value = note.trim()
                require(value.isNotEmpty() && value.length <= 10_000) { "笔记需要 1 至 10000 个字。" }
                val anchor = (pdf?.locator() ?: JSONObject()).put("item_revision", revision)
                if (pdf == null && end > offset) anchor.put("kind", "text_offset").put("encoding", "utf16").put("offset", offset).put("end", end)
                else if (pdf == null) anchor.put("kind", "item")
                input.put("anchor", anchor).put("note", value)
            }
            LibraryAction.Position -> {
                require(wholeArticleProgress == null || (wholeArticleProgress in 0..1 && pdf == null && end == 0))
                val progress = wholeArticleProgress?.toDouble() ?: if (pdf != null) pdf.page.toDouble() / pages else if (length == 0) 1.0 else end.toDouble() / length
                val locator = pdf?.locator() ?: if (wholeArticleProgress != null || length == 0) JSONObject().put("kind", "progress").put("fraction", progress)
                    else JSONObject().put("kind", "text_offset").put("encoding", "utf16").put("offset", offset)
                input.put("item_revision", revision).put("locator", locator).put("progress", progress)
                    .put("state", if (progress == 1.0) "completed" else "active")
            }
        }
        return JournalCommand(action.capability, input)
    }
}


/** Only replace the default reading view when the current body is still the generated investment note. */
internal fun libraryInvestment(article: LifeArticle, owner: com.shadow.life.ProductSession): InvestmentPages? {
    val body = article.text ?: return null
    for (source in article.sources) {
        val raw = source.text?.takeIf { source.kind == "text" && it.length <= 20_000 && it.startsWith("{") } ?: continue
        val matched = runCatching {
            InvestmentPages.restore(raw).takeIf { pages ->
                pages.evidence.date.toString() == source.date && pages.command(owner).second.getString("text") == body
            }
        }.getOrNull()
        if (matched != null) return matched
    }
    return null
}
