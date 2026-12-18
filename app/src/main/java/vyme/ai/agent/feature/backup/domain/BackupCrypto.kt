package vyme.ai.agent.feature.backup.domain

import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Symmetric encryption of backup files: PBKDF2WithHmacSHA256 derived key + chunked AES/GCM/NoPadding.
 *
 * Android's AES/GCM (Conscrypt's OpenSSLAeadCipher) does not support streaming output: `Cipher.update` always returns an empty array,
 * saves all the fed data into the internal buffer, and outputs it all at once until `doFinal`. Therefore, it is impossible to write large files by "multiple updates"——
 * The entire plaintext will be piled in the cipher. Here, the plaintext is cut into fixed-size blocks, and an independent AES-GCM (STREAM structure) is performed on each block:
 *
 * - Only one key (random salt) is derived for the entire file. Each block nonce = random 8-byte base value || block sequence number (4 bytes), ensuring that the same key does not reuse nonces;
 * - Each block writes "whether it is the last block" into AAD. The reader must read the last block to prevent the ciphertext from being truncated; the block serial number is bound by the nonce, and rearrangement/block replacement will cause tag verification to fail;
 * - The output of each doFinal block is bounded, and the memory peak is independent of the total backup size.
 *
 * The file header is [MAGIC] + version number + salt + nonce base value, followed by the chunking sequence. Files without MAGIC at the beginning are treated as old versions
 * "salt + IV + single GCM" format decryption ([decryptLegacy]), old encrypted backups can still be imported.
 *
 * The password is not written down or memorized. GCM has its own integrity check, and decryption throws [BackupDecryptionException] when the password is incorrect or the file is tampered with.
 */
class BackupDecryptionException(cause: Throwable? = null) : IllegalArgumentException(
    "Wrong backup passphrase, or the encrypted backup file is corrupted; leave the passphrase empty if the backup is not encrypted",
    cause
)

object BackupCrypto {
    private const val ITERATIONS = 210_000
    private const val KEY_LEN_BITS = 256
    private const val GCM_TAG_BITS = 128
    private const val TAG_BYTES = GCM_TAG_BITS / 8

    /** The size of each block of plaintext; each block performs GCM independently, and the output of a single doFinal is bounded. */
    private const val CHUNK_SIZE = 256 * 1024

    private val MAGIC = "VYMEBK".toByteArray(Charsets.US_ASCII)
    private const val FORMAT_VERSION = 0x02
    private const val NONCE_BASE_LEN = 8

    const val SALT_LEN = 16

    /** Single GCM IV length in legacy format; only used by [decryptLegacy]. */
    const val IV_LEN = 12

    private val random = SecureRandom()

    internal fun deriveKey(password: CharArray, salt: ByteArray): SecretKey {
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val spec = PBEKeySpec(password, salt, ITERATIONS, KEY_LEN_BITS)
        val tmp = factory.generateSecret(spec)
        return SecretKeySpec(tmp.encoded, "AES")
    }

    /** Block nonce: random base value (8 bytes) + big endian block number (4 bytes), 96 bits in total. */
    private fun chunkNonce(nonceBase: ByteArray, index: Long): ByteArray {
        val nonce = ByteArray(nonceBase.size + 4)
        System.arraycopy(nonceBase, 0, nonce, 0, nonceBase.size)
        val o = nonceBase.size
        nonce[o] = (index ushr 24).toByte()
        nonce[o + 1] = (index ushr 16).toByte()
        nonce[o + 2] = (index ushr 8).toByte()
        nonce[o + 3] = index.toByte()
        return nonce
    }

    private fun aad(isLast: Boolean): ByteArray = byteArrayOf((if (isLast) 1 else 0).toByte())

    /** Streaming encryption: Write the v2 file header first, and then encrypt [input] into blocks and write it into [output]. */
    fun encryptStream(input: InputStream, output: OutputStream, password: CharArray) {
        val salt = ByteArray(SALT_LEN).also { random.nextBytes(it) }
        val nonceBase = ByteArray(NONCE_BASE_LEN).also { random.nextBytes(it) }
        output.write(MAGIC)
        output.write(FORMAT_VERSION)
        output.write(salt)
        output.write(nonceBase)

        val key = deriveKey(password, salt)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val buffer = ByteArray(CHUNK_SIZE)
        var pending = -1
        var index = 0L
        while (true) {
            var n = 0
            if (pending >= 0) {
                buffer[0] = pending.toByte()
                pending = -1
                n = 1
            }
            n += readUpTo(input, buffer, n, CHUNK_SIZE - n)

            // When reading a whole block, you need to pre-read 1 byte to determine whether it is the last block. The extra bytes are left at the beginning of the next block.
            val isLast: Boolean
            if (n < CHUNK_SIZE) {
                isLast = true
            } else {
                val b = input.read()
                if (b < 0) isLast = true else { pending = b; isLast = false }
            }

            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, chunkNonce(nonceBase, index)))
            cipher.updateAAD(aad(isLast))
            val chunk = cipher.doFinal(buffer, 0, n)
            output.write(if (isLast) 1 else 0)
            writeInt(output, chunk.size)
            output.write(chunk)

            if (isLast) break
            index++
            check(index <= 0xFFFFFFFFL) { "Backup file is too large for the encryption format" }
        }
        output.flush()
    }

    /** Streaming decryption: v2 files are decrypted in chunks, and the rest are decrypted compatible with the old format (single GCM). */
    fun decryptStream(input: InputStream, output: OutputStream, password: CharArray) {
        val header = readFully(input, MAGIC.size + 1)
        var isV2 = true
        for (i in MAGIC.indices) {
            if (header[i] != MAGIC[i]) {
                isV2 = false
                break
            }
        }
        if (!isV2) {
            decryptLegacy(input, output, password, header)
            return
        }
        if (header[MAGIC.size].toInt() != FORMAT_VERSION) {
            throw IllegalArgumentException("Unsupported encrypted backup file version")
        }

        val salt = readFully(input, SALT_LEN)
        val nonceBase = readFully(input, NONCE_BASE_LEN)
        val key = deriveKey(password, salt)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        var index = 0L
        while (true) {
            val flag = input.read()
            if (flag < 0) throw IllegalArgumentException("Encrypted backup file is truncated")
            val len = readInt(input)
            if (len < TAG_BYTES || len > CHUNK_SIZE + TAG_BYTES) {
                throw IllegalArgumentException("Encrypted backup file is corrupted")
            }
            val chunk = readFully(input, len)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, chunkNonce(nonceBase, index)))
            cipher.updateAAD(aad(flag == 1))
            val plain = try {
                cipher.doFinal(chunk)
            } catch (e: BadPaddingException) {
                throw BackupDecryptionException(e)
            }
            output.write(plain)
            if (flag == 1) break
            index++
            check(index <= 0xFFFFFFFFL) { "Encrypted backup file is corrupted" }
        }
        output.flush()
    }

    /** Old format: salt + IV + single-shot AES-GCM. Only for encrypted backups compatible with legacy exports. */
    private fun decryptLegacy(input: InputStream, output: OutputStream, password: CharArray, header: ByteArray) {
        val salt = ByteArray(SALT_LEN)
        val fromHeader = minOf(header.size, SALT_LEN)
        System.arraycopy(header, 0, salt, 0, fromHeader)
        if (fromHeader < SALT_LEN) readFully(input, salt, fromHeader, SALT_LEN - fromHeader)
        val iv = readFully(input, IV_LEN)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, deriveKey(password, salt), GCMParameterSpec(GCM_TAG_BITS, iv))
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            if (n > 0) output.write(cipher.update(buffer, 0, n))
        }
        try {
            output.write(cipher.doFinal())
        } catch (e: BadPaddingException) {
            throw BackupDecryptionException(e)
        }
        output.flush()
    }

    private fun writeInt(output: OutputStream, value: Int) {
        output.write(value ushr 24)
        output.write(value ushr 16)
        output.write(value ushr 8)
        output.write(value)
    }

    private fun readInt(input: InputStream): Int {
        val b0 = input.read()
        val b1 = input.read()
        val b2 = input.read()
        val b3 = input.read()
        if (b0 < 0 || b1 < 0 || b2 < 0 || b3 < 0) throw IllegalArgumentException("Encrypted backup file is truncated")
        return (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
    }

    /** Try to read full [len] bytes, and it will be less than [len] only when the stream ends. */
    private fun readUpTo(input: InputStream, buffer: ByteArray, offset: Int, len: Int): Int {
        var total = 0
        while (total < len) {
            val n = input.read(buffer, offset + total, len - total)
            if (n < 0) break
            total += n
        }
        return total
    }

    private fun readFully(input: InputStream, len: Int): ByteArray {
        val result = ByteArray(len)
        readFully(input, result, 0, len)
        return result
    }

    private fun readFully(input: InputStream, buffer: ByteArray, offset: Int, len: Int) {
        var read = 0
        while (read < len) {
            val n = input.read(buffer, offset + read, len - read)
            if (n < 0) throw IllegalArgumentException("Not a valid encrypted Vyme Agent backup file")
            read += n
        }
    }
}
