package vyme.ai.agent.feature.git.domain

import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.agent.domain.container.CommandEngine
import vyme.ai.agent.feature.git.domain.model.GitBranch
import vyme.ai.agent.feature.git.domain.model.GitCommit
import vyme.ai.agent.feature.git.domain.model.GitFileChange
import vyme.ai.agent.feature.git.domain.model.GitGraph
import vyme.ai.agent.feature.git.domain.model.GitGraphRef
import vyme.ai.agent.feature.git.domain.model.GraphCommit
import vyme.ai.agent.feature.git.domain.model.GitStash
import vyme.ai.agent.feature.git.domain.model.GitStatus
import vyme.ai.agent.feature.git.domain.model.GitTag
import vyme.ai.agent.feature.workspace.data.repository.WorkspaceRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "GitRepository"

/**
 * Execute the git command inside the container and parse the output.
 *
 * Commands are issued through [GitCommandEngine] - it ensures that git always runs in a complete environment with git binary
 * (local container, or remote Linux; the real machine ROOT channel will automatically fall back to the local container, because the Android system does not have git).
 * Without the agent tool chain/permission engine - the Git page is actively operated by the user. All output resolves to a pure domain model.
 *
 * The command is escaped parameter by parameter by [shellQuote] and then spelled into a single `git ...` string to `/bin/sh -c`, so the format string
 * `|`, `%(...)`, and paths containing spaces can all be passed safely.
 *
 * All commands with `-c core.quotepath=false`: git converts non-ASCII bytes in the path to octal escape by default
 * (non-ASCII names are escaped as octal byte sequences, e.g. `\344\270\255\346\226\207`), after turning it off, the UTF-8 original text will be output directly, and the Chinese directory/file names will no longer be garbled.
 */
@Singleton
class GitRepository @Inject constructor(
    private val engine: GitCommandEngine,
    private val workspaceRepository: WorkspaceRepository
) {
    private companion object {
        /** Submit the number of items loaded on each page of the topology map. The first batch and each "load more" take so many items. If you exceed the number, you need to scroll to the bottom and then pull. */
        const val GRAPH_PAGE_SIZE = 100

        /** The upper limit of file bytes allowed to be read on one side of diff: if it exceeds, the content will not be pulled, and it will be directly downgraded to "the file is too large". */
        const val MAX_DIFF_FILE_BYTES = 2L * 1024 * 1024
    }
    /**
     * Execute a `git` subcommand and return the combined stdout+stderr text. Only for read-only commands (status/branches/log/remote, etc.):
     * These rely on output parsing and fault tolerance. A non-zero git exit code will not cause the UI to misjudge (the parsing is empty). Credentials provided by `credential.helper=store`
     * is automatically injected via the credential file (see [vyme.ai.agent.feature.credentials.data.repository.FileCredentialRepository]),
     * Do not press command plug `http.extraHeader` here.
     * Each parameter is escaped by [shellQuote] single quotes, and values ​​containing spaces/special characters (commit messages, paths containing spaces, etc.) are passed safely.
     */
    private suspend fun git(
        vararg args: String
    ): String = gitRaw(args)

    /**
     * Execute a `git` **write** subcommand. The success or failure is determined based on the exit code: non-zero (real failure) throws [GitCommandFailureException]
     * carries git output text, and the upper layer [vyme.ai.agent.feature.git.presentation.GitViewModel.runAction] displays it accordingly
     * "Failure + Reason" instead of false positive success. Representative scenarios: unconfigured signature submission, unauthorized push, merge conflicts. Empty exit code (timeout/exception)
     * Also throw on failure to avoid silent success.
     */
    private suspend fun gitChecked(
        vararg args: String
    ): String = gitCheckedWithTimeout(CommandEngine.DEFAULT_TIMEOUT_MS, *args)

    private suspend fun gitCheckedWithTimeout(
        timeoutMs: Long,
        vararg args: String
    ): String {
        // Execute with no limit: the diff content/file content may far exceed the 40,000 character limit of the AI tool link.
        // Truncated placeholders will be mixed into the diff data stream and rendered into pseudo-diff lines by the UI.
        val result = engine.runCommandSyncUnbounded(buildGitCommand(args), workspaceRepository.currentPath(), timeoutMs)
        if (result.outputTruncated) throw GitOutputTooLargeException()
        if (result.exitCode == 0) return result.output
        throw GitCommandFailureException(result.output.ifBlank { "git exited with code ${result.exitCode}" })
    }

    /** Type the command and run (no exit code is determined), reuse [git] and [gitChecked]. */
    private suspend fun gitRaw(args: Array<out String>): String {
        val result = engine.runCommandSyncUnbounded(buildGitCommand(args), workspaceRepository.currentPath())
        if (result.outputTruncated) throw GitOutputTooLargeException()
        return result.output
    }

    /** is spelled out as a single command string passed to `/bin/sh -c`, with parameter-by-parameter [shellQuote] escaping. */
    private fun buildGitCommand(args: Array<out String>): String = buildString {
        append("git -c core.quotepath=false")
        args.forEach { append(' '); append(shellQuote(it)) }
    }

    /** Whether the current workspace is in a git working tree. Returns false instead of throwing when there are exceptions such as SSH not connecting, to avoid UI crashes. */
    suspend fun isRepo(): Boolean {
        return runCatching { git("rev-parse", "--is-inside-work-tree").trim() == "true" }
            .getOrElse { false }
    }

    /** You can execute git commands to see if the container is ready; if it is not ready, the boot text will be returned (for the Git page to prompt the user to go to the terminal page to initialize before refreshing). */
    fun notReadyHint(): String? = engine.notReadyHint()

    /**
     * Initialize the git repository in the current workspace.
     *
     * The default branch gives priority to the modern standard `main` (Git 2.28+ supports `git init -b main`),
     * If the Git version of the environment is lower and does not support the `-b` parameter, it will be downgraded to `git init` first and then point the uninitialized HEAD to `refs/heads/main`.
     */
    suspend fun initRepo(): String {
        return runCatching { gitChecked("init", "-b", "main") }
            .getOrElse {
                val out = gitChecked("init")
                runCatching { git("symbolic-ref", "HEAD", "refs/heads/main") }
                out
            }
    }

    /** Clone the remote repository to the root directory of the current workspace (`git clone <url> .`). Success or failure is determined based on the exit code, and [GitCommandFailureException] is thrown on failure. * /
    suspend fun cloneRepo(url: String): String =
        gitCheckedWithTimeout(600_000L, "clone", url.trim(), ".")

    /** Whether at least one remote warehouse has been configured (`git remote` output is not empty). Gating accordingly before pulling/pushing. */
    suspend fun hasRemote(): Boolean = git("remote").trim().isNotEmpty()

    /** `git status` Aggregation view. */
    suspend fun status(): GitStatus {
        val raw = git("status", "--porcelain=v1", "-b")
        val lines = raw.split('\n').map { it.removeSuffix("\r") }

        var branch = "(unknown)"
        var upstream: String? = null
        var isDetached = false
        var ahead = 0
        var behind = 0
        val staged = mutableListOf<GitFileChange>()
        val unstaged = mutableListOf<GitFileChange>()
        val untracked = mutableListOf<String>()
        val conflicted = mutableListOf<GitFileChange>()

        for (line in lines) {
            if (line.isBlank()) continue
            if (line.startsWith("## ")) {
                val header = line.removePrefix("## ")
                isDetached = header.startsWith("HEAD (no branch)")
                val tracking = header.substringBefore(" [")
                if (isDetached) {
                    branch = "HEAD"
                } else {
                    branch = tracking.substringBefore("...").ifBlank { tracking }
                    upstream = tracking.substringAfter("...", "").ifBlank { null }
                }
                val bracket = header.substringAfter(" [", "")
                if (bracket.isNotBlank()) {
                    bracket.removeSuffix("]").split(",").forEach { tok ->
                        val t = tok.trim()
                        val n = t.filter { it.isDigit() }.toIntOrNull() ?: 0
                        if (t.startsWith("ahead")) ahead = n
                        else if (t.startsWith("behind")) behind = n
                    }
                }
                continue
            }
            if (line.length < 3) continue
            val x = line[0]
            val y = line[1]
            val rawPath = line.substring(3)
            // Rename in the form "old -> new" to show the new path.
            val path = unquoteGitPath(rawPath.substringAfter(" -> ").trim())

            if (x == '?' && y == '?') {
                untracked.add(path)
                continue
            }
            // Unmerged conflicts (Unmerged): UU, AA, DD, AU, UD, UA, DU, etc.
            val isConflict = x == 'U' || y == 'U' || (x == 'A' && y == 'A') || (x == 'D' && y == 'D')
            if (isConflict) {
                conflicted.add(GitFileChange(path, "$x$y", staged = false))
                continue
            }
            if (x != ' ' && x != '?') {
                staged.add(GitFileChange(path, x.toString(), staged = true))
            }
            if (y != ' ' && y != '?') {
                unstaged.add(GitFileChange(path, y.toString(), staged = false))
            }
        }
        val isMerging = hasMergeHead() || conflicted.isNotEmpty()
        return GitStatus(branch, ahead, behind, staged, unstaged, untracked, conflicted, isMerging, upstream, isDetached)
    }

    /** Local + remote branch list, current branch highlighted. */
    suspend fun branches(): List<GitBranch> = loadAllRefs().branches

    /**
     * Only pulls the refs-by-commit mapping of the local branch (`for-each-ref refs/heads`, sub-second for large warehouses),
     * The graph for the lightweight snapshot of the first screen marks the current branch position. Remote branch and tag annotations are deferred until the BRANCHES tab is fully loaded.
     */
    suspend fun localRefsOnly(): Map<String, List<GitGraphRef>> = withContext(Dispatchers.Default) {
        val raw = runCatching {
            git("for-each-ref", "--format=%(refname:short)\u001f%(objectname)\u001f%(HEAD)\u001f%(refname)", "refs/heads")
        }.getOrDefault("")
        if (raw.isBlank() || raw.startsWith("fatal:")) return@withContext emptyMap()
        val result = mutableMapOf<String, MutableList<GitGraphRef>>()
        for (line in raw.split('\n')) {
            val l = line.removeSuffix("\r").trim()
            if (l.isBlank()) continue
            val parts = l.split('\u001f')
            if (parts.size < 4) continue
            val isHead = parts[2].trim() == "*"
            result.getOrPut(parts[1]) { mutableListOf() }
                .add(GitGraphRef(parts[0], isBranch = true, isCurrent = isHead, isRemote = false))
        }
        result
    }

    /** [limit] recent submissions. */
    suspend fun log(limit: Int = 50): List<GitCommit> {
        val raw = git("log", "--pretty=format:%H%x1f%h%x1f%an%x1f%ar%x1f%s", "-n", limit.toString())
        if (raw.isBlank() || raw.startsWith("fatal:")) return emptyList()
        return raw.split('\n').mapNotNull { line ->
            val parts = line.removeSuffix("\r").split('\u001f')
            if (parts.size < 5) null
            else GitCommit(parts[0], parts[1], parts[2], parts[3], parts[4])
        }
    }

    /**
     * Topology view: commit (including parent hash) + reference (branch/tag) + swim lane layout.
     *
     * `git log --pretty=format:...%P` Append the parent hash list after the regular field (separated by spaces, multiple ones will be merged and submitted);
     * `git for-each-ref` Get all branches/tags and the commit hashes they point to at once and whether they are HEAD. After submission and reference resolution,
     * Run the pure Kotlin lane allocation algorithm (see [GitGraphBuilder]) on [Dispatchers.Default] and produce [GitGraph].
     * Failure (non-warehouse/no submission) returns [GitGraph.EMPTY] without throwing - the UI displays an empty state according to the empty graph.
     *
     * The first batch of loaded items is [GRAPH_PAGE_SIZE]; [hasMore] determines whether the number of items returned in this batch reaches the page size, and the UI scrolls to the bottom accordingly.
     * Trigger [graphAppend] to append the next page. When the number of submissions is less than the page size, hasMore=false, the UI will no longer display loading more.
     *
     * [refs] is the refs-by-commit mapping passed in from the outside (from [loadAllRefs]) to avoid repeatedly pulling all refs inside the graph. When
     * is empty, the graph does not mark any ref (first screen lightweight snapshot scenario: only pull local branches, remote/tag marking is delayed to the BRANCHES tab).
     */
    suspend fun graph(
        limit: Int = GRAPH_PAGE_SIZE,
        refs: Map<String, List<GitGraphRef>> = emptyMap()
    ): GitGraph =
        graphAppend(emptyList(), refs, limit)

    /**
     * Load the next batch of submissions in pages and recalculate the swim lane layout as a whole.
     *
     * Get a batch of commits from loaded count `git log --skip=<existingCommits.size> -n <limit>`, with [existingCommits]
     * After merging into a complete list, the overall adjustment [GitGraphBuilder] recalculates the layout - swim lane allocation depends on the global child and parent order, and parent submissions may span batches
     * points to the loaded submission. Calculating the new batch alone will cause the column number to conflict with the old layout and cause the connection to be broken, so the entire map must be recalculated. Recalculation overhead O(number loaded),
     * The mobile terminal’s pure memory Kotlin calculation is in milliseconds, which is acceptable.
     *
     * Return the complete [GitGraph] including all loaded commits (old + new), ViewModel directly replaces state.graph as a whole; UI's LazyColumn
     * Because the `item(key=...)` mechanism only incrementally reorganizes new lines without flashing. [hasMore] = The number of items returned in the new batch reaches the page size (if not, the end of history will be reached).
     */
    suspend fun graphAppend(
        existingCommits: List<GraphCommit>,
        refs: Map<String, List<GitGraphRef>> = emptyMap(),
        limit: Int = GRAPH_PAGE_SIZE
    ): GitGraph = withContext(Dispatchers.Default) {
        val skip = existingCommits.size
        val logRaw = runCatching { git("log", "--pretty=format:%H%x1f%h%x1f%an%x1f%ar%x1f%s%x1f%P%x1f%b", "--skip", skip.toString(), "-n", limit.toString()) }
            .getOrDefault("")
        if (logRaw.isBlank() || logRaw.startsWith("fatal:")) {
            return@withContext if (existingCommits.isEmpty()) GitGraph.EMPTY
            else GitGraphBuilder.buildGraph(existingCommits, refs, hasMore = false)
        }

        val newCommits = GitGraphBuilder.parseGraphCommits(logRaw)
        if (newCommits.isEmpty() && existingCommits.isEmpty()) return@withContext GitGraph.EMPTY

        // Merge and remove duplication: Theoretically, the new batch will not duplicate the loaded one (--skip skips the loaded quantity), but the defensive order is maintained by hash deduplication.
        val existingHashes = existingCommits.mapTo(HashSet()) { it.hash }
        val merged = existingCommits + newCommits.filter { it.hash !in existingHashes }
        GitGraphBuilder.buildGraph(merged, refs, hasMore = newCommits.size >= limit)
    }

    /**
     * Pull all branches/tags and the commit hashes they point to at once, and parse them into three aspects: [AllRefs.branches] list, [AllRefs.tags] list,
     * [AllRefs.refsByCommit] mapping. The refs annotations of `branches()`, `listTags()`, and graph share this call.
     * Eliminate the original three independent `for-each-ref`/`tag` commands (8-20s each for large warehouses).
     *
     * `%(refname:short)` short name, `%(objectname)` the full hash pointed to, `%(HEAD)` marking the current branch (output `*` or empty).
     * Local branches (refs/heads) isRemote=false, remote branches (refs/remotes) isRemote=true, tags (refs/tags) isBranch=false.
     * Tags are sorted in reverse order by refname (pure string comparison, object content is not read) to avoid `--sort=-creatordate` the 8s overhead of traversing all tag objects.
     */
    data class AllRefs(
        val branches: List<GitBranch>,
        val tags: List<GitTag>,
        val refsByCommit: Map<String, List<GitGraphRef>>
    )

    suspend fun loadAllRefs(): AllRefs = withContext(Dispatchers.Default) {
        val raw = runCatching {
            git(
                "for-each-ref",
                "--format=%(refname:short)\u001f%(objectname)\u001f%(HEAD)\u001f%(refname)\u001f%(upstream:short)\u001f%(upstream:track)",
                "refs/heads", "refs/remotes", "refs/tags"
            )
        }.getOrDefault("")
        if (raw.isBlank() || raw.startsWith("fatal:")) return@withContext AllRefs(emptyList(), emptyList(), emptyMap())
        val branches = mutableListOf<GitBranch>()
        val tags = mutableListOf<GitTag>()
        val refsByCommit = mutableMapOf<String, MutableList<GitGraphRef>>()
        for (line in raw.split('\n')) {
            val l = line.removeSuffix("\r").trim()
            if (l.isBlank()) continue
            val parts = l.split('\u001f')
            if (parts.size < 4) continue
            val name = parts[0]
            val hash = parts[1]
            val isHead = parts[2].trim() == "*"
            val refname = parts[3]
            val upstream = parts.getOrNull(4)?.ifBlank { null }
            val track = parts.getOrNull(5).orEmpty()
            val ahead = Regex("ahead (\\d+)").find(track)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val behind = Regex("behind (\\d+)").find(track)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val isRemote = refname.startsWith("refs/remotes")
            val isBranch = refname.startsWith("refs/heads") || isRemote
            refsByCommit.getOrPut(hash) { mutableListOf() }
                .add(GitGraphRef(name, isBranch, isHead && !isRemote, isRemote))
            if (isBranch) {
                branches.add(GitBranch(name, current = isHead && !isRemote, remote = isRemote, upstream = upstream, ahead = ahead, behind = behind))
            } else {
                // Tag: objectname takes the short hash (first 7 digits) consistent with the original listTags behavior.
                tags.add(GitTag(name, hash.take(7)))
            }
        }
        // for-each-ref is sorted by refname by default (local branches, remote branches, and tags are in order), and the tags are aligned with the original behavior in reverse order.
        tags.reverse()
        AllRefs(branches, tags, refsByCommit)
    }

    /**
     * List of files submitted for changes at a certain time. Use `diff-tree --root` for compatibility with parentless root commits; `--no-renames` for renaming
     * degenerates into "delete old + add new", and the first character of the status code can be reused [vyme.ai.agent.feature.git.domain.model.GitFileChange].
     * Returning an empty list means that the submission has no file changes (such as an empty submission).
     */
    suspend fun commitFiles(hash: String): List<GitFileChange> {
        val raw = git("diff-tree", "--no-commit-id", "-r", "--root", "--name-status", "--no-renames", hash)
        return withContext(Dispatchers.Default) {
            raw.lineSequence().mapNotNull { line ->
                val l = line.removeSuffix("\r").trim()
                val tab = l.indexOf('\t')
                if (l.isBlank() || tab < 0) null
                else {
                    val status = l.substring(0, tab).trim()
                    val path = unquoteGitPath(l.substring(tab + 1).trim())
                    GitFileChange(path, status, staged = false)
                }
            }.toList()
        }
    }

    suspend fun stage(path: String) = gitChecked("add", "--", path)
    suspend fun unstage(path: String) = gitChecked("reset", "HEAD", "--", path)
    suspend fun stageAll() = gitChecked("add", "-A")
    suspend fun unstageAll() = gitChecked("reset")
    suspend fun commit(message: String, amend: Boolean = false) =
        if (amend) gitChecked("commit", "--amend", "-m", message)
        else gitChecked("commit", "-m", message)

    /**
     * Get the diff text used for AI-generated submission information.
     * gives priority to obtaining the difference in the temporary storage area (`git diff --cached`); if the temporary storage area is empty, then obtains the difference in the working area (`git diff`).
     */
    suspend fun diffForCommitMessage(): String {
        val staged = gitRaw(arrayOf("diff", "--cached", "--no-color", "--no-ext-diff"))
        if (staged.isNotBlank() && !staged.startsWith("fatal:")) return staged
        val worktree = gitRaw(arrayOf("diff", "--no-color", "--no-ext-diff"))
        return if (!worktree.startsWith("fatal:")) worktree else ""
    }

    /**
     * Roll back unstaged changes to a single file: restore the workspace to the contents of the staged area (`git checkout -- <path>`),
     * The deleted files thus reappear. Use `checkout` instead of `restore` - the latter requires git 2.23+,
     * Server git in remote SSH mode may be older.
     */
    suspend fun revertWorktree(path: String): String = gitChecked("checkout", "--", path)

    /**
     * Roll back all changes (staged + not staged) of a single file and restore to the last submission: first `reset` let the index return to HEAD,
     * Then restore the workspace from the index. When the file does not exist in HEAD (new file), reset has returned it to untracked.
     * Skip checkout at this point - otherwise git will fail with `pathspec did not match`.
     * When there is no submission in the warehouse, there is no HEAD to compare, and only `rm --cached` can be returned without tracking.
     */
    suspend fun revertToHead(path: String): String {
        if (!hasHead()) return gitChecked("rm", "-q", "--cached", "--", path)
        gitChecked("reset", "-q", "HEAD", "--", path)
        return if (existsInHead(path)) gitChecked("checkout", "--", path) else ""
    }

    /**
     * Roll back all unstaged changes. pathspec `:/` refers to the warehouse root. When the workspace is a warehouse subdirectory, it can also cover the entire warehouse changes.
     * (`--  .` only applies to the current directory). Staged content is not affected.
     */
    suspend fun revertAllWorktree(): String = gitChecked("checkout", "--", ":/")

    /**
     * Delete untracked files or directories (`git clean -f -d`). `-d` Override status and collapse it into a new directory;
     * Without `-x`, files ignored by .gitignore remain unchanged. These files never entered the repository and git cannot recover them after deletion.
     */
    suspend fun deleteUntracked(path: String): String = gitChecked("clean", "-f", "-d", "--", path)

    /**
     * A list of untracked files in an untracked directory. `git status` By default, the new directory is folded into `dir/` lines. The files in
     * are not listed separately; this method is called on demand when the UI expands the directory to avoid `-uall` listing thousands of items at a time in a large directory.
     */
    suspend fun untrackedFilesIn(dir: String): List<String> {
        val raw = git("ls-files", "--others", "--exclude-standard", "--", dir)
        if (raw.isBlank() || raw.startsWith("fatal:")) return emptyList()
        return raw.split('\n').mapNotNull { it.removeSuffix("\r").trim().ifBlank { null } }
            .map { unquoteGitPath(it) }
    }

    /** Whether the warehouse has been submitted (HEAD can resolve it). In an empty warehouse, `reset HEAD` / `ls-tree HEAD` will all fail. */
    private suspend fun hasHead(): Boolean =
        runCatching { git("rev-parse", "--verify", "HEAD").trim() }
            .getOrDefault("")
            .let { it.isNotBlank() && !it.startsWith("fatal") }

    /** Specifies whether the specified path exists in the HEAD commit. */
    private suspend fun existsInHead(path: String): Boolean =
        runCatching { git("ls-tree", "HEAD", "--", path).trim() }
            .getOrDefault("")
            .let { it.isNotBlank() && !it.startsWith("fatal") }

    /**
     * Pull: direct `git pull`, the credentials are automatically injected from the container `credential.helper` chain - `store` hits the existing credentials, seconds pass,
     * When a miss occurs, the custom helper triggers the app pop-up window backfill via the file IPC, and git automatically continues running (see [CredentialRequestBridge]).
     * Therefore, the host credentials are no longer pre-checked here: the three terminals (UI/terminal/AI) share the same helper, and the logic is from a single source. remote does not exist
     * Or real failure is thrown by [gitChecked] according to the exit code [GitCommandFailureException], upper toast.
     */
    suspend fun pull(): String = gitChecked("pull")

    /**
     * Push: `git push` if there is an upstream; automatically `git push --set-upstream <remote> <branch>` when the current branch has no upstream, the first recommendation is to establish the association.
     * imitates the Win/Mac git client's "automatically build upstream for the first push" experience, preventing users from hitting the `fatal: has no upstream branch` original error.
     * remote takes the first one of `git remote` (multiple remotes default to the first one; no remote has been blocked by the upper hasRemote gate control); The
     * branch takes `git rev-parse --abbrev-ref HEAD`. Credentials are still injected by the container's credential.helper chain.
     */
    suspend fun push(): String {
        val hasUpstream = runCatching { git("rev-parse", "--abbrev-ref", "@{upstream}").trim() }
            .getOrDefault("")
            .takeIf { it.isNotBlank() && it != "HEAD" && !it.startsWith("fatal") } != null
        if (hasUpstream) return gitChecked("push")
        val remote = git("remote").split('\n').firstOrNull { it.removeSuffix("\r").isNotBlank() }?.removeSuffix("\r")?.trim()
            ?: throw GitCommandFailureException("No remote repository configured")
        val branch = git("rev-parse", "--abbrev-ref", "HEAD").removeSuffix("\r").trim()
            .takeIf { it.isNotBlank() && it != "HEAD" }
            ?: throw GitCommandFailureException("Cannot determine the current branch (detached HEAD)")
        return gitChecked("push", "--set-upstream", remote, branch)
    }

    /**
     * Whether it is currently the first push of the master branch (that is, the current branch is master and the upstream tracking relationship has not yet been established).
     * Provides a UI pop-up window asking the user whether to rename the main branch to a modern universal branch.
     */
    suspend fun isFirstPushOfMaster(): Boolean {
        val hasUpstream = runCatching { git("rev-parse", "--abbrev-ref", "@{upstream}").trim() }
            .getOrDefault("")
            .takeIf { it.isNotBlank() && it != "HEAD" && !it.startsWith("fatal") } != null
        if (hasUpstream) return false
        val branch = git("rev-parse", "--abbrev-ref", "HEAD").removeSuffix("\r").trim()
        return branch == "master"
    }

    /** Rename the current master branch to main and perform the first push. */
    suspend fun renameMasterToMainAndPush(): String {
        renameBranch("master", "main")
        return push()
    }

    /** Local tag list, in reverse order of creation time (newest first). */
    suspend fun listTags(): List<GitTag> = loadAllRefs().tags

    /**
     * Create a new branch. name is the new branch name; startPoint is the base branch name (null/empty → from the current HEAD);
     * checkout=true creates and switches (`git checkout -b`), otherwise it only creates but does not switch (`git branch`).
     * When the starting point does not exist or the branch name is illegal, [gitChecked] throws [GitCommandFailureException] according to the exit code, and the upper layer toasts.
     */
    suspend fun createBranch(name: String, startPoint: String?, checkout: Boolean): String {
        return if (checkout) {
            if (startPoint.isNullOrBlank()) gitChecked("checkout", "-b", name)
            else gitChecked("checkout", "-b", name, startPoint)
        } else {
            if (startPoint.isNullOrBlank()) gitChecked("branch", name)
            else gitChecked("branch", name, startPoint)
        }
    }

    /**
     * Safely delete local branches (`git branch -d`): only delete branches that have been merged to the upstream, git will report an error when not merged
     * [GitCommandFailureException] is thrown by [gitChecked] according to the exit code, and the upper layer toasts. The current branch cannot be deleted (git itself intercepts it).
     */
    suspend fun deleteBranch(name: String): String = gitChecked("branch", "-d", name)

    /**
     * Rename the local branch (`git branch -m <old> <new>`). The current branch can also be renamed: leaflet parameter `git branch -m <new>`
     * Rename the current branch; here the two-parameter form is used uniformly, and the upper layer ensures that oldName is not empty. [gitChecked] when the name is illegal or already exists
     * According to the exit code, [GitCommandFailureException] is thrown and the upper layer toasts.
     */
    suspend fun renameBranch(oldName: String, newName: String): String =
        gitChecked("branch", "-m", oldName, newName)

    /**
     * Create a lightweight tag (`git tag <name>`) pointing to the current HEAD or a specified commit.
     */
    suspend fun createTag(name: String, commitHash: String? = null): String =
        if (commitHash.isNullOrBlank()) gitChecked("tag", name)
        else gitChecked("tag", name, commitHash)

    /**
     * Reset the current branch to the specified commit.
     * [mode] can be "soft" or "mixed".
     */
    suspend fun resetToCommit(commitHash: String, mode: String = "mixed"): String =
        gitChecked("reset", "--$mode", commitHash)

    /**
     * Append ignore rules to the workspace’s .gitignore file.
     * Can be automatically created and appended regardless of whether .gitignore already exists; executed through engine to be compatible with both local and remote modes.
     */
    suspend fun addToGitignore(pattern: String): String {
        val normalized = pattern.trim()
        if (normalized.isBlank()) return ""
        // First check if .gitignore already has this rule
        val checkCmd = "grep -F -x -- ${shellQuote(normalized)} .gitignore"
        val checkResult = engine.runCommandSyncUnbounded(checkCmd, workspaceRepository.currentPath())
        if (checkResult.exitCode == 0) return normalized // already exists, no need to add it again

        // Safely append via printf if it does not exist (automatically created if the file does not exist)
        val appendCmd = "printf '%s\\n' ${shellQuote(normalized)} >> .gitignore"
        val appendResult = engine.runCommandSyncUnbounded(appendCmd, workspaceRepository.currentPath())
        if (appendResult.exitCode != 0) {
            throw GitCommandFailureException(appendResult.output.ifBlank { "Failed to write .gitignore" })
        }
        return normalized
    }

    /**
     * 
     */
    suspend fun deleteTag(name: String): String = gitChecked("tag", "-d", name)

    /**
     * Delete the remote branch (`git push <remote> --delete <branch>`). ref is in the shape of `origin/feature`, separated from remote and branch name;
     * If there is no remote prefix, press `origin` to find out. The remote end will be changed. Failure will be thrown by [gitChecked] [GitCommandFailureException].
     */
    suspend fun deleteRemoteBranch(ref: String): String {
        val remote = ref.substringBefore('/', "origin")
        val branch = ref.substringAfter('/', ref)
        return gitChecked("push", remote, "--delete", branch)
    }

    /** Whether it is in an unfinished merge state (MERGE_HEAD exists). */
    private suspend fun hasMergeHead(): Boolean =
        runCatching { git("rev-parse", "-q", "--verify", "MERGE_HEAD").trim() }
            .getOrDefault("")
            .let { it.isNotBlank() && !it.startsWith("fatal") }

    /**
     * Switch to the specified branch or tag. branch can be a local branch name, a remote branch name, or a tag name.
     * 
     */
    suspend fun checkout(branch: String, isRemote: Boolean): String {
        return if (isRemote) {
            val localName = branch.substringAfter('/', branch)
            gitChecked("checkout", "-b", localName, "--track", branch)
        } else {
            gitChecked("checkout", branch)
        }
    }

    /**
     * Merge the specified branch into the current branch.
     * [branch] is the target branch name. When
     * [noFf] is true, a merge commit (`--no-ff`) is forced to be generated even if fast forward is possible.
     * [GitCommandFailureException] thrown by [gitChecked] when encountering a conflict or dirty workspace.
     */
    suspend fun mergeBranch(branch: String, noFf: Boolean = false): String {
        return if (noFf) gitChecked("merge", "--no-ff", branch)
        else gitChecked("merge", branch)
    }

    /**
     * Abort the current merge in progress (`git merge --abort`).
     */
    suspend fun abortMerge(): String = gitChecked("merge", "--abort")

    /**
     * List all storage records.
     */
    suspend fun stashList(): List<GitStash> = withContext(Dispatchers.Default) {
        val raw = runCatching { git("stash", "list", "--pretty=format:%gd%x1f%s%x1f%ar") }
            .getOrDefault("")
        if (raw.isBlank() || raw.startsWith("fatal:")) return@withContext emptyList()
        raw.split('\n').mapNotNull { line ->
            val l = line.removeSuffix("\r").trim()
            if (l.isBlank()) return@mapNotNull null
            val parts = l.split('\u001f')
            if (parts.size < 3) null
            else GitStash(index = parts[0], message = parts[1], date = parts[2])
        }
    }

    /**
     * Storage workspace changes.
     * [message] Optional description; untracked files (`-u`) are included when [includeUntracked] is true.
     */
    suspend fun stashSave(message: String? = null, includeUntracked: Boolean = false): String {
        val args = mutableListOf("stash", "push")
        if (includeUntracked) args.add("-u")
        if (!message.isNullOrBlank()) {
            args.add("-m")
            args.add(message.trim())
        }
        return gitChecked(*args.toTypedArray())
    }

    /**
     * Pops up the specified storage (apply and delete), the default is the latest `stash@{0}`.
     */
    suspend fun stashPop(index: String = "stash@{0}"): String =
        gitChecked("stash", "pop", index)

    /**
     * Application specified storage (retaining records), the default is the latest `stash@{0}`.
     */
    suspend fun stashApply(index: String = "stash@{0}"): String =
        gitChecked("stash", "apply", index)

    /**
     * Discard the specified storage, the default is `stash@{0}`.
     */
    suspend fun stashDrop(index: String = "stash@{0}"): String =
        gitChecked("stash", "drop", index)

    /**
     * Clear all storage records.
     */
    suspend fun stashClear(): String = gitChecked("stash", "clear")

    /**
     * Write submission signature, **project level priority**: write local when the current workspace (~/workspace/.git/config) already has a project-level signature,
     * Otherwise, write global (container `GIT_CONFIG_GLOBAL=/root/.vyme/.gitconfig`, persistently mounted, not lost in cross-rootfs upgrade) as the default.
     * In this way, the UI and the terminal `git config user.name` read the same copy - give priority to the project level, if not, return to the global level, and align git's own parsing order.
     * A null value skips the corresponding item and leaves the existing configuration unchanged. Called explicitly by the UI when the user saves an identity.
     */
    suspend fun setUserIdentity(name: String, email: String) {
        if (name.isNotBlank()) gitChecked("config", if (hasLocalConfig("user.name")) "--local" else "--global", "user.name", name)
        if (email.isNotBlank()) gitChecked("config", if (hasLocalConfig("user.email")) "--local" else "--global", "user.email", email)
    }

    /** Whether the current workspace has a project-level (`--local`) configuration value. Returns false if it is not a git repository or has no value. */
    private suspend fun hasLocalConfig(key: String): Boolean =
        runCatching { git("config", "--local", "--get", key).trim() }.getOrDefault("").isNotBlank()

    /** Read the currently effective user.name of git (according to the git parsing order: local→global→system), and the UI echo and submit button are empty. Returns an empty string on failure. */
    suspend fun getUserName(): String =
        runCatching { git("config", "--get", "user.name").trim() }.getOrDefault("").removeSuffix("\r")

    /** Read the currently effective user.email (local→global→system) of git, and the UI echo and the initial value of the edit box are displayed. Returns an empty string on failure. */
    suspend fun getUserEmail(): String =
        runCatching { git("config", "--get", "user.email").trim() }.getOrDefault("").removeSuffix("\r")

    /**
     * Write the warehouse address remote.origin.url, **Only write project level**: remote.origin.url is the remote address of a single warehouse,
     * is different from the "identity default value" of user.name/email - it should never be written as global. Once written into global, subsequent `git clone`
     * When adding any new warehouse, git will parse out the global and local origin.url written by clone at the same time, causing fetch to take the global old value.
     * Push appears with multiple entries pointing to different warehouses (reproduced by actual measurement), and the cloned warehouse fetched to the wrong warehouse.
     *
     * Therefore, always write `--local` here (the current workspace must be a git warehouse). When it is not a warehouse, [GitCommandFailureException] will be thrown to prompt the user.
     * No longer retreats to the global exchange bottom. At the same time, clean up any remaining remote.origin.url that may be left in the world (written by mistake in historical versions) to eliminate contamination at once.
     */
    suspend fun setRepoUrl(url: String) {
        if (url.isNotBlank()) {
            gitChecked("config", "--local", "remote.origin.url", url)
        } else {
            // Empty value deletes local remote.origin.url, git config --unset returns non-zero for non-existent keys but does not affect other configurations
            runCatching { gitChecked("config", "--local", "--unset", "remote.origin.url") }
        }
        // Clear the global residual remote.origin.url (historical miswriting) to avoid contaminating subsequent git clone and other commands.
        runCatching { git("config", "--global", "--unset", "remote.origin.url") }
    }

    /** Read the currently effective remote.origin.url (local→global→system) of git, and the UI echo and the initial value of the edit box are displayed. Returns an empty string on failure. */
    suspend fun getRepoUrl(): String =
        runCatching { git("config", "--get", "remote.origin.url").trim() }.getOrDefault("").removeSuffix("\r")

    /**
     * Read the complete content (`git show <ref>:<path>`) of a file under the specified ref (commit/branch/tag).
     * Used to submit file diff: compare `<hash>^:<path>` (before changes) and `<hash>:<path>` (after changes).
     * file does not exist with the specified ref (such as the first submission of a new file), git error output `fatal:` is detected here and an empty string is returned.
     * The upper layer determines the empty string as "add/delete", and the entire file is presented as full addition or full deletion.
     */
    suspend fun showFileContent(ref: String, path: String): String {
        if (refBlobSize("$ref:$path") > MAX_DIFF_FILE_BYTES) throw GitOutputTooLargeException()
        val out = git("show", "$ref:$path")
        // git show outputs fatal to stderr for non-existing paths, and runCommandSync merges stdout+stderr.
        // If the fatal prefix is ​​detected, it will be deemed that the file does not exist in this version, and an empty string will be returned to allow diff to process all additions/all deletions.
        return if (out.startsWith("fatal:") || out.startsWith("error:")) "" else out
    }

    /** Specify the number of bytes of the file (`<ref>:<path>` / `:<path>`) under the specified ref; returns 0 if it cannot be obtained (non-existent/illegal ref). * /
    private suspend fun refBlobSize(spec: String): Long =
        runCatching { git("cat-file", "-s", spec).trim().toLong() }.getOrDefault(0L)

    /**
     * Read the current file contents of the workspace. Used for workspace changes diff: Compare with `HEAD:<path>` to see unstaged changes.
     * If the file does not exist or the read fails, an empty string is returned.
     *
     * The local mode workspace is in the app private directory. Directly using [java.io.File] is the fastest way to read; in remote SSH mode
     * [WorkspaceRepository.currentPath] is the remote absolute path, and the local File cannot be read (it will become an empty string silently,
     * diff is displayed as the entire file is deleted), so it returns to the execution backend to retrieve the content of `cat`.
     */
    suspend fun worktreeFileContent(path: String): String {
        val local = withContext(Dispatchers.IO) {
            runCatching {
                java.io.File(workspaceRepository.currentPath(), path)
                    .takeIf { it.isFile }
                    ?.also { if (it.length() > MAX_DIFF_FILE_BYTES) throw GitOutputTooLargeException() }
                    ?.readText()
            }.getOrElse { e ->
                if (e is GitOutputTooLargeException) throw e
                null
            }
        }
        if (local != null) return local
        val result = engine.runCommandSyncUnbounded(
            "cat -- ${shellQuote(path)}",
            workspaceRepository.currentPath()
        )
        if (result.outputTruncated) throw GitOutputTooLargeException()
        return if (result.exitCode == 0) result.output else ""
    }

    /** Read the current file content (index) in the temporary storage area. Returns an empty string if the file has not been staged yet. */
    suspend fun indexFileContent(path: String): String {
        if (refBlobSize(":$path") > MAX_DIFF_FILE_BYTES) throw GitOutputTooLargeException()
        val out = git("show", ":$path")
        return if (out.startsWith("fatal:") || out.startsWith("error:")) "" else out
    }

    /**
     * Escape single quotes for single shell parameters. When it contains characters other than "safe characters" (space, `|`, `$`, backtick, `*`, etc.)
     * The whole package includes single quotes. Use `'\''` to close-escape-reopen embedded single quotes. Format string (with `|`, `%(...)`), path containing spaces,
     * Submission messages are delivered securely through this. Note that `|` is the shell pipe character and cannot be included in the safe set.
     */
    private fun shellQuote(arg: String): String {
        if (arg.isEmpty()) return "''"
        if (arg.all { it.isLetterOrDigit() || it in "_.@/:=+,%-" }) return arg
        return "'" + arg.replace("'", "'\\''") + "'"
    }
}

/**
 * porcelain v1 / ls-files / diff-tree will quote the entire path containing quotes, backslashes, spaces or control characters and do
 * C-style escape (such as `"a\"b.txt"`, `"a\tb.txt"`, octal `\NNN`), reverse analysis is done here to restore the real path.
 * Ordinary paths without quotes are returned unchanged.
 *
 * Octal escape is **byte by byte**: a Chinese character with three bytes will be converted into three segments `\NNN`, segment by segment `toChar()` can only be obtained
 * Three Latin-1 characters (i.e. garbled characters), so the consecutive `\NNN` are first saved into a byte sequence and then decoded as a whole according to UTF-8.
 */
internal fun unquoteGitPath(raw: String): String {
    if (!raw.startsWith("\"")) return raw
    val inner = raw.removeSurrounding("\"")
    val sb = StringBuilder(inner.length)
    var i = 0
    while (i < inner.length) {
        val c = inner[i]
        if (c != '\\' || i + 1 >= inner.length) {
            sb.append(c)
            i += 1
            continue
        }
        if (inner[i + 1] in '0'..'7') {
            val bytes = mutableListOf<Byte>()
            while (i + 1 < inner.length && inner[i] == '\\' && inner[i + 1] in '0'..'7') {
                val octal = inner.substring(i + 1, minOf(i + 4, inner.length)).takeWhile { it in '0'..'7' }
                if (octal.length != 3) break
                bytes.add(octal.toInt(8).toByte())
                i += 4
            }
            if (bytes.isEmpty()) {
                sb.append(c)
                i += 1
            } else {
                sb.append(String(bytes.toByteArray(), Charsets.UTF_8))
            }
            continue
        }
        val decoded = when (inner[i + 1]) {
            'a' -> '\u0007'
            'b' -> '\b'
            'f' -> '\u000C'
            'n' -> '\n'
            'r' -> '\r'
            't' -> '\t'
            'v' -> '\u000B'
            '"' -> '"'
            '\\' -> '\\'
            else -> null
        }
        if (decoded == null) {
            sb.append(c)
            i += 1
        } else {
            sb.append(decoded)
            i += 2
        }
    }
    return sb.toString()
}
