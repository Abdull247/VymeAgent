package vyme.ai.agent.feature.agent.domain.container

import vyme.ai.agent.core.security.KeystoreCipher
import vyme.ai.agent.feature.settings.data.repository.ContainerSettingsRepository
import vyme.ai.agent.feature.settings.data.repository.normalizeRemoteWorkspacePath
import vyme.ai.agent.feature.workspace.data.local.dao.RemoteConnectionDao
import vyme.ai.agent.feature.workspace.data.local.entity.RemoteConnectionEntity
import vyme.ai.agent.feature.workspace.domain.remote.RemoteAuth
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The remote connection configuration parser corresponding to the currently activated container profile.
 *
 * Replace the old execution_mode_prefs connection parameter copy: activate profile changes, profile content changes (edit remote paths or change binding channels)
 * or connection table changes (change host/port/account password) will be re-parsed, and the output can be directly handed over to [RemoteSshConnection.connect]
 * [RemoteConnectionConfig], so the connection change takes effect immediately, and there is no need to switch containers and switch back.
 *
 * Only parse the authentication according to the authType of the connection itself: the password connection solves the password, the key connection solves the private key path and password,
 * Consistent with the SFTP channel for workspace synchronization.
 */
@Singleton
class ActiveRemoteConnectionResolver @Inject constructor(
    private val containerSettingsRepository: ContainerSettingsRepository,
    private val dao: RemoteConnectionDao,
    private val loginKeyStore: SshLoginKeyStore
) {
    /** Activate the connection configuration parsed by the profile; it is null when the local profile, channel is missing or the connection is deleted. */
    val activeConfigFlow: Flow<RemoteConnectionConfig?> = combine(
        containerSettingsRepository.activeProfileIdFlow,
        containerSettingsRepository.customProfilesFlow,
        dao.getAllConnections()
    ) { activeId, profiles, connections ->
        resolve(activeId, profiles, connections)
    }.distinctUntilChanged()

    private fun resolve(
        activeId: String,
        profiles: List<ContainerProfile>,
        connections: List<RemoteConnectionEntity>
    ): RemoteConnectionConfig? {
        val profile = profiles.firstOrNull { it.id == activeId }
            ?: ContainerProfile.BUILTIN_ALPINE.takeIf { it.id == activeId }
            ?: return null
        val ssh = profile.rootfsSource as? RootfsSource.RemoteSsh ?: return null
        val conn = connections.firstOrNull { it.id == ssh.connectionId } ?: return null
        val auth = if (conn.authType.equals("PASSWORD", ignoreCase = true)) {
            RemoteAuth.Password(KeystoreCipher.decryptString(conn.authData))
        } else {
            val passphrase = loginKeyStore.entries().firstOrNull { it.path == conn.authData }?.passphrase
                ?: conn.passphrase?.let { KeystoreCipher.decryptString(it) }
            RemoteAuth.PrivateKey(
                privateKeyPath = conn.authData,
                passphrase = passphrase
            )
        }
        return RemoteConnectionConfig(
            host = conn.host,
            port = conn.port,
            username = conn.username,
            auth = auth,
            remoteWorkspacePath = normalizeRemoteWorkspacePath(ssh.remoteWorkspacePath, conn.username)
        )
    }
}
