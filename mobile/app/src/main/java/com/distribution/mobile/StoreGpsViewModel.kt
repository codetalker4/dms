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

data class StoreGpsUiState(val capturing: Boolean = false, val accuracy: Float? = null, val fix: GpsFix? = null, val error: String? = null)

@HiltViewModel class StoreGpsViewModel internal constructor(
    private val checkLocation: suspend () -> LocationSettingsState,
    private val captureFix: suspend ((Float) -> Unit) -> GpsFix?
) : ViewModel() {
    @Inject constructor(gps: GpsCapture) : this(gps::checkSettings, gps::capture)

    private val _state = MutableStateFlow(StoreGpsUiState())
    val state: StateFlow<StoreGpsUiState> = _state
    val settingsEvents = MutableSharedFlow<LocationSettingsState>(extraBufferCapacity = 1)
    fun checkSettings() {
        viewModelScope.launch {
            when (val result = checkLocation()) {
                LocationSettingsState.Ready -> capture()
                else -> settingsEvents.emit(result)
            }
        }
    }
    fun capture() {
        if (_state.value.capturing) return
        viewModelScope.launch {
            _state.update { it.copy(capturing = true, accuracy = null, fix = null, error = null) }
            try {
                val fix = captureFix { accuracy -> _state.update { it.copy(accuracy = accuracy) } }
                val message = if (fix == null) Diagnostics.message(Diagnostics.deviceFailure("gps_timeout", Operation.GPS)) else null
                _state.update { it.copy(capturing = false, fix = fix, error = message) }
            } catch (failure: Exception) {
                if (failure is kotlinx.coroutines.CancellationException) throw failure
                val message = if (failure is SecurityException) "Allow precise location to capture a GPS fix."
                    else Diagnostics.message(Diagnostics.deviceFailure("gps_failed", Operation.GPS))
                _state.update { it.copy(capturing = false, error = message) }
            }
        }
    }
    fun consumeFix(fix: GpsFix) {
        _state.update { if (it.fix === fix) it.copy(fix = null) else it }
    }
}
