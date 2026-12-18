package com.distribution.mobile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.distribution.mobile.core.GpsCapture
import com.distribution.mobile.core.GpsFix
import com.distribution.mobile.core.LocationSettingsState
import com.distribution.mobile.core.Diagnostics
import com.distribution.mobile.core.Operation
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
                val message = if (fix == null) Diagnostics.message(Diagnostics.deviceFailure("gps_timeout", Operation.GPS)) else null
                _state.update { it.copy(capturing = false, fix = fix, accepted = fix != null && fix.accuracy <= 25f, error = message) }
            } catch (failure: Exception) {
                if (failure is kotlinx.coroutines.CancellationException) throw failure
                val message = if (failure is SecurityException) "Allow precise location to capture a GPS fix."
                    else Diagnostics.message(Diagnostics.deviceFailure("gps_failed", Operation.GPS))
                _state.update { it.copy(capturing = false, error = message) }
            }
        }
    }
    fun useAnyway() { _state.update { it.copy(accepted = true) } }
}
