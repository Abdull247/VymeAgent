package vyme.ai.agent.feature.agent.domain.container

import android.content.Context
import vyme.ai.agent.core.security.KeystoreCipher
import vyme.ai.agent.core.util.FileLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import net.schmizz.sshj.SSHClient
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Encrypted reading and writing of SSH private key files: The private key is stored in the ciphertext encrypted by Keystore. When reading, it is decrypted in memory and handed over to sshj.
 *
 * Plaintext only exists in memory, and even if the process in the container reads the private key file, it is only ciphertext. Legacy plaintext files are lazily encrypted and written back on first read.
 */
@Singleton
class SshPrivateKeyStore @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    private companion object {
        const val TAG = "SshPrivateKeyStore"
    }

    /** Encrypt and write the private key file (overwriting the original content). */
    fun write(path: String, plain: ByteArray) {
        val file = File(path)
        file.parentFile?.mkdirs()
        file.writeBytes(KeystoreCipher.encryptBytes(plain))
    }

    /** Read the private key plaintext PEM: ciphertext is decrypted, the old plaintext is returned unchanged and written back with lazy encryption. */
    fun readPem(path: String): String {
        val file = File(path)
        val bytes = file.readBytes()
        if (!KeystoreCipher.isEncryptedBytes(bytes)) {
            // Old version of plain text file: This time, use it as plain text, and try to encrypt and write back (the connection will not be blocked if it fails).
            runCatching { file.writeBytes(KeystoreCipher.encryptBytes(bytes)) }
                .onFailure { FileLogger.w(TAG, "Private key plaintext migration encryption failed: ${file.name}", it) }
            return String(bytes, Charsets.UTF_8)
        }
        return String(KeystoreCipher.decryptBytes(bytes), Charsets.UTF_8)
    }

    /** Calculate the SHA-256 fingerprint of the private key corresponding to the public key; return null when the encrypted private key (password required) cannot be parsed. */
    fun fingerprint(pem: String): String? = try {
        val keyProvider = SSHClient().loadKeys(pem, null, null)
        sshHostKeyFingerprint(keyProvider.getPublic())
    } catch (e: Exception) {
        null
    }
}
