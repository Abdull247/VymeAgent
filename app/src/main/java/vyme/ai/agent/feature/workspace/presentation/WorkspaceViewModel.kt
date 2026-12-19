package vyme.ai.agent.feature.workspace.presentation

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import vyme.ai.agent.feature.settings.data.repository.ExecutionMode
import vyme.ai.agent.feature.settings.data.repository.ExecutionModeHolder
import vyme.ai.agent.feature.settings.data.repository.RemoteEnvironmentSettingsRepository
import vyme.ai.agent.feature.workspace.data.repository.WorkspaceEnvironmentRepository
import vyme.ai.agent.feature.workspace.data.repository.WorkspaceRepository
import vyme.ai.agent.feature.workspace.domain.model.Workspace
import vyme.ai.agent.feature.workspace.domain.model.WorkspaceEnvironment
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class WorkspaceViewModel @Inject constructor(
    private val repository: WorkspaceRepository,
    private val executionModeHolder: ExecutionModeHolder,
    private val environmentRepository: WorkspaceEnvironmentRepository,
    private val remoteEnvironmentSettings: RemoteEnvironmentSettingsRepository
) : ViewModel() {

    val workspaces: StateFlow<List<Workspace>> = repository.workspaces
    val current: StateFlow<Workspace?> = repository.current

    /** Environment chosen for the current workspace (sidebar "Environments"). */
    val environment: StateFlow<WorkspaceEnvironment> =
        combine(repository.current, environmentRepository.selections) { workspace, selections ->
            workspace?.let { selections[it.path] } ?: WorkspaceEnvironment.DEVICE
        }.stateIn(viewModelScope, SharingStarted.Eagerly, WorkspaceEnvironment.DEVICE)

    /** Remote options are selectable only when they are configured in settings. */
    val instaboxReady: StateFlow<Boolean> = remoteEnvironmentSettings.instaboxConfigFlow
        .map { it.isReady }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val e2bReady: StateFlow<Boolean> = remoteEnvironmentSettings.e2bConfigFlow
        .map { it.isReady }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    fun selectEnvironment(environment: WorkspaceEnvironment) {
        val workspace = repository.current.value ?: return
        viewModelScope.launch {
            runCatching { environmentRepository.set(workspace.path, environment) }
        }
    }

    /** Local execution mode (non-remote SSH): Only in local mode can you add an external local directory workspace. */
    val isLocalMode: StateFlow<Boolean> = executionModeHolder.mode
        .map { it != ExecutionMode.REMOTE_SSH }
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)

    /** Remote workspace initialization failure prompt (root path/default workspace creation failed). */
    val initError: StateFlow<String?> = repository.initError

    /** Failed to add an external local workspace (directory cannot be written/resolved, etc.). */
    val addError: StateFlow<String?> = repository.addError
    val externalWarningDismissed: StateFlow<Boolean> = repository.externalWarningDismissed
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** Whether to delete the chat history of the external local workspace when removing it (for deletion confirmation copy). */
    val deleteExternalWorkspaceSessions: StateFlow<Boolean> = repository.deleteExternalWorkspaceSessionsFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** Consumption initialization error prompts to avoid repeated Toast popping. */
    fun consumeInitError() {
        repository.consumeInitError()
    }

    /** Consumption prompt for failure to add external workspace to avoid repeated Toast pop-ups. */
    fun consumeAddError() {
        repository.consumeAddError()
    }

    init {
        viewModelScope.launch { runCatching { repository.initialize() } }
        // Reload workspace list after mode switch (local File.listFiles ↔ remote SFTP ls).
        // drop(1) skips the first frame (init has been adjusted to initialize) and only responds to subsequent switches.
        viewModelScope.launch {
            executionModeHolder.mode.drop(1).distinctUntilChanged().collect {
                runCatching { repository.initialize() }
            }
        }
    }

    fun selectWorkspace(name: String) = viewModelScope.launch {
        runCatching { repository.selectWorkspace(name) }
    }

    fun createWorkspace(name: String, onResult: (Workspace?) -> Unit = {}) = viewModelScope.launch {
        val ws = runCatching { repository.createWorkspace(name) }.getOrNull()
        onResult(ws)
    }

    /** Refresh external workspace availability before opening the panel (the list and current selection are updated in time after the memory card is removed and inserted). */
    fun refreshAvailability() = viewModelScope.launch {
        runCatching { repository.refreshAvailability() }
    }

    fun setExternalWarningDismissed(dismissed: Boolean) = viewModelScope.launch {
        runCatching { repository.setExternalWarningDismissed(dismissed) }
    }

    /** The device directory selected by the registered user is an external local workspace and will not be automatically switched; the caller must go through the confirmation process for switching. */
    fun addExternalWorkspace(uri: Uri, onResult: (Workspace?) -> Unit = {}) = viewModelScope.launch {
        val ws = runCatching { repository.addExternalWorkspace(uri) }.getOrNull()
        onResult(ws)
    }

    fun deleteWorkspace(name: String) = viewModelScope.launch {
        runCatching { repository.deleteWorkspace(name) }
    }
}
