package com.indidevs.virtumic.ui.feature.upload

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.indidevs.virtumic.MicApplication
import com.indidevs.virtumic.domain.model.UploadedTrack
import com.indidevs.virtumic.domain.repository.UploadRepository
import com.indidevs.virtumic.streaming.StreamSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class UploadViewModel(
    private val uploadRepository: UploadRepository,
    private val streamSession: StreamSession
) : ViewModel() {

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val application = checkNotNull(this[APPLICATION_KEY]) as MicApplication
                UploadViewModel(application.uploadRepository, application.streamSession)
            }
        }
    }

    enum class SortOrder { NEWEST, NAME }

    data class UiState(
        val query: String = "",
        val sortOrder: SortOrder = SortOrder.NEWEST,
        val isImporting: Boolean = false,
        val pendingRename: UploadedTrack? = null,
        val pendingDelete: UploadedTrack? = null
    )

    private val _ui = MutableStateFlow(UiState())
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    val tracks: StateFlow<List<UploadedTrack>> = combine(uploadRepository.tracks, _ui) { list, state ->
        val filtered = if (state.query.isBlank()) {
            list
        } else {
            list.filter { it.displayName.contains(state.query.trim(), ignoreCase = true) }
        }
        when (state.sortOrder) {
            SortOrder.NEWEST -> filtered.sortedByDescending { it.addedAtMillis }
            SortOrder.NAME -> filtered.sortedBy { it.displayName.lowercase() }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val session: StateFlow<StreamSession.State> = streamSession.state

    fun setQuery(query: String) {
        _ui.update { it.copy(query = query) }
    }

    fun setSortOrder(order: SortOrder) {
        _ui.update { it.copy(sortOrder = order) }
    }

    fun importUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _ui.update { it.copy(isImporting = true) }
            uploadRepository.addFromUris(uris)
            _ui.update { it.copy(isImporting = false) }
        }
    }

    fun togglePlay(track: UploadedTrack) {
        val current = streamSession.state.value
        if (current.isStreaming && current.activeTrackId == track.id) {
            streamSession.stop()
        } else {
            streamSession.playTrack(track, uploadRepository.fileFor(track))
        }
    }

    fun stopPlayback() {
        streamSession.stop()
    }

    fun setAutoReplay(enabled: Boolean) {
        streamSession.setAutoReplay(enabled)
    }

    fun requestRename(track: UploadedTrack) {
        _ui.update { it.copy(pendingRename = track) }
    }

    fun dismissRename() {
        _ui.update { it.copy(pendingRename = null) }
    }

    fun confirmRename(newName: String) {
        val target = _ui.value.pendingRename ?: return
        _ui.update { it.copy(pendingRename = null) }
        viewModelScope.launch { uploadRepository.rename(target.id, newName) }
    }

    fun requestDelete(track: UploadedTrack) {
        _ui.update { it.copy(pendingDelete = track) }
    }

    fun dismissDelete() {
        _ui.update { it.copy(pendingDelete = null) }
    }

    fun confirmDelete() {
        val target = _ui.value.pendingDelete ?: return
        _ui.update { it.copy(pendingDelete = null) }
        if (streamSession.state.value.activeTrackId == target.id) {
            streamSession.stop()
        }
        viewModelScope.launch { uploadRepository.delete(target.id) }
    }
}
