package com.shadow.app

import com.shadow.bot.OidcSession
import com.shadow.bot.SavedState
import com.shadow.bot.Session
import com.shadow.bot.StateStore
import org.junit.Assert.*
import org.junit.Test

class DraftTextBufferTest {
    private val owner = Session("https://example.com/", emptyList(),
        OidcSession("https://id.example.com", "a", "mobile", "A", ""), "first")

    @Test fun coalescesTypingAndDoesNotRestoreConsumedTextOrCrossConnections() {
        val store = object : StateStore {
            var state = SavedState(session = owner)
            var writes = 0
            override fun read() = state
            override fun write(state: SavedState) { this.state = state; writes++ }
        }
        val buffer = DraftTextBuffer(store)
        buffer.put(owner, DraftField.Chat, "entry", "a")
        buffer.put(owner, DraftField.Chat, "entry", "ab")
        assertEquals(0, store.writes)
        buffer.flush(owner)
        assertEquals("ab", store.state.drafts["entry"])
        assertEquals(1, store.writes)
        store.state = store.state.copy(drafts = emptyMap())
        buffer.flush(owner)
        assertTrue(store.state.drafts.isEmpty())
        buffer.put(owner, DraftField.Chat, "entry", "next")
        val other = owner.copy(id = "second", oidc = owner.oidc!!.copy(subject = "b"))
        store.state = SavedState(session = other)
        buffer.flush(owner)
        assertTrue(store.state.drafts.isEmpty())
    }
}
