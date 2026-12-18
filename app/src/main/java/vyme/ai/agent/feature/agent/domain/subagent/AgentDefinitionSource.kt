package vyme.ai.agent.feature.agent.domain.subagent

import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.workspace.domain.FileAccessProvider

/** Subagent definition source: `*.md` in a directory, one agent per file. */
interface AgentDefinitionSource {
    fun listDefinitions(): List<AgentDefinition>
}

/** Directory scanning: only take the top-level `*.md` to avoid mistaking irrelevant content such as skill directories for agent definitions. */
internal object AgentDefinitionDirectoryScanner {
    private const val TAG = "AgentDefinitionScanner"

    /**
     * scans the top level `*.md` under [root], one definition per file. If the directory does not exist, an empty list is returned;
     * When the scanning process is abnormal (IO failure, remote workspace is not connected, etc.), it is downgraded to an empty list and logged, and is not thrown upward.
     */
    fun scan(provider: FileAccessProvider, root: String): List<AgentDefinition> = runCatching {
        if (!provider.isDirectory(root)) return@runCatching emptyList()
        val base = root.trimEnd('/')
        val paths = provider.listFiles(root)
            .filter { !it.isDirectory && it.name.endsWith(".md", ignoreCase = true) }
            .map { "$base/${it.name}" }
        if (paths.isEmpty()) return@runCatching emptyList()
        // One batch read (one su round trip on the ROOT channel), replacing N sub-processes of parse one by one.
        val contents = provider.readFiles(paths)
        paths.mapNotNull { path -> contents[path]?.let { AgentDefinitionParser.parseText(it, path) } }
            .sortedBy { it.name.lowercase() }
    }.getOrElse { e ->
        FileLogger.w(TAG, "Failed to scan subagent definition directory: $root", e)
        emptyList()
    }
}
