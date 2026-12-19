package vyme.ai.agent.feature.settings.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import vyme.ai.agent.feature.agent.domain.tool.e2b.E2bClient
import vyme.ai.agent.feature.agent.domain.tool.instabox.InstaboxClient
import vyme.ai.agent.feature.settings.data.repository.E2bConfig
import vyme.ai.agent.feature.settings.data.repository.InstaboxConfig
import vyme.ai.agent.feature.settings.data.repository.RemoteEnvironmentSettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed class InstaboxTestUiState {
    data object Idle : InstaboxTestUiState()
    data object Running : InstaboxTestUiState()
    data class Success(val message: String) : InstaboxTestUiState()
    data class Failure(val message: String) : InstaboxTestUiState()
}

sealed class E2bTestUiState {
    data object Idle : E2bTestUiState()
    data object Running : E2bTestUiState()
    data class Success(val message: String) : E2bTestUiState()
    data class Failure(val message: String) : E2bTestUiState()
}

@HiltViewModel
class RemoteEnvironmentsViewModel @Inject constructor(
    private val repository: RemoteEnvironmentSettingsRepository,
    private val client: InstaboxClient,
    private val e2bClient: E2bClient
) : ViewModel() {

    val config: StateFlow<InstaboxConfig> = repository.instaboxConfigFlow.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        InstaboxConfig()
    )

    val e2bConfig: StateFlow<E2bConfig> = repository.e2bConfigFlow.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        E2bConfig()
    )

    private val _testState = MutableStateFlow<InstaboxTestUiState>(InstaboxTestUiState.Idle)
    val testState: StateFlow<InstaboxTestUiState> = _testState.asStateFlow()

    private val _e2bTestState = MutableStateFlow<E2bTestUiState>(E2bTestUiState.Idle)
    val e2bTestState: StateFlow<E2bTestUiState> = _e2bTestState.asStateFlow()

    private val _saveNotice = MutableStateFlow<String?>(null)
    val saveNotice: StateFlow<String?> = _saveNotice.asStateFlow()

    fun save(config: InstaboxConfig) {
        viewModelScope.launch {
            repository.saveInstaboxConfig(config)
            _saveNotice.value = "saved"
        }
    }

    fun saveE2b(config: E2bConfig) {
        viewModelScope.launch {
            repository.saveE2bConfig(config)
            _saveNotice.value = "saved"
        }
    }

    fun clearSaveNotice() {
        _saveNotice.value = null
    }

    fun testConnection(config: InstaboxConfig) {
        viewModelScope.launch {
            _testState.value = InstaboxTestUiState.Running
            val result = client.testConnection(config)
            _testState.value = result.fold(
                onSuccess = { InstaboxTestUiState.Success(it) },
                onFailure = { InstaboxTestUiState.Failure(it.message ?: "Connection failed") }
            )
        }
    }

    fun testE2b(config: E2bConfig) {
        viewModelScope.launch {
            _e2bTestState.value = E2bTestUiState.Running
            val result = e2bClient.testConnection(config)
            _e2bTestState.value = result.fold(
                onSuccess = { E2bTestUiState.Success(it) },
                onFailure = { E2bTestUiState.Failure(it.message ?: "Connection failed") }
            )
        }
    }
}
