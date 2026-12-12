package com.shadow.app

import android.app.Application
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID
import java.util.concurrent.Executors

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PersonalLibraryTest {
    private var disk: String? = null
    private fun store() = PersonalLibraryStore({ disk }, { disk = it })
    private fun note(title: String, body: String) = PersonalNote(UUID.randomUUID().toString(), title, body)
    private fun json(vararg notes: PersonalNote) = PersonalLibraryFile.encode(notes.toList())

    @Test fun streamingImportChecksTheUtf8ByteLimitIncludingTrailingWhitespace() {
        val entry = note("中文", "换行\n🍵")
        val json = ("\uFEFF" + json(entry)).toByteArray()
        val exact = json + ByteArray(PersonalLibraryFile.maxBytes - json.size) { 32 }
        assertEquals(listOf(entry), PersonalLibraryFile.read(exact.inputStream()))
        val oversized = (exact + " ".repeat(4096).toByteArray()).inputStream()
        val failure = assertThrows(IllegalArgumentException::class.java) { PersonalLibraryFile.read(oversized) }
        assertTrue(failure.message.orEmpty().contains("4 MiB"))
        assertEquals(4095, oversized.available())
        assertThrows(IllegalArgumentException::class.java) {
            PersonalLibraryFile.read((json + byteArrayOf(0xE4.toByte())).inputStream())
        }
    }

    @Test fun bodyOnlyNotesRoundTripWithTheFirstNonBlankLineAsTitle() {
        val prefix = "记".repeat(PersonalLibraryFile.maxTitle - 1)
        val body = "\n  $prefix🍵  \n下一行"
        val saved = note("  ", body).forSave()
        assertEquals(prefix, saved.title)
        store().save(null, saved)
        assertEquals(body, store().notes().single().body)
        assertEquals("手填标题", saved.copy(title = " 手填标题 ").forSave().title)
    }

    @Test fun editsAreVisibleAcrossStoresAndStaleChangesNeverOverwriteOrDelete() {
        val original = note("购书", "研究材料\n保留换行")
        val store = store()
        store.save(null, original)
        assertEquals(listOf(original), store().notes())
        assertTrue(original.matches(" 材料 "))
        val revised = original.copy(body = "更新后的材料")
        store().save(original, revised)
        assertEquals(listOf(revised), store.save(original, revised))
        assertThrows(IllegalArgumentException::class.java) { store.save(original, original.copy(title = "旧编辑")) }
        assertThrows(IllegalArgumentException::class.java) { store.remove(original) }
        assertEquals(listOf(revised), store.notes())
        assertTrue(store.remove(revised).isEmpty())
        assertThrows(IllegalArgumentException::class.java) { store.save(revised, revised.copy(title = "失效编辑")) }
    }

    @Test fun mergeKeepsOriginalsCountsConflictsAndCanBeReplayedWithoutDuplicates() {
        val local = note("生活", "本机记录")
        val twin = note("相同", "心愿")
        val added = note("阅读", "带引号的“句子”\n\t🍵")
        val imported = json(local.copy(body = "另一份版本"), twin, added)
        store().save(null, local)
        store().save(null, twin)
        val result = store().merge(imported.byteInputStream())
        assertEquals(1, result.added)
        assertEquals(1, result.conflicts)
        assertEquals(1, result.unchanged)
        assertEquals(listOf(added, twin, local), result.notes)
        val saved = disk
        val replay = store().merge(imported.byteInputStream())
        assertEquals(0, replay.added)
        assertEquals(1, replay.conflicts)
        assertEquals(2, replay.unchanged)
        assertEquals(saved, disk)
        assertEquals(result.notes, PersonalLibraryFile.read(("\uFEFF" + saved).byteInputStream()))
    }

    @Test fun malformedOrOverLimitImportsLeaveAllPreviouslySavedBytesIntact() {
        val note = note("保留", "正文")
        store().save(null, note)
        val saved = disk
        val version = "shadow.personal-library.v1"
        val row = """{"id":"${note.id}","title":"标题","body":"文字"}"""
        val invalid = listOf(
            """{"format":"$version","notes":[$row,$row]}""",
            """{"format":"$version","notes":[$row,{"id":false}]}""",
            """{"format":"$version","notes":[{"id":"${note.id}","title":"文字","body":"\uD800"}]}""",
            """{"format":"$version","notes":[]} trailing""",
            """{"format":"$version","notes":[],"notes":[]}""",
            """{"format":"shadow.personal-library.v2","notes":[]}""",
            """{"notes":[]}""", """{"format":"$version","notes":{}}""", "{}",
        )
        invalid.forEach {
            assertThrows(IllegalArgumentException::class.java) { store().merge(it.byteInputStream()) }
            assertEquals(saved, disk)
        }
        listOf(byteArrayOf(0xC3.toByte(), 0x28), ByteArray(PersonalLibraryFile.maxBytes + 1)).forEach {
            assertThrows(IllegalArgumentException::class.java) { store().merge(it.inputStream()) }
            assertEquals(saved, disk)
        }
        disk = "损坏的本机文件"
        assertThrows(IllegalArgumentException::class.java) { store().merge(json(note).byteInputStream()) }
        assertEquals("损坏的本机文件", disk)
    }

    @Test fun importsAndEditsObeyTheTotalLimitEvenWithMultipleStoreInstances() {
        val initial = List(PersonalLibraryFile.maxNotes - 1) { note("笔记 $it", "资料") }
        disk = PersonalLibraryFile.encode(initial)
        val executor = Executors.newFixedThreadPool(2)
        val one = note("最后一条", "A")
        val two = note("新增导入", "B")
        try {
            val save = executor.submit<Boolean> { runCatching { store().save(null, one) }.isSuccess }
            val merge = executor.submit<Boolean> { runCatching { store().merge(json(two).byteInputStream()) }.isSuccess }
            assertNotEquals(save.get(), merge.get())
        } finally { executor.shutdownNow() }
        val saved = store().notes()
        assertEquals(PersonalLibraryFile.maxNotes, saved.size)
        assertTrue(saved.containsAll(initial))
    }
}
