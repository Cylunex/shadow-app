package com.shadow.app

import com.shadow.bot.SavedState
import com.shadow.bot.Session
import com.shadow.bot.StateStore
import com.shadow.bot.sameConnection

internal enum class DraftField { Chat, Work, Commitment }

/** The current session and pending edits are checked inside the store transaction. */
internal class DraftTextBuffer(private val store: StateStore) {
    private data class Key(val session: String, val field: DraftField, val target: String)
    private class Edit(val text: String)
    private val edits = mutableMapOf<Key, Edit>()

    @Synchronized fun put(owner: Session, field: DraftField, target: String, text: String) {
        edits[Key(owner.id, field, target)] = Edit(text)
    }

    @Synchronized fun forget(owner: Session) {
        edits.keys.removeAll { it.session == owner.id }
    }

    private val flushLock = Any()

    fun flush(owner: Session): Unit = synchronized(flushLock) {
        if (synchronized(this) { edits.keys.none { it.session == owner.id } }) return
        var pending = emptyMap<Key, Edit>()
        store.update { saved ->
            pending = synchronized(this) { edits.filterKeys { it.session == owner.id } }
            if (!owner.sameConnection(saved.session)) return@update saved
            pending.entries.fold(saved) { current, (key, edit) ->
                fun changed(values: Map<String, String>) = if (edit.text.isEmpty() && key.field != DraftField.Commitment)
                    values - key.target else values + (key.target to edit.text)
                when (key.field) {
                    DraftField.Chat -> current.copy(drafts = changed(current.drafts))
                    DraftField.Work -> current.copy(workDrafts = changed(current.workDrafts))
                    DraftField.Commitment -> current.copy(commitmentDrafts = changed(current.commitmentDrafts))
                }
            }
        }
        synchronized(this) { pending.forEach { (key, edit) -> edits.remove(key, edit) } }
    }
}
