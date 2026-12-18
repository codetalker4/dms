package com.distribution.mobile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.distribution.mobile.core.*
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import android.os.SystemClock
import retrofit2.HttpException
import javax.inject.Inject

data class LoginUiState(
    val name: String = "",
    val password: String = "",
    val busy: Boolean = false,
    val error: AppFailure? = null,
    val user: User? = null,
    val checking: Boolean = false,
    val connectionMessage: String? = null,
    val cooldownUntil: Long = 0
)

@HiltViewModel class LoginViewModel @Inject constructor(private val api: Api, private val tokens: TokenStore) : ViewModel() {
    private val _state = MutableStateFlow(LoginUiState())
    val state: StateFlow<LoginUiState> = _state
    fun setName(value: String) { _state.update { it.copy(name = value) } }
    fun setPassword(value: String) { _state.update { it.copy(password = value) } }
    fun login() {
        if (_state.value.busy || _state.value.name.isBlank() || _state.value.password.isBlank() ||
            _state.value.cooldownUntil > SystemClock.elapsedRealtime()) return
        viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null) }
            try {
                val session = api.login(LoginRequest(_state.value.name.trim(), _state.value.password))
                tokens.save(session)
                _state.update { it.copy(busy = false, password = "", user = session.user) }
            } catch (error: Exception) {
                val failure = Diagnostics.failure(error, Operation.SIGN_IN)
                val seconds = failure.retryAfterSeconds ?: if (failure.status == 429) 30 else 0
                val until = if (seconds > 0) SystemClock.elapsedRealtime() + seconds * 1000L else 0
                _state.update { it.copy(error = failure, cooldownUntil = until) }
                if (seconds > 0) launch {
                    delay(seconds * 1000L)
                    _state.update { if (it.cooldownUntil == until) it.copy(cooldownUntil = 0, error = null) else it }
                }
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    fun checkConnection() {
        if (_state.value.checking) return
        _state.update { it.copy(checking = true, connectionMessage = null) }
        viewModelScope.launch {
            try {
                val message = try {
                    if (api.readiness().status != "ready") throw InvalidServerResponse()
                    "The phone can reach the server and its database is ready."
                } catch (error: HttpException) {
                    if (error.code() != 404) throw error
                    if (api.health().status != "ok") throw InvalidServerResponse()
                    "The phone can reach the server. This server does not report database readiness."
                }
                _state.update { it.copy(connectionMessage = message, error = null) }
            } catch (error: Exception) {
                _state.update { it.copy(error = Diagnostics.failure(error, Operation.CONNECTION)) }
            } finally {
                _state.update { it.copy(checking = false) }
            }
        }
    }
    fun consumed() { _state.update { it.copy(user = null) } }
}
