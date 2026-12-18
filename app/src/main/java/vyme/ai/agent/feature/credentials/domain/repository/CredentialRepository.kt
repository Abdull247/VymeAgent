package vyme.ai.agent.feature.credentials.domain.repository

import vyme.ai.agent.feature.credentials.domain.model.GitCredential
import kotlinx.coroutines.flow.Flow

/**
 * Git credential repository. Credentials are injected according to [GitCredential.host] matching: parse the current remote host before push/pull.
 * Call [findForHost] to get the token of the corresponding account.
 */
interface CredentialRepository {
    fun getAll(): Flow<List<GitCredential>>

    /** Prioritizes the default credentials. If there is no default, fallback to any one of the host. Called by the injection link. */
    suspend fun findForHost(host: String): GitCredential?

    suspend fun save(credential: GitCredential)

    suspend fun delete(id: String)
}
