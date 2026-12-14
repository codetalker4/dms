package com.distribution.mobile

import android.app.PendingIntent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.distribution.mobile.core.GpsCapture
import com.distribution.mobile.core.GpsFix
import com.distribution.mobile.core.LocationSettingsState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class StoreGpsUiState(val capturing: Boolean = false, val accuracy: Float? = null, val fix: GpsFix? = null, val accepted: Boolean = false, val error: String? = null)

@HiltViewModel class StoreGpsViewModel @Inject constructor(private val gps: GpsCapture) : ViewModel() {
    private val _state = MutableStateFlow(StoreGpsUiState())
    val state: StateFlow<StoreGpsUiState> = _state
    val settingsEvents = MutableSharedFlow<LocationSettingsState>(extraBufferCapacity = 1)
    fun checkSettings() {
        viewModelScope.launch {
            when (val result = gps.checkSettings()) {
                LocationSettingsState.Ready -> capture()
                else -> settingsEvents.emit(result)
            }
        }
    }
    fun capture() {
        if (_state.value.capturing) return
        viewModelScope.launch {
            _state.update { it.copy(capturing = true, accuracy = null, error = null, accepted = false) }
            try {
                val fix = gps.capture { accuracy -> _state.update { it.copy(accuracy = accuracy) } }
                _state.update { it.copy(capturing = false, fix = fix, accepted = fix != null && fix.accuracy <= 25f, error = if (fix == null) "No GPS fix. Move outdoors and retry" else null) }
            } catch (_: Exception) { _state.update { it.copy(capturing = false, error = "Could not capture GPS. Retry outdoors") } }
        }
    }
    fun useAnyway() { _state.update { it.copy(accepted = true) } }
}
