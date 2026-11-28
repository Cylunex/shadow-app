package com.shadow.app.life

import androidx.compose.runtime.*
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.SavedStateHandleSaveableApi
import androidx.lifecycle.viewmodel.compose.saveable
import com.shadow.life.ProductSession
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import java.util.UUID

@OptIn(SavedStateHandleSaveableApi::class)
internal open class JournalCommandDraft(saved: SavedStateHandle) : ViewModel() {
    var draftId by saved.saveable { mutableStateOf(journalCommandId(UUID.randomUUID().toString())) }
    var receipt by mutableStateOf<JournalSubmission?>(null)
        private set
    var checking by mutableStateOf(true)
        private set
    var observationError by mutableStateOf(false)
        private set
    private var query: Job? = null
    private var observedId: String? = null

    fun observe(owner: ProductSession, store: AndroidLifeJournalStore, force: Boolean = false) {
        if (!force && query?.isActive == true && observedId == draftId) return
        query?.cancel()
        val id = draftId
        if (observedId != id) receipt = null
        observedId = id
        checking = receipt == null
        observationError = false
        query = viewModelScope.launch {
            store.submission(owner, id).catch {
                observationError = true
                checking = false
            }.collect {
                receipt = it
                checking = false
            }
        }
    }
}
