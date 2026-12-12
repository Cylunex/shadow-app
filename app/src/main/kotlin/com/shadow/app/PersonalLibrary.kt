package com.shadow.app

import android.util.JsonReader
import android.util.JsonToken
import okio.utf8Size
import org.json.JSONArray
import org.json.JSONObject
import java.io.FilterInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.Reader
import java.util.UUID

internal data class PersonalNote(val id: String, val title: String, val body: String) {
    fun forSave(): PersonalNote {
        val savedTitle = title.trim().ifEmpty {
            body.lineSequence().map(String::trim).firstOrNull(String::isNotEmpty).orEmpty()
                .take(PersonalLibraryFile.maxTitle).dropLastWhile(Char::isHighSurrogate)
        }
        return copy(title = savedTitle)
    }

    fun matches(query: String): Boolean {
        val term = query.trim()
        return term.isEmpty() || title.contains(term, ignoreCase = true) || body.contains(term, ignoreCase = true)
    }
    fun asText() = "$title\n\n$body"
}

internal data class LibraryImport(val notes: List<PersonalNote>, val added: Int, val conflicts: Int, val unchanged: Int)

internal object PersonalLibraryFile {
    const val maxTitle = 120
    const val maxBody = 12000
    const val maxBytes = 4 * 1024 * 1024
    const val maxNotes = 500
    private const val format = "shadow.personal-library.v1"
    private val id = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

    private fun validate(notes: List<PersonalNote>) {
        require(notes.size <= maxNotes) { "资料库最多保存 ${maxNotes} 条笔记。" }
        val seen = mutableSetOf<String>()
        val utf8 = Charsets.UTF_8.newEncoder()
        for (note in notes) {
            require(seen.add(note.id)) { "文件中的笔记编号重复。" }
            require(utf8.canEncode(note.title) && utf8.canEncode(note.body)) { "笔记含有无效的文字编码。" }
            require(id.matches(note.id)) { "笔记编号无效。" }
            require(note.title.isNotBlank() && note.title.length <= maxTitle && note.body.isNotBlank() && note.body.length <= maxBody) {
                "笔记须包含标题和正文，标题限 ${maxTitle} 字，正文限 ${maxBody} 字。"
            }
        }
    }

    fun encode(notes: List<PersonalNote>): String {
        validate(notes)
        val rows = JSONArray()
        notes.forEach { rows.put(JSONObject().put("id", it.id).put("title", it.title).put("body", it.body)) }
        val encoded = JSONObject().put("format", format).put("notes", rows).toString()
        checkSize(encoded.utf8Size())
        return encoded
    }

    private fun checkSize(size: Long) = require(size <= maxBytes) { "资料文件大小上限为 4 MiB。" }

    fun read(input: InputStream): List<PersonalNote> {
        // Bound bytes before UTF-8 decoding, including the BOM and any trailing whitespace.
        val bounded = object : FilterInputStream(input) {
            private var consumed = 0L
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                val count = super.read(buffer, offset, minOf(length, maxBytes - consumed.toInt() + 1))
                if (count > 0) {
                    consumed += count
                    checkSize(consumed)
                }
                return count
            }
            override fun read(): Int {
                val byte = super.read()
                if (byte >= 0) checkSize(++consumed)
                return byte
            }
            override fun close() = Unit // The caller owns the source.
        }
        return parse(InputStreamReader(bounded, Charsets.UTF_8.newDecoder()))
    }

    fun decode(text: String): List<PersonalNote> {
        checkSize(text.utf8Size())
        return parse(text.reader())
    }

    private fun parse(source: Reader): List<PersonalNote> {
        val notes = mutableListOf<PersonalNote>()
        val fields = mutableSetOf<String>()
        try {
            JsonReader(source).use { reader ->
                reader.beginObject()
                while (reader.hasNext()) {
                    val name = reader.nextName()
                    require(fields.add(name)) { "资料文件含有重复字段。" }
                    when (name) {
                        "format" -> require(reader.peek() == JsonToken.STRING && reader.nextString() == format) { "请选择 Shadow 资料库 v1 格式的文件。" }
                        "notes" -> {
                            reader.beginArray()
                            while (reader.hasNext()) {
                                require(notes.size < maxNotes) { "资料库最多保存 ${maxNotes} 条笔记。" }
                                notes += readNote(reader)
                            }
                            reader.endArray()
                        }
                        else -> throw IllegalArgumentException("资料文件含有未知字段。")
                    }
                }
                reader.endObject()
                require(fields.size == 2 && reader.peek() == JsonToken.END_DOCUMENT) { "资料文件不完整。" }
            }
        } catch (failure: IllegalArgumentException) { throw failure }
        catch (_: java.nio.charset.CharacterCodingException) { throw IllegalArgumentException("请选择 UTF-8 编码的 JSON 文件。") }
        catch (_: Exception) { throw IllegalArgumentException("资料文件格式有误。") }
        validate(notes)
        return notes
    }

    private fun readNote(reader: JsonReader): PersonalNote {
        val fields = mutableMapOf<String, String>()
        reader.beginObject()
        while (reader.hasNext()) {
            val name = reader.nextName()
            require((name == "id" || name == "title" || name == "body") && name !in fields && reader.peek() == JsonToken.STRING) { "笔记字段无效或重复。" }
            fields[name] = reader.nextString()
        }
        reader.endObject()
        require(fields.size == 3) { "笔记缺少编号、标题或正文。" }
        return PersonalNote(fields.getValue("id"), fields.getValue("title"), fields.getValue("body"))
    }
}

/** The encrypted file belongs to this installation, independently of the active assistant session. */
internal class PersonalLibraryStore(private val readText: () -> String?, private val writeText: (String) -> Unit) {
    constructor(store: SecureStateStore) : this({ store.readPrivate("personal-library") }, { store.writePrivate("personal-library", it) })

    companion object { private val lock = Any() }

    fun notes(): List<PersonalNote> = synchronized(lock) { readText()?.let(PersonalLibraryFile::decode).orEmpty() }

    fun save(original: PersonalNote?, note: PersonalNote): List<PersonalNote> = synchronized(lock) {
        val current = notes()
        val existing = current.find { it.id == note.id }
        if (existing == note) return current
        require(existing == original && (original == null || original.id == note.id)) { "这条笔记已被修改。请关闭编辑并重新读取。" }
        val updated = listOf(note) + current.filterNot { it.id == note.id }
        writeText(PersonalLibraryFile.encode(updated))
        updated
    }

    fun remove(original: PersonalNote): List<PersonalNote> = synchronized(lock) {
        val current = notes()
        require(current.find { it.id == original.id } == original) { "这条笔记已变化。请重新读取后移除。" }
        val updated = current.filterNot { it.id == original.id }
        writeText(PersonalLibraryFile.encode(updated))
        updated
    }

    fun merge(input: InputStream): LibraryImport {
        val incoming = PersonalLibraryFile.read(input)
        return synchronized(lock) {
            val current = notes()
            val byId = current.associateBy { it.id }
            val additions = incoming.filter { it.id !in byId }
            val unchanged = incoming.count { byId[it.id] == it }
            val merged = additions + current
            if (additions.isNotEmpty()) writeText(PersonalLibraryFile.encode(merged))
            LibraryImport(merged, additions.size, incoming.size - unchanged - additions.size, unchanged)
        }
    }
}

internal data class LibraryEditor(val original: PersonalNote?, val note: PersonalNote) {
    companion object {
        fun new(body: String = "") = LibraryEditor(null, PersonalNote(UUID.randomUUID().toString(), "", body))
    }
}
