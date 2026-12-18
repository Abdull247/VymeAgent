package vyme.ai.agent.feature.credentials.domain.model

/** A Git remote warehouse credential (one for each host, the id is host in lowercase). No Android dependencies. */
data class GitCredential(
    val id: String,
    val host: String,
    val username: String,
    val token: String
)