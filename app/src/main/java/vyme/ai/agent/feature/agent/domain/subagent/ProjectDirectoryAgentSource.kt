package vyme.ai.agent.feature.agent.domain.subagent

import vyme.ai.agent.feature.workspace.domain.FileAccessProvider
import vyme.ai.agent.feature.workspace.domain.WorkspacePathMapper
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Project-level subagent definition source: `<projectRoot>/.vyme/agents/`, it follows the workspace and can be tracked by git.
 * Access via [FileAccessProvider] using the container path: locally mapped to the host workspace, and remotely via SSH to the remote workspace.
 */
@Singleton
class ProjectDirectoryAgentSource @Inject constructor(
    private val fileAccess: FileAccessProvider
) : AgentDefinitionSource {

    val agentsRoot: String = "${WorkspacePathMapper.CONTAINER_ROOT}/.vyme/agents"

    override fun listDefinitions(): List<AgentDefinition> =
        AgentDefinitionDirectoryScanner.scan(fileAccess, agentsRoot)
}
