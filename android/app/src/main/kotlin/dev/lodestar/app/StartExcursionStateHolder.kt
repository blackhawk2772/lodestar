package dev.lodestar.app

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.lodestar.shared.ActiveExcursion
import dev.lodestar.shared.DisplayNameValidator
import dev.lodestar.shared.LodestarClient
import dev.lodestar.shared.LodestarOutcome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class StartExcursionUiState(
    val displayName: String = "",
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val activeExcursion: ActiveExcursion? = null,
) {
    val canSubmit: Boolean
        get() = !isLoading && DisplayNameValidator.normalizeOrNull(displayName) != null
}

class StartExcursionStateHolder(
    private val client: LodestarClient,
    private val scope: CoroutineScope,
) {
    private val _uiState = MutableStateFlow(StartExcursionUiState())
    val uiState: StateFlow<StartExcursionUiState> = _uiState.asStateFlow()

    fun onDisplayNameChange(value: String) {
        _uiState.update { it.copy(displayName = value, errorMessage = null) }
    }

    fun onStartExcursion() {
        val current = _uiState.value
        if (current.isLoading) return

        _uiState.update { it.copy(isLoading = true, errorMessage = null) }
        scope.launch {
            when (val outcome = client.createExcursion(current.displayName)) {
                is LodestarOutcome.Success -> _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = null,
                        activeExcursion = outcome.value,
                    )
                }
                is LodestarOutcome.Failure -> _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = outcome.error.message,
                    )
                }
            }
        }
    }
}

class StartExcursionViewModel(
    client: LodestarClient,
) : ViewModel() {
    private val holder = StartExcursionStateHolder(client = client, scope = viewModelScope)
    val uiState: StateFlow<StartExcursionUiState> = holder.uiState

    fun onDisplayNameChange(value: String) = holder.onDisplayNameChange(value)
    fun onStartExcursion() = holder.onStartExcursion()

    class Factory(
        private val clientFactory: () -> LodestarClient,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(StartExcursionViewModel::class.java)) {
                "Unknown ViewModel class: ${modelClass.name}"
            }
            return StartExcursionViewModel(clientFactory()) as T
        }
    }
}
