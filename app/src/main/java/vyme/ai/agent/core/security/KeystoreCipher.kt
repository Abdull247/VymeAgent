package vyme.ai.agent.core.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Symmetric encryption of sensitive data: the key is stored in Android Keystore (not exportable, protected by hardware when TEE is present),
 * Data is encrypted with AES-256-GCM. Used for fields such as passwords/API Keys in private key files and databases.
 *
 * The key is bound to the device: the ciphertext cannot be decoded after clearing the application data and directly copying the data directory after switching devices, which is an expected cost;
 * Migrate backups across devices (the backups are exported as clear text and re-encrypted according to the new device key when imported).
 *
 * Plaintext compatible: The decryption entry returns non-ciphertext input as it is, which facilitates the smooth migration of old plaintext data.
 */
object KeystoreCipher {
    private const val TAG = "KeystoreCipher"
    private const val PROVIDER = "AndroidKeyStore"
    private const val ALIAS = "vyme_secret_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128
    private const val IV_LEN = 12

    /** String ciphertext prefix; values ​​without this prefix are treated as old plaintext. */
    private const val STRING_PREFIX = "VYMEENC1:"

    /** Byte ciphertext file header; used to distinguish encrypted files from old plaintext files. */
    private val BYTE_MAGIC = "VYMEENC1\u0000".toByteArray(Charsets.US_ASCII)

    private val lock = Any()

    private fun secretKey(): SecretKey = synchronized(lock) {
        val keyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (keyStore.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey ?: run {
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
            generator.init(
                KeyGenParameterSpec.Builder(
                    ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
            )
            generator.generateKey()
        }
    }

    fun encryptBytes(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plain)
        return BYTE_MAGIC + iv + ciphertext
    }

    fun isEncryptedBytes(bytes: ByteArray): Boolean =
        bytes.size >= BYTE_MAGIC.size + IV_LEN && BYTE_MAGIC.indices.all { bytes[it] == BYTE_MAGIC[it] }

    fun decryptBytes(encrypted: ByteArray): ByteArray {
        require(isEncryptedBytes(encrypted)) { "Not encrypted data" }
        return runCatching {
            val iv = encrypted.copyOfRange(BYTE_MAGIC.size, BYTE_MAGIC.size + IV_LEN)
            val ciphertext = encrypted.copyOfRange(BYTE_MAGIC.size + IV_LEN, encrypted.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.doFinal(ciphertext)
        }.getOrElse { e ->
            // The ciphertext cannot be decrypted when the key expires (clear application data/switch direct copy/Keystore reset/cross-package migration).
            // must be downgraded to null rather than thrown - the caller is mostly in Room Flow's map, and an exception will cause
            // The entire Flow crashed and fell to the uncaught processor, causing the process to crash directly (recurred online on 2026-10-04).
            vyme.ai.agent.core.util.FileLogger.e(
                TAG, "Failed to decrypt bytes (key not available), downgraded to NULL: ${e.javaClass.simpleName}: ${e.message}"
            )
            ByteArray(0)
        }
    }

    fun isEncryptedString(value: String?): Boolean = value != null && value.startsWith(STRING_PREFIX)

    /** Encrypt the string; return the empty string as it is to avoid turning "unfilled" into non-empty ciphertext. */
    fun encryptString(plain: String): String {
        if (plain.isEmpty()) return plain
        return STRING_PREFIX + Base64.getEncoder().encodeToString(encryptBytes(plain.toByteArray(Charsets.UTF_8)))
    }

    /** Decrypt the string; return the non-ciphertext (old plaintext) unchanged. Downgrades to an empty concatenated record when the key expires (see [decryptBytes]). */
    fun decryptString(value: String): String {
        if (!isEncryptedString(value)) return value
        return runCatching {
            val body = Base64.getDecoder().decode(value.removePrefix(STRING_PREFIX))
            String(decryptBytes(body), Charsets.UTF_8)
        }.getOrElse { e ->
            vyme.ai.agent.core.util.FileLogger.e(
                TAG, "Failed to decrypt string (key not available), downgraded to empty string: ${e.javaClass.simpleName}: ${e.message}"
            )
            ""
        }
    }
}
