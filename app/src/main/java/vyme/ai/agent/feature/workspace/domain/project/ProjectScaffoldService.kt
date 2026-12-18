package vyme.ai.agent.feature.workspace.domain.project

import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.git.domain.GitRepository
import vyme.ai.agent.feature.workspace.domain.FileAccessProvider
import vyme.ai.agent.feature.workspace.domain.WorkspacePathMapper
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Drop the disk template file at the root of the **currently selected** workspace, or execute `git init`.
 * The caller must first [vyme.ai.agent.feature.workspace.data.repository.WorkspaceRepository.selectWorkspace],
 * In this way, the cwd of [FileAccessProvider] and [GitRepository] both point to the new directory.
 */
@Singleton
class ProjectScaffoldService @Inject constructor(
    private val fileAccess: FileAccessProvider,
    private val gitRepository: GitRepository
) {
    /**
     * Write the native-xml skeleton into the current workspace (container path `~/workspace/...`).
     * @return List of relative paths written.
     */
    fun writeAndroidTemplate(spec: AndroidProjectSpec): List<String> {
        val files = AndroidTemplateRenderer.render(spec)
        for ((rel, content) in files) {
            val path = containerPath(rel)
            fileAccess.writeFile(path, content, overwrite = true)
        }
        FileLogger.i(TAG, "Write Android template ${files.size} files package=${spec.packageName}")
        return files.keys.sorted()
    }

    /**
     * executes `git init -b main` in the current workspace.
     * When the container is not ready, [GitRepository] throws an error, and the caller catches it and prompts the user.
     */
    suspend fun initGitRepo(): String = gitRepository.initRepo()

    private fun containerPath(relative: String): String {
        val trimmed = relative.trimStart('/')
        return if (trimmed.isEmpty()) WorkspacePathMapper.CONTAINER_ROOT
        else "${WorkspacePathMapper.CONTAINER_ROOT}/$trimmed"
    }

    private companion object {
        const val TAG = "ProjectScaffold"
    }
}
