package com.shadow.app

import com.shadow.bot.OidcSession
import com.shadow.bot.PendingCommand
import com.shadow.bot.SavedState
import com.shadow.bot.Session
import com.shadow.bot.withConnection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ShadowLosnaConnectionTest {
    private val base = "https://assistant.example.com/"

    @Test fun formerWebAddressKeepsDraftsAndPendingIdsWhenConnectingWithShadow() {
        val previous = Session("${base}losna/dsh/", emptyList())
        val next = Session(base, emptyList(), OidcSession("https://id.example.com/", "same-user", "shadow", "Demo", ""))
        val saved = SavedState(previous, listOf(PendingCommand("pending-1", "entry", "pending text", 1)),
            drafts = mapOf("entry" to "draft text"))

        val connected = saved.copy(session = previous.onShadowLosnaBase(next.baseUrl)).withConnection(next)

        assertEquals(next, connected.session)
        assertEquals(saved.pending, connected.pending)
        assertEquals(saved.drafts, connected.drafts)
    }

    @Test fun differentServersAndOtherPathsCannotBeMigrated() {
        for (address in listOf("https://other.example.com/losna/dsh/", "https://assistant.example.com:8443/losna/dsh/", "${base}other/")) {
            assertThrows(IllegalStateException::class.java) { Session(address, emptyList()).onShadowLosnaBase(base) }
        }
    }
}
