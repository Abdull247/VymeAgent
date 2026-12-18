package vyme.ai.agent.feature.credentials.presentation

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import vyme.ai.agent.R
import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.agent.domain.container.RemoteSshConnection
import vyme.ai.agent.feature.credentials.data.CredentialInjectSettingsRepository
import vyme.ai.agent.feature.credentials.domain.model.GitCredential
import vyme.ai.agent.feature.credentials.domain.repository.CredentialRepository
import vyme.ai.agent.feature.git.domain.GitRepository
import vyme.ai.agent.feature.workspace.data.repository.WorkspaceRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Credential page UI layout: Credential CRUD + Submit signature (user.name/email) configuration.
 *
 * Submit signature read and write `git config` ([GitRepository.setUserIdentity] / [getUserName] / [getUserEmail]):
 * **Prioritize the project level** (current workspace ~/workspace/.git/config), if not, return to the global level (persistently mounted /root/.vyme/.gitconfig).
 * When typing `git config user.name` on the UI and the terminal, they read the same signature - priority project level, otherwise it will be withdrawn from the overall situation, and there will be no two sources of competition.
 */
@HiltViewModel
class CredentialViewModel @Inject constructor(
    private val credentialRepository: CredentialRepository,
    private val gitRepository: GitRepository,
    private val injectSettings: CredentialInjectSettingsRepository,
    private val remoteSshConnection: RemoteSshConnection,
    private val workspaceRepository: WorkspaceRepository,
    @param:ApplicationContext private val context: Context
) : ViewModel() {

    private companion object { const val TAG = "CredentialViewModel" }

    data class UiState(
        val credentials: List<GitCredential> = emptyList(),
        /** Container git config current user.name, used as the initial value of the edit box. */
        val userName: String = "",
        /** Container git config current user.email, used as the initial value of the edit box. */
        val userEmail: String = "",
        /** Container `git config --global` Actual user.name, echo "git actual value" (same origin as userName). */
        val globalUserName: String = "",
        /** The current remote.origin.url of container git config is used as the initial value of the warehouse address edit box. */
        val repoUrl: String = "",
        /** Switch status of "Automatically inject credentials into remote server" in remote mode (memorized independently by server). */
        val autoInjectEnabled: Boolean = false,
        /** Whether the server is entered for the first time in remote mode (not asked yet), the UI pops up a confirmation box accordingly. */
        val showAutoInjectPrompt: Boolean = false,
        /** Whether it is currently in remote mode (determines whether the switch is displayed). */
        val isRemote: Boolean = false,
        val toast: String? = null
    )

    // Status of non-reactive sources: signature, warehouse address, injection switch, toast read by git config. Credentials run the file repository flow.
    private val _extra = MutableStateFlow(Extra())
    private data class Extra(
        val userName: String = "",
        val userEmail: String = "",
        val globalUserName: String = "",
        val repoUrl: String = "",
        val autoInjectEnabled: Boolean = false,
        val showAutoInjectPrompt: Boolean = false,
        val isRemote: Boolean = false,
        val toast: String? = null
    )

    val state: StateFlow<UiState> = combine(credentialRepository.getAll(), _extra) { creds, extra ->
        UiState(
            credentials = creds,
            userName = extra.userName,
            userEmail = extra.userEmail,
            globalUserName = extra.globalUserName,
            repoUrl = extra.repoUrl,
            autoInjectEnabled = extra.autoInjectEnabled,
            showAutoInjectPrompt = extra.showAutoInjectPrompt,
            isRemote = extra.isRemote,
            toast = extra.toast
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, UiState())

    init {
        refreshIdentity()
        refreshAutoInjectState()
    }

    /** Read the current signature and warehouse address from the container git config and refresh the UI (the initial value of the edit box + the actual value is echoed). It can be re-entered and adjusted once to hold the terminal changes when entering the credentials page. */
    fun refreshIdentity() {
        viewModelScope.launch {
            runCatching {
                _extra.update {
                    it.copy(
                        userName = gitRepository.getUserName(),
                        userEmail = gitRepository.getUserEmail(),
                        globalUserName = gitRepository.getUserName(),
                        repoUrl = gitRepository.getRepoUrl()
                    )
                }
            }.onFailure { FileLogger.w(TAG, "Failed to read git global signature: ${it.message}") }
        }
    }

    fun saveCredential(credential: GitCredential) {
        viewModelScope.launch {
            try {
                credentialRepository.save(credential)
                syncInjectionIfEnabled() // Resynchronize to the remote server with injection enabled after the credentials are changed.
                toast(context.getString(R.string.credential_toast_saved))
            } catch (e: Exception) {
                FileLogger.e(TAG, "Failed to save credentials", e)
                toast(context.getString(R.string.credential_toast_save_failed, e.message))
            }
        }
    }

    fun deleteCredential(id: String) {
        viewModelScope.launch {
            credentialRepository.delete(id)
            syncInjectionIfEnabled() // After deleting the credentials, remove it from the remote injection file, otherwise the old credentials can still be used remotely.
            toast(context.getString(R.string.credential_toast_deleted))
        }
    }

    // ---------- Remote automatic injection switch ----------

    /** Current remote server ID (host:port hash); null in local mode/not connected. */
    private fun currentServerKey(): String? {
        val cfg = remoteSshConnection.config ?: return null
        return injectSettings.serverKey(cfg.host, cfg.port)
    }

    /** Press the current server refresh switch status and "Whether to ask for the first time". Called when entering the credentials page/connection change. */
    fun refreshAutoInjectState() {
        val key = currentServerKey()
        _extra.update {
            it.copy(
                isRemote = key != null,
                autoInjectEnabled = key?.let { k -> injectSettings.isAutoInjectEnabled(k) } ?: false,
                showAutoInjectPrompt = key?.let { k -> !injectSettings.hasAsked(k) } ?: false
            )
        }
    }

    /** User toggle switch: persistence + immediate injection/undoing. */
    fun setAutoInject(enabled: Boolean) {
        viewModelScope.launch {
            val key = currentServerKey() ?: return@launch
            injectSettings.setAutoInject(key, enabled)
            applyInjection(key, enabled)
            refreshAutoInjectState()
        }
    }

    /** Called after first asking pop-up window for selection: mark asked + apply selection. */
    fun dismissAutoInjectPrompt(enabled: Boolean) {
        viewModelScope.launch {
            val key = currentServerKey() ?: return@launch
            injectSettings.markAsked(key)
            injectSettings.setAutoInject(key, enabled)
            applyInjection(key, enabled)
            refreshAutoInjectState()
        }
    }

    /** Upload the remote injection configuration (credentials + includeIf-qualified gitconfig) when it is turned on, and revoke it when it is turned off. */
    private suspend fun applyInjection(key: String, enabled: Boolean) {
        if (!enabled) {
            remoteSshConnection.removeGitCredentialConfig()
            return
        }
        val creds = credentialRepository.getAll().first()
        val workspaceRoot = workspaceRepository.currentPath()
            .takeIf { it.isNotBlank() && it != "/" }
            ?: remoteSshConnection.config?.remoteWorkspacePath.orEmpty()
        remoteSshConnection.uploadGitCredentialConfig(creds, workspaceRoot)
    }

    /** If the current server has enabled injection after adding or deleting credentials, resynchronize to the remote. */
    private suspend fun syncInjectionIfEnabled() {
        val key = currentServerKey() ?: return
        if (injectSettings.isAutoInjectEnabled(key)) applyInjection(key, true)
    }

    /** Save the submission signature and warehouse address: run `git config` and write the corresponding key true source + refresh the echo. The UI and command line are in the same file. */
    fun saveUserIdentity(name: String, email: String, repoUrl: String) {
        viewModelScope.launch {
            try {
                gitRepository.setUserIdentity(name, email)
                gitRepository.setRepoUrl(repoUrl)
                refreshIdentity()
                toast(context.getString(R.string.credential_toast_identity_saved))
            } catch (e: Exception) {
                FileLogger.e(TAG, "Failed to save signature", e)
                toast(context.getString(R.string.credential_toast_save_failed, e.message))
            }
        }
    }

    fun consumeToast() = _extra.update { it.copy(toast = null) }

    private fun toast(msg: String) = _extra.update { it.copy(toast = msg) }
}
