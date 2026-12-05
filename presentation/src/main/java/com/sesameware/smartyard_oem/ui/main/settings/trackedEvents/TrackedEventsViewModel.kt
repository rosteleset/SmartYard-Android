package com.sesameware.smartyard_oem.ui.main.settings.trackedEvents

import androidx.lifecycle.viewModelScope
import com.sesameware.domain.interactors.AddressInteractor
import com.sesameware.domain.model.response.TrackedEvent
import com.sesameware.smartyard_oem.GenericViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class TrackedEventsState(
    val isLoading: Boolean = false,
    val events: List<TrackedEvent> = emptyList(),
    val error: String? = null
)

class TrackedEventsViewModel(
    private val addressInteractor: AddressInteractor
) : GenericViewModel() {

    private val _state = MutableStateFlow(TrackedEventsState())
    val state: StateFlow<TrackedEventsState> = _state.asStateFlow()

    private var currentFlatId: Int = -1

    fun loadEvents(flatId: Int) {
        currentFlatId = flatId
        viewModelScope.launch { fetchEvents(flatId) }
    }

    private suspend fun fetchEvents(flatId: Int) {
        _state.update { it.copy(isLoading = true, error = null) }
        try {
            val response = addressInteractor.getTrackedEvents(flatId)
            val events = response?.data ?: emptyList()
            _state.update { it.copy(isLoading = false, events = events) }
        } catch (e: Exception) {
            _state.update { it.copy(isLoading = false, error = e.localizedMessage) }
        }
    }

    fun untrackEvent(eventId: Int) {
        viewModelScope.launch {
            try {
                addressInteractor.untrackEvent(eventId)
                loadEvents(currentFlatId)
            } catch (e: Exception) {
                _state.update { it.copy(error = e.localizedMessage) }
            }
        }
    }

    /**
     * Replaces the comment of a tracked event.
     *
     * The server has no update method and keeps at most one tracked event per device, flat,
     * event type and detail, so the old one is untracked before the new one is tracked.
     * If the second call fails, the tracked event is lost; this is accepted.
     */
    fun updateComment(event: TrackedEvent, comment: String) {
        val newComment = comment.trim()
        if (newComment == (event.comments ?: "").trim()) return

        viewModelScope.launch {
            val error = try {
                addressInteractor.untrackEvent(event.watcherId)
                addressInteractor.trackEvent(event.flatId, event.eventType, event.eventDetail ?: "", newComment)
                null
            } catch (e: Exception) {
                e.localizedMessage
            }
            // Reload in any case so the list matches the server, then keep the error visible
            fetchEvents(currentFlatId)
            error?.let { message -> _state.update { it.copy(error = message) } }
        }
    }
}
