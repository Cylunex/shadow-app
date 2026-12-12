package com.shadow.life

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class OfflineReadCacheTest {
    private val preferences = ApplicationProvider.getApplicationContext<Context>()
        .getSharedPreferences("offline-test", Context.MODE_PRIVATE)
    private val cache = OfflineReadCache(preferences)
    private val owner = ProductSession("account", "subject", "https://example.com", "")
    private val path = "/api/meals?day=1"

    private fun write(value: String, key: String = path, session: ProductSession = owner) {
        val read = cache.begin(session, key)
        cache.writeCurrent(read, value)
        cache.finish(read)
    }

    @Test fun lateResponsesCannotOverwriteOrEraseANewerCopy() {
        val first = cache.begin(owner, path)
        val second = cache.begin(owner, path)
        write("new")
        cache.writeCurrent(second, "old")
        cache.writeCurrent(first, "x".repeat(512 * 1024 + 1))
        assertEquals("new", cache.read(owner, path)?.first)
        assertTrue(first.current)
        assertTrue(second.current)
        cache.forget(owner, path)
        assertFalse(first.current)
        assertFalse(second.current)
        assertNull(cache.read(owner, path))
        cache.finish(first)
        cache.finish(second)
    }

    @Test fun oversizedNewResponseCannotBeReplacedWithAnOlderCopy() {
        write("before")
        val slow = cache.begin(owner, path)
        write("餐".repeat(180_000))
        cache.writeCurrent(slow, "late")
        cache.finish(slow)
        assertNull(cache.read(owner, path))
    }

    @Test fun failedOrUnrelatedRequestsDoNotSuppressAnEarlierSuccessfulResponse() {
        val slow = cache.begin(owner, path)
        val failed = cache.begin(owner, path)
        cache.finish(failed)
        write("different path", "/api/meals?day=2")
        write("different generation", session = owner.copy(generation = 2))
        cache.writeCurrent(slow, "response")
        cache.finish(slow)
        assertEquals("response", cache.read(owner, path)?.first)
        assertEquals("different generation", cache.read(owner.copy(generation = 2), path)?.first)
    }

    @Test fun evictionLeavesOtherOwnersAndRewritesAtCapacityIntact() {
        val other = owner.copy(subjectId = "other")
        write("other", session = other)
        repeat(128) { write("body", "/api/meals?day=$it") }
        write("updated")
        assertEquals(129, preferences.all.size)
        assertEquals("updated", cache.read(owner, path)?.first)
        write("next", "/api/meals?day=128")
        assertEquals(129, preferences.all.size)
        assertEquals("next", cache.read(owner, "/api/meals?day=128")?.first)
        assertEquals("other", cache.read(other, path)?.first)
    }
}
