package vyme.ai.agent.feature.settings.data

import android.content.Context
import vyme.ai.agent.core.security.KeystoreCipher
import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.settings.data.local.dao.AIProviderDao
import vyme.ai.agent.feature.workspace.data.local.dao.RemoteConnectionDao
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Encrypt and write back sensitive fields of historical plaintext at one time: provider API Key (and proxy password, custom request header, script parameters),
 * Remote connection password/passphrase, SSH private key file. These fields were previously stored in clear text, and the existing data needs to be supplemented after Keystore encryption is changed.
 *
 * Idempotent: Encrypted fields are skipped and can be called repeatedly.
 */
@Singleton
class SecretEncryptionMigrator @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val aiProviderDao: AIProviderDao,
    private val remoteConnectionDao: RemoteConnectionDao
) {
    private companion object {
        const val TAG = "SecretEncryptionMigrator"
    }

    suspend fun migrateIfNeeded() = withContext(Dispatchers.IO) {
        runCatching { migrateProviders() }.onFailure { FileLogger.w(TAG, "Failed to migrate provider sensitive fields", it) }
        runCatching { migrateConnections() }.onFailure { FileLogger.w(TAG, "Failed to migrate connection sensitive fields", it) }
        runCatching { migrateSshKeys() }.onFailure { FileLogger.w(TAG, "Failed to migrate SSH private key file", it) }
    }

    /** If it is encrypted, it will be returned as is, if it is not encrypted, it will be encrypted (idempotent). */
    private fun enc(value: String): String =
        if (KeystoreCipher.isEncryptedString(value)) value else KeystoreCipher.encryptString(value)

    private suspend fun migrateProviders() {
        val providers = aiProviderDao.getAllProvidersOnce()
        val migrated = providers.map { p ->
            p.copy(
                apiKey = enc(p.apiKey),
                apiKeys = enc(p.apiKeys),
                proxyPassword = enc(p.proxyPassword),
                customHeaders = enc(p.customHeaders),
                scriptParams = enc(p.scriptParams)
            )
        }
        if (migrated != providers) {
            aiProviderDao.insertAllProviders(migrated)
            FileLogger.i(TAG, "has encrypted sensitive fields of ${providers.size} providers")
        }
    }

    private suspend fun migrateConnections() {
        val connections = remoteConnectionDao.getAllConnectionsOnce()
        val migrated = connections.map { c ->
            c.copy(
                authData = if (c.authType.equals("PASSWORD", ignoreCase = true)) enc(c.authData) else c.authData,
                passphrase = c.passphrase?.let { enc(it) }
            )
        }
        if (migrated != connections) {
            remoteConnectionDao.insertAllConnections(migrated)
            FileLogger.i(TAG, "Encrypted sensitive fields of ${connections.size} connections")
        }
    }

    private fun migrateSshKeys() {
        val files = File(context.filesDir, "ssh_keys").listFiles() ?: return
        var count = 0
        files.forEach { file ->
            if (!file.isFile) return@forEach
            val bytes = runCatching { file.readBytes() }.getOrNull() ?: return@forEach
            if (!KeystoreCipher.isEncryptedBytes(bytes)) {
                runCatching { file.writeBytes(KeystoreCipher.encryptBytes(bytes)) }
                    .onSuccess { count++ }
                    .onFailure { FileLogger.w(TAG, "Failed to encrypt private key file: ${file.name}", it) }
            }
        }
        if (count > 0) FileLogger.i(TAG, "Encrypted $count SSH private key files")
    }
}
