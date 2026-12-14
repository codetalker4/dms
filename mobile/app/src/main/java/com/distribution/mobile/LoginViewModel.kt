package com.distribution.mobile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.distribution.mobile.core.Api
import com.distribution.mobile.core.LoginRequest
import com.distribution.mobile.core.TokenStore
import com.distribution.mobile.core.User
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class LoginUiState(val name: String = "", val password: String = "", val busy: Boolean = false, val error: String? = null, val user: User? = null)

@HiltViewModel class LoginViewModel @Inject constructor(private val api: Api, private val tokens: TokenStore) : ViewModel() {
    private val _state = MutableStateFlow(LoginUiState())
    val state: StateFlow<LoginUiState> = _state
    fun setName(value: String) { _state.update { it.copy(name = value) } }
    fun setPassword(value: String) { _state.update { it.copy(password = value) } }
    fun login() {
        if (_state.value.busy || _state.value.name.isBlank() || _state.value.password.isBlank()) return
        viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null) }
            try {
                val session = api.login(LoginRequest(_state.value.name.trim(), _state.value.password))
                tokens.save(session)
                _state.update { it.copy(busy = false, password = "", user = session.user) }
            } catch (e: Exception) { _state.update { it.copy(busy = false, error = readable(e)) } }
        }
    }
    fun consumed() { _state.update { it.copy(user = null) } }
}
