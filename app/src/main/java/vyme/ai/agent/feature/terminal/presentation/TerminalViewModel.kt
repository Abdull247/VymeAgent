package vyme.ai.agent.feature.terminal.presentation

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import vyme.ai.agent.R
import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.agent.domain.container.ContainerInitState
import vyme.ai.agent.feature.agent.domain.container.LinuxContainerEngine
import vyme.ai.agent.feature.settings.data.repository.ExecutionMode
import vyme.ai.agent.feature.settings.data.repository.ExecutionModeHolder
import vyme.ai.agent.feature.terminal.domain.RemoteTerminalSessionManager
import vyme.ai.agent.feature.terminal.domain.TerminalSessionManager
import vyme.ai.agent.feature.terminal.presentation.component.TerminalKeyModifiers
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import vyme.ai.agent.feature.terminal.data.repository.TerminalSettings
import vyme.ai.agent.feature.terminal.data.repository.TerminalSettingsRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Thin viewing layer for terminal pages.
 *
 * The ownership of the session is in [TerminalSessionManager] (Singleton). This ViewModel only forwards UI operations and exposes its state flow.
 * **Does not hold or destroy any sessions** - This is the key to "resident in the background": when leaving the terminal page and causing this VM to be onCleared,
 * The session is still held by the manager and continues to run in the background. It can be reused directly when you return to the terminal page next time.
 */
@HiltViewModel
class TerminalViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val localManager: TerminalSessionManager,
    private val remoteManager: RemoteTerminalSessionManager,
    private val modeHolder: ExecutionModeHolder,
    private val containerEngine: LinuxContainerEngine,
    private val terminalSettingsRepository: TerminalSettingsRepository
) : ViewModel() {

    private companion object { const val TAG = "TerminalViewModel" }

    private fun isRemote() = modeHolder.currentMode() == ExecutionMode.REMOTE_SSH

    /** Whether it is currently in remote SSH mode (the UI hides the local container-specific entrance, such as environment tools). */
    val isRemoteMode: Boolean get() = isRemote()

    /** The overall status of the container preparation phase: only used for Loading/Error prompts before the first label is created. */
    sealed interface PrepareState {
        data object Loading : PrepareState
        data object Ready : PrepareState
        data class Error(val message: String) : PrepareState
    }

    private val _prepareState = MutableStateFlow<PrepareState>(PrepareState.Loading)
    val prepareState: StateFlow<PrepareState> = _prepareState.asStateFlow()

    /** Creating a new label: Establishing a shell channel in SSH mode requires waiting for the server to respond. The UI will display a waiting animation accordingly and intercept repeated clicks. */
    private val _creatingTab = MutableStateFlow(false)
    val creatingTab: StateFlow<Boolean> = _creatingTab.asStateFlow()

    /** Real-time progress of container initialization (decompression/deployment/packaging), which is used to display fine-grained copywriting during the Loading stage. */
    val containerInit: StateFlow<ContainerInitState> = containerEngine.initProgress

    val tabs get() = if (isRemote()) remoteManager.tabs else localManager.tabs
    val activeTabId get() = if (isRemote()) remoteManager.activeTabId else localManager.activeTabId
    val revision get() = if (isRemote()) remoteManager.revision else localManager.revision

    /** Extra key row driven virtual modifier keys for TerminalView to read. */
    val modifiers = TerminalKeyModifiers()

    val terminalSettings: StateFlow<TerminalSettings> = terminalSettingsRepository.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), TerminalSettings())

    fun setTheme(themeId: String) {
        viewModelScope.launch { terminalSettingsRepository.setThemeId(themeId) }
    }

    fun setFontSize(sizeSp: Int) {
        viewModelScope.launch { terminalSettingsRepository.setFontSizeSp(sizeSp) }
    }

    fun setCursorStyle(style: Int) {
        viewModelScope.launch { terminalSettingsRepository.setCursorStyle(style) }
    }

    fun setFontPath(path: String) {
        viewModelScope.launch { terminalSettingsRepository.setFontPath(path) }
    }

    init {
        prepare()
    }

    /** Enter the terminal page: Make sure there is at least one tab (the first time you will unzip the container or connect to SSH). */
    fun prepare() {
        viewModelScope.launch {
            _prepareState.value = PrepareState.Loading
            try {
                if (isRemote()) remoteManager.ensureInitialTab() else localManager.ensureInitialTab()
                _prepareState.value = PrepareState.Ready
            } catch (e: Exception) {
                FileLogger.e(TAG, "Terminal preparation failed", e)
                _prepareState.value = PrepareState.Error(e.message ?: context.getString(R.string.terminal_prepare_error_unknown))
            }
        }
    }

    fun newTab() {
        if (_creatingTab.value) return
        _creatingTab.value = true
        viewModelScope.launch {
            try {
                if (isRemote()) remoteManager.createInteractiveTab() else localManager.createInteractiveTab()
            } catch (e: Exception) {
                FileLogger.e(TAG, "Failed to create new label", e)
            } finally {
                _creatingTab.value = false
            }
        }
    }

    fun activate(id: String) = if (isRemote()) remoteManager.activate(id) else localManager.activate(id)

    fun closeTab(id: String) = if (isRemote()) remoteManager.closeTab(id) else localManager.closeTab(id)

    /** Close all terminal tabs (called before switching workspaces). */
    fun closeAllTabs() {
        (if (isRemote()) remoteManager.tabs else localManager.tabs).value.map { it.id }.forEach { closeTab(it) }
    }

    /** Write text to the currently active tab (extra key row: arrow keys/Tab, etc.). */
    fun write(text: String) = if (isRemote()) remoteManager.writeToActive(text) else localManager.writeToActive(text)

    /** Write raw bytes to the currently active tag (send control characters such as Ctrl-C=0x03, Ctrl-D=0x04). */
    fun writeBytes(vararg bytes: Int) = if (isRemote()) remoteManager.writeBytesToActive(*bytes) else localManager.writeBytesToActive(*bytes)

    // Note: Deliberately not destroy the session in onCleared - the session is owned by the Singleton manager and needs to stay in the background.
}
