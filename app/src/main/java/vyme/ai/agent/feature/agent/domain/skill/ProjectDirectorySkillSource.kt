package vyme.ai.agent.feature.agent.domain.skill

import vyme.ai.agent.feature.workspace.domain.FileAccessProvider
import vyme.ai.agent.feature.workspace.domain.WorkspacePathMapper
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Project-level skills source: `<projectRoot>/.vyme/skills/`, follow the workspace and can be tracked by git.
 * Access via [FileAccessProvider] using the container path: locally mapped to the host workspace, and remotely via SSH to the remote workspace.
 */
@Singleton
class ProjectDirectorySkillSource @Inject constructor(
    private val fileAccess: FileAccessProvider
) : SkillSource {

    val skillsRoot: String = "${WorkspacePathMapper.CONTAINER_ROOT}/.vyme/skills"

    override fun listSkills(): List<Skill> = SkillDirectoryScanner.scan(fileAccess, skillsRoot)

    override fun loadInstructions(name: String): String? =
        SkillDirectoryScanner.locateAndRead(fileAccess, skillsRoot, name)
}
