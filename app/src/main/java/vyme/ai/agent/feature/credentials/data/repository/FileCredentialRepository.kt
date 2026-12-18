package vyme.ai.agent.feature.credentials.data.repository

import android.content.Context
import android.util.Base64
import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.credentials.domain.model.GitCredential
import vyme.ai.agent.feature.credentials.domain.repository.CredentialRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton

/**
 * File implementation of git credentials (true source = `filesDir/vyme/git-credentials`, inside container `/root/.vyme/git-credentials`). The
 *
 * file adopts the git-credential-store standard format: `https://user:token@host` per line, one for each host (save the same host to overwrite the old value),
 * is read directly by `credential.helper=store` of the container/remote server, and the UI and git share the same copy.
 * The memory is cached by StateFlow, and write operations (save/delete) are refreshed after atomic placement.
 */
@Singleton
class FileCredentialRepository @Inject constructor(
    @param:ApplicationContext private val context: Context
) : CredentialRepository {

    private companion object {
        const val TAG = "FileCredentialRepo"
        const val VYME_DIR = "vyme"
        const val CREDENTIALS_NAME = "git-credentials"
    }

    private val credentialsFile: File get() = File(File(context.filesDir, VYME_DIR), CREDENTIALS_NAME)

    private val mutex = Mutex()

    private val _credentials = MutableStateFlow(parse(credentialsFile))
    override fun getAll(): Flow<List<GitCredential>> = _credentials

    override suspend fun findForHost(host: String): GitCredential? {
        val normalized = host.trim().lowercase()
        if (normalized.isEmpty()) return null
        return _credentials.value.firstOrNull { it.host == normalized }
    }

    override suspend fun save(credential: GitCredential) = mutex.withLock {
        val host = credential.host.trim().lowercase()
        if (host.isEmpty()) return@withLock
        val updated = _credentials.value
            .filterNot { it.host == host } +
            GitCredential(id = host, host = host, username = credential.username.trim(), token = credential.token)
        writeFile(updated)
        _credentials.value = updated
        FileLogger.i(TAG, "Save credentials host=$host user=${credential.username}")
    }

    override suspend fun delete(id: String) = mutex.withLock {
        val updated = _credentials.value.filterNot { it.id == id }
        writeFile(updated)
        _credentials.value = updated
        FileLogger.i(TAG, "Delete credentials id=$id")
    }

    /** Parse the git-credentials file; skip lines with abnormal formats. */
    private fun parse(file: File): List<GitCredential> {
        if (!file.isFile) return emptyList()
        return runCatching {
            // The file content is an encoded string "completely reversed after base64"; when decoding fails (old version plaintext), it will be processed as the original text.
            val content = tryDecode(file.readText()) ?: file.readText()
            content.lines().mapNotNull { line ->
                val trimmed = line.trim()
                if (trimmed.isEmpty()) return@mapNotNull null
                // https://user:token@host
                val at = trimmed.lastIndexOf('@')
                if (at < 0) return@mapNotNull null
                val host = trimmed.substring(at + 1).trim().lowercase()
                val cred = trimmed.substring(0, at)
                val rest = cred.substringAfter("://", "")
                val sep = rest.indexOf(':')
                if (sep < 0) return@mapNotNull null
                val username = URLDecoder.decode(rest.substring(0, sep), "UTF-8")
                val token = URLDecoder.decode(rest.substring(sep + 1), "UTF-8")
                if (host.isEmpty() || username.isEmpty()) null
                else GitCredential(id = host, host = host, username = username, token = token)
            }
        }.getOrElse {
            FileLogger.w(TAG, "Failed to parse git-credentials: ${it.message}")
            emptyList()
        }
    }

    /** Write files in git-credentials format (write .tmp first and then rename to avoid git reading half of the file). */
    private fun writeFile(list: List<GitCredential>) {
        val sb = StringBuilder()
        list.sortedBy { it.host }.forEach { c ->
            sb.append("https://")
                .append(enc(c.username)).append(':').append(enc(c.token))
                .append('@').append(c.host)
                .append('\n')
        }
        credentialsFile.parentFile?.mkdirs()
        val tmp = File(credentialsFile.parentFile, "${credentialsFile.name}.tmp")
        val encoded = encode(sb.toString())
        tmp.writeText(encoded)
        if (credentialsFile.exists()) credentialsFile.delete()
        if (!tmp.renameTo(credentialsFile)) {
            credentialsFile.writeText(encoded)
            tmp.delete()
        }
    }

    private fun enc(part: String): String = URLEncoder.encode(part, "UTF-8")

    /** Encoding: base64 and then reverse the entire file, so that the file is not plain text that can be directly echoed (obfuscated, not encrypted). */
    private fun encode(plain: String): String =
        Base64.encodeToString(plain.toByteArray(Charsets.UTF_8), Base64.NO_WRAP).reversed()

    /** Decode the encoding string; return null if it is not in this format (such as old plaintext). */
    private fun tryDecode(text: String): String? = runCatching {
        String(Base64.decode(text.reversed(), Base64.DEFAULT), Charsets.UTF_8)
    }.getOrNull()

    /** Migrate the old cleartext credential files to the encoded format (idempotent). */
    suspend fun migrateToEncoded() = mutex.withLock {
        if (!credentialsFile.isFile) return@withLock
        val raw = runCatching { credentialsFile.readText() }.getOrNull() ?: return@withLock
        if (tryDecode(raw) != null) return@withLock
        writeFile(_credentials.value)
        FileLogger.i(TAG, "Migrated clear text git credentials to encoded format")
    }
}