package vyme.ai.agent.feature.agent.domain.subagent

import vyme.ai.agent.feature.workspace.domain.FileAccessProvider
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Global subagent definition source: `~/.vyme/agents`, shared across projects. Access via [FileAccessProvider] with the container path,
 * follows the current execution environment - local mode falls into App private `filesDir/vyme/agents` (in the container `/root/.vyme/agents`),
 * In remote mode, log into `.vyme/agents` under the server user’s home via SSH. The remote is an independent execution environment, and reading and writing are based on the remote end.
 */
@Singleton
class GlobalDirectoryAgentSource @Inject constructor(
    private val fileAccess: FileAccessProvider
) : AgentDefinitionSource {

    val agentsRoot: String = "~/.vyme/agents"

    override fun listDefinitions(): List<AgentDefinition> =
        AgentDefinitionDirectoryScanner.scan(fileAccess, agentsRoot)
}
