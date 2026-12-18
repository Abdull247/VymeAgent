package vyme.ai.agent.feature.agent.domain.skill

import vyme.ai.agent.feature.workspace.domain.FileAccessProvider
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Global skill source: `~/.vyme/skills`, shared across projects. Access via [FileAccessProvider] with the container path,
 * follows the current execution environment - local mode falls into App private `filesDir/vyme/skills` (in the container `/root/.vyme/skills`),
 * In remote mode, log into `.vyme/skills` under the server user’s home via SSH. The remote is an independent execution environment, and reading and writing are based on the remote end.
 */
@Singleton
class GlobalDirectorySkillSource @Inject constructor(
    private val fileAccess: FileAccessProvider
) : SkillSource {

    val skillsRoot: String = "~/.vyme/skills"

    override fun listSkills(): List<Skill> = SkillDirectoryScanner.scan(fileAccess, skillsRoot)

    override fun loadInstructions(name: String): String? =
        SkillDirectoryScanner.locateAndRead(fileAccess, skillsRoot, name)
}
