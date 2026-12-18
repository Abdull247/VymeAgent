package vyme.ai.agent.feature.git.presentation

import android.content.Context
import android.content.res.Configuration
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import vyme.ai.agent.R
import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.core.util.LineDiff
import vyme.ai.agent.feature.agent.domain.workflow.AgentWorkflow
import vyme.ai.agent.feature.git.domain.GitCommandFailureException
import vyme.ai.agent.feature.git.domain.GitOutputTooLargeException
import vyme.ai.agent.feature.git.domain.GitErrorMessage
import vyme.ai.agent.feature.git.domain.GitRepository
import vyme.ai.agent.feature.git.domain.model.GitBranch
import vyme.ai.agent.feature.git.domain.model.GitCommit
import vyme.ai.agent.feature.git.domain.model.GitFileChange
import vyme.ai.agent.feature.git.domain.model.GitGraph
import vyme.ai.agent.feature.git.domain.model.GitStash
import vyme.ai.agent.feature.git.domain.model.GitStatus
import vyme.ai.agent.feature.git.domain.model.GitTab
import vyme.ai.agent.feature.git.domain.model.GitTag
import vyme.ai.agent.feature.git.presentation.component.DiffData
import vyme.ai.agent.feature.git.presentation.component.DiffRow
import vyme.ai.agent.feature.git.presentation.component.highlightCode
import vyme.ai.agent.feature.git.presentation.component.inferSyntaxLanguage
import vyme.ai.agent.feature.settings.data.repository.AppThemeMode
import vyme.ai.agent.feature.settings.data.repository.ExecutionMode
import vyme.ai.agent.feature.settings.data.repository.ExecutionModeHolder
import vyme.ai.agent.feature.settings.data.repository.ThemeSettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Git page UI status and operations.
 *
 * Enter the page, that is, [refresh] to concurrently pull status/graph/remote, and then asynchronously pull all branches/tags; each write operation
 * (Staging/Commit/Pull/Push) is automatically refreshed and fed back through [GitUiState.toast] after execution. [GitUiState.busy]
 * Guards prevent concurrent write operations from stepping on each other.
 */
private fun GitGraph.toGitCommits() =
    commits.map { GitCommit(it.hash, it.shortHash, it.author, it.date, it.message) }

@HiltViewModel
class GitViewModel @Inject constructor(
    private val repository: GitRepository,
    @param:ApplicationContext private val context: Context,
    private val themeSettings: ThemeSettingsRepository,
    private val agentWorkflow: AgentWorkflow,
    private val executionModeHolder: ExecutionModeHolder
) : ViewModel() {

    private companion object {
        const val TAG = "GitViewModel"
        /** The upper limit of the number of diff lines: if it exceeds, LCS will be skipped to avoid O(n·m) memory pressure on the mobile terminal. Aligned with FileTools. */
        const val MAX_DIFF_LINES = 2000
        /** Single line length limit: The rendering of an extremely long single line (such as compressed JSON) will overwhelm the Compose Constraints and directly prompt a downgrade. */
        const val MAX_DIFF_LINE_LENGTH = 2000
        /** The source tags of content on both sides of diff are only entered into [DiffData.oldRef]/[DiffData.newRef] for troubleshooting and are not displayed to users. */
        const val REF_WORKTREE = "worktree"
        const val REF_INDEX = "index"
        const val REF_EMPTY = "empty"
    }

    data class GitUiState(
        val loading: Boolean = true,
        val notARepo: Boolean = false,
        val status: GitStatus? = null,
        val branches: List<GitBranch> = emptyList(),
        val commits: List<GitCommit> = emptyList(),
        /** Topology view: Submit (including parent hash) + reference + swim lane layout for LogTab to draw colored branch connections. */
        val graph: GitGraph = GitGraph.EMPTY,
        val tags: List<GitTag> = emptyList(),
        val tab: GitTab = GitTab.STATUS,
        val busy: Boolean = false,
        val toast: String? = null,
        /** Whether the remote warehouse has been configured to control pull/push button availability. */
        val hasRemote: Boolean = false,
        /** Whether the global signature user.name (git config --global) has been configured to control the availability of the submit button; a submission without a signature will become a failed submission. */
        val hasIdentity: Boolean = false,
        /** The submission hash currently viewed in the details popup; null means it is not open. */
        val commitDetailHash: String? = null,
        /** List of submitted files that have been lazy loaded, cached by hash. */
        val commitFiles: Map<String, List<GitFileChange>> = emptyMap(),
        /** Loading commit hash of file manifest. */
        val loadingCommit: String? = null,
        /** Loading older commits in pagination (triggered by scrolling to the end). Leave busy unset to avoid blocking write operations. */
        val graphLoadingMore: Boolean = false,
        /** Whether all branches/tags have been loaded (entering the page means pulling it in the background, without blocking the first screen; if it is not completed when switching the BRANCHES tab, continue waiting). */
        val branchesLoaded: Boolean = false,
        /** Loading all branches/tags. */
        val branchesLoading: Boolean = false,
        /** Storage list. */
        val stashes: List<GitStash> = emptyList(),
        /** Loading storage list. */
        val stashesLoading: Boolean = false,
        /** Switching branches. */
        val checkoutLoading: String? = null,
        /** Expanded untracked directory → List of untracked files under it. git status collapses the new directory into one line and queries it as needed when expanding it. */
        val untrackedDirFiles: Map<String, List<String>> = emptyMap(),
        /** Untracked directory path being expanded. */
        val untrackedDirLoading: String? = null,
        /** Generating commit information. */
        val generatingCommitMessage: Boolean = false,
        /** Whether to display the diff full-screen page; it will be set to true when entered. When diffData is null, the page will display loading. */
        val diffVisible: Boolean = false,
        /** Viewing the file path of diff; when loading (diffData is null), the top bar displays the file name. */
        val diffPath: String? = null,
        /** diff view data; diff page rendering content when non-null. */
        val diffData: DiffData? = null
    )

    private val _state = MutableStateFlow(GitUiState())
    val state: StateFlow<GitUiState> = _state.asStateFlow()

    /**
     * Whether it is real machine execution mode (DEVICE_ROOT).
     *
     * The real machine channel directly sends commands to the device root environment, while most ROMs do not come with git binary.
     * Previously, entering this page would directly result in "Failed to initialize GIT". The real machine mode therefore no longer relies on Git for version management.
     * Use "checkpoint snapshot rollback" instead (vyme.ai.agent.feature.agent.domain.checkpoint.CheckpointManager):
     * Each round of dialogue automatically takes a snapshot of the files modified/created by AI. Rolling back can restore the code to the original state of that round.
     * The same idea as Cursor/Trae’s checkpoint rewind.
     */
    val deviceRootMode: StateFlow<Boolean> = executionModeHolder.mode
        .map { it == ExecutionMode.DEVICE_ROOT }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = executionModeHolder.currentMode() == ExecutionMode.DEVICE_ROOT
        )

    init {
        // Determine whether to run git according to the current execution mode: the first frame is emitted instead of the original init { refresh() },
        // And the mode can be switched immediately when the setting page is switched (this page is still alive), without leaving the last data.
        viewModelScope.launch {
            executionModeHolder.mode.collect { mode ->
                if (mode == ExecutionMode.DEVICE_ROOT) {
                    _state.update { GitUiState(loading = false, notARepo = false) }
                } else {
                    refresh()
                }
            }
        }
    }

    /** Warehouse snapshot: Concurrently pulling the results of status/graph/remote (+ optional identity). Does not include full branches/tags——
     * Those that are pulled asynchronously ([loadBranches]) after [refresh] succeeds to avoid blocking the first screen. The refs annotation of the
     * graph only uses local branches ([repository.localRefsOnly], sub-second level), and the remote/tag annotation is completed by [loadBranches]. * /
    private data class RepoSnapshot(
        val status: GitStatus,
        val graph: GitGraph,
        val hasRemote: Boolean,
        val hasIdentity: Boolean = false,
        val untrackedDirFiles: Map<String, List<String>> = emptyMap()
    )

    /** Concurrently pull lightweight snapshots: status + graph (local refs) + remote + optional identity. */
    private suspend fun loadSnapshot(includeIdentity: Boolean): RepoSnapshot = coroutineScope {
        val s = async { repository.status() }
        val localRefs = async { repository.localRefsOnly() }
        val r = async { repository.hasRemote() }
        val id = async { if (includeIdentity) repository.getUserName().isNotBlank() else false }
        val g = async { repository.graph(refs = localRefs.await()) }
        val status = s.await()
        RepoSnapshot(status, g.await(), r.await(), id.await(), reloadExpandedUntrackedDirs(status))
    }

    /**
     * Recheck the expanded untracked directories after refreshing to keep the expanded state. Only keep directories that still appear in [GitStatus.untracked] -
     * Stale file lists should no longer remain after a directory has been staged or deleted.
     */
    private suspend fun reloadExpandedUntrackedDirs(status: GitStatus): Map<String, List<String>> {
        val dirs = _state.value.untrackedDirFiles.keys.filter { it in status.untracked }
        if (dirs.isEmpty()) return emptyMap()
        return coroutineScope {
            dirs.map { dir -> dir to async { repository.untrackedFilesIn(dir) } }
                .associate { (dir, deferred) -> dir to deferred.await() }
        }
    }

    fun setTab(tab: GitTab) {
        _state.update { it.copy(tab = tab) }
        // Bottom line: The page has been loaded asynchronously when you enter it; if it has not started/completed (such as reentering after loading failure), make it up again when switching tabs.
        if (tab == GitTab.BRANCHES && !_state.value.branchesLoaded && !_state.value.branchesLoading) {
            loadBranches()
        }
    }

    /**
     * Load all branches/tags (triggered after entering the page [refresh] successfully, no need to wait for the BRANCHES tab).
     * A [repository.loadAllRefs] pull, populates branches/tags and updates the graph's annotations with the full number of refs.
     * Do not set busy, read only and do not block write operations. If it has already been loaded, skip it; you need to manually adjust [refreshBranchesIfLoaded] for synchronization after the write operation.
     */
    fun loadBranches() {
        if (_state.value.branchesLoading || _state.value.branchesLoaded) return
        _state.update { it.copy(branchesLoading = true) }
        viewModelScope.launch {
            try {
                val allRefs = repository.loadAllRefs()
                // Update graph annotation with full refs (remote branch + tag completion).
                val graph = repository.graphAppend(_state.value.graph.commits, allRefs.refsByCommit)
                val commits = graph.toGitCommits()
                _state.update {
                    it.copy(branches = allRefs.branches, tags = allRefs.tags, graph = graph, commits = commits, branchesLoading = false, branchesLoaded = true)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                FileLogger.e(TAG, "Failed to load branch list", e)
                _state.update { it.copy(branchesLoading = false, toast = context.getString(R.string.git_toast_load_branches_failed, e.message)) }
            }
        }
    }

    /**
     * Synchronously refresh the loaded branch/tag (if it has been loaded) after the write operation. If it has not been loaded, it will not be actively pulled, maintaining lazy loading semantics.
     */
    private fun refreshBranchesIfLoaded() {
        if (!_state.value.branchesLoaded) return
        viewModelScope.launch {
            try {
                val allRefs = repository.loadAllRefs()
                _state.update { it.copy(branches = allRefs.branches, tags = allRefs.tags) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                FileLogger.e(TAG, "Failed to refresh branch list", e)
            }
        }
    }

    fun refresh() {
        // Real machine mode: There is no git in the device environment. This page has been changed to snapshot rollback guidance and no git command will be initiated.
        if (executionModeHolder.currentMode() == ExecutionMode.DEVICE_ROOT) {
            _state.update { GitUiState(loading = false, notARepo = false) }
            return
        }
        if (_state.value.busy) return
        // When the container is not ready, the git command is not executed and the user is directly prompted to go to the terminal page to complete the initialization to avoid mistakenly displaying "non-Git repository".
        repository.notReadyHint()?.let { hint ->
            _state.update { it.copy(loading = false, toast = hint) }
            return
        }
        _state.update { it.copy(loading = true, toast = null) }
        viewModelScope.launch {
            try {
                if (!repository.isRepo()) {
                    _state.update { it.copy(loading = false, notARepo = true) }
                    return@launch
                }
                val snap = loadSnapshot(includeIdentity = true)
                val commits = snap.graph.toGitCommits()
                _state.update {
                    it.copy(loading = false, notARepo = false, status = snap.status, commits = commits, graph = snap.graph, hasRemote = snap.hasRemote, hasIdentity = snap.hasIdentity, untrackedDirFiles = snap.untrackedDirFiles, branchesLoaded = false, branchesLoading = false, branches = emptyList(), tags = emptyList())
                }
                // The page is open: all branches/tags are pulled in the background, and users no longer need to wait when switching to the BRANCHES tab.
                loadBranches()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                FileLogger.e(TAG, "Refresh failed", e)
                _state.update { it.copy(loading = false, toast = context.getString(R.string.git_toast_refresh_failed, e.message)) }
            }
        }
    }

    /** Perform a write operation: set busy → run command → refresh → feedback. Operations are mutually exclusive. */
    private fun runAction(
        @StringRes nameRes: Int,
        action: suspend () -> String,
        onComplete: (suspend () -> Unit)? = null
    ) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, toast = null) }
        viewModelScope.launch {
            val name = context.getString(nameRes)
            val msg = try {
                action()
                context.getString(R.string.git_toast_action_success, name)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                FileLogger.e(TAG, "${name} failed", e)
                val reason = (e as? GitCommandFailureException)?.output ?: e.message
                context.getString(R.string.git_toast_action_failed, name, GitErrorMessage.friendly(reason ?: ""))
            }
            // Refresh to reflect the new status; also refresh on failure to make the UI consistent with the warehouse.
            try {
                if (repository.isRepo()) {
                    val snap = loadSnapshot(includeIdentity = false)
                    val commits = snap.graph.toGitCommits()
                    _state.update { it.copy(busy = false, status = snap.status, commits = commits, graph = snap.graph, hasRemote = snap.hasRemote, untrackedDirFiles = snap.untrackedDirFiles, notARepo = false, toast = msg) }
                    refreshBranchesIfLoaded()
                    onComplete?.invoke()
                } else {
                    _state.update { it.copy(busy = false, notARepo = true, toast = msg) }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _state.update { it.copy(busy = false, toast = context.getString(R.string.git_toast_action_refresh_failed, msg)) }
            }
        }
    }

    fun stage(path: String) = runAction(R.string.git_stage, { repository.stage(path) })
    fun unstage(path: String) = runAction(R.string.git_unstage, { repository.unstage(path) })
    fun stageAll() = runAction(R.string.git_action_stage_all, { repository.stageAll() })
    fun unstageAll() = runAction(R.string.git_action_unstage_all, { repository.unstageAll() })

    /**
     * Roll back changes to a single file. When [staged] is true, the staged content will be restored to the last submission, otherwise only the unstaged changes will be rolled back.
     * (Deleted files are retrieved here). The changes have not been submitted and cannot be retrieved after rolling back, so the UI side must confirm it twice first.
     */
    fun revertFile(path: String, staged: Boolean) =
        runAction(R.string.git_action_revert, {
            if (staged) repository.revertToHead(path) else repository.revertWorktree(path)
        })

    /** Roll back all unstaged changes, and the staged content will remain unchanged. */
    fun revertAllUnstaged() = runAction(R.string.git_action_revert_all, { repository.revertAllWorktree() })

    /** Delete untracked files or directories. These files were never committed and cannot be recovered by git after deletion. */
    fun deleteUntracked(path: String) =
        runAction(R.string.git_action_delete_file, { repository.deleteUntracked(path) })

    /**
     * Expand/collapse a collapsed untracked directory (`git status` displays the new directory as a `dir/` line). Query the directory on demand when expanding
     * Files are not tracked, allowing them to be viewed individually for differences or deleted. Leave busy - read-only queries should not block writes.
     */
    fun toggleUntrackedDir(dir: String) {
        if (dir in _state.value.untrackedDirFiles) {
            _state.update { it.copy(untrackedDirFiles = it.untrackedDirFiles - dir) }
            return
        }
        if (_state.value.untrackedDirLoading != null) return
        _state.update { it.copy(untrackedDirLoading = dir) }
        viewModelScope.launch {
            val files = try {
                repository.untrackedFilesIn(dir)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                FileLogger.e(TAG, "Failed to load untracked directory: $dir", e)
                emptyList()
            }
            _state.update {
                it.copy(untrackedDirFiles = it.untrackedDirFiles + (dir to files), untrackedDirLoading = null)
            }
        }
    }
    fun commit(message: String, amend: Boolean = false) =
        runAction(R.string.git_action_commit, { repository.commit(message, amend) })

    /**
     * Call AI to generate commit information based on temporary differences.
     */
    fun generateCommitMessage(onResult: (String) -> Unit) {
        if (_state.value.generatingCommitMessage) return
        _state.update { it.copy(generatingCommitMessage = true) }
        viewModelScope.launch {
            try {
                val diff = repository.diffForCommitMessage()
                if (diff.isBlank()) {
                    _state.update { it.copy(generatingCommitMessage = false, toast = context.getString(R.string.git_toast_no_diff_for_commit)) }
                    return@launch
                }
                val message = agentWorkflow.generateCommitMessage(diff)
                _state.update { it.copy(generatingCommitMessage = false) }
                if (!message.isNullOrBlank()) {
                    onResult(message)
                } else {
                    _state.update { it.copy(toast = context.getString(R.string.git_toast_generate_commit_failed)) }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                FileLogger.e(TAG, "Generate submission information exception", e)
                _state.update { it.copy(generatingCommitMessage = false, toast = context.getString(R.string.git_toast_generate_commit_failed)) }
            }
        }
    }
    /** Execute `git init` in the current workspace to initialize the warehouse; after success, the end of runAction is automatically refreshed (notARepo is turned to false). */
    fun initRepo() = runAction(R.string.git_action_init, { repository.initRepo() })

    /** Clone the remote warehouse in the current workspace; after success, the end of runAction will automatically refresh the warehouse state. */
    fun cloneRepo(url: String) = runAction(R.string.git_action_clone, { repository.cloneRepo(url) })
    fun pull() {
        if (!_state.value.hasRemote) {
            _state.update { it.copy(toast = context.getString(R.string.git_toast_no_remote_pull)) }
            return
        }
        runAction(R.string.git_pull, { repository.pull() })
    }
    fun push(onPromptRenameMaster: () -> Unit = {}) {
        if (!_state.value.hasRemote) {
            _state.update { it.copy(toast = context.getString(R.string.git_toast_no_remote_push)) }
            return
        }
        viewModelScope.launch {
            if (repository.isFirstPushOfMaster()) {
                onPromptRenameMaster()
            } else {
                runAction(R.string.git_push, { repository.push() })
            }
        }
    }

    /** When the user pushes master for the first time, he chooses to rename it to main and push it. */
    fun pushRenameMasterToMain() =
        runAction(R.string.git_push, { repository.renameMasterToMainAndPush() })

    /** The user chooses to keep the master and push it directly when pushing the master for the first time. */
    fun pushDirectly() =
        runAction(R.string.git_push, { repository.push() })

    /**
     * Open the details popup of a certain submission. If the file list has not been loaded yet, it will be loaded lazily (without setting [GitUiState.busy],
     * Since this is a read-only view, writes to status/branches should not be blocked).
     */
    fun openCommitDetail(hash: String) {
        val current = _state.value
        if (current.commitDetailHash == hash) return
        _state.update { it.copy(commitDetailHash = hash) }
        if (hash in current.commitFiles) return
        _state.update { it.copy(loadingCommit = hash) }
        viewModelScope.launch {
            val files = try {
                repository.commitFiles(hash)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                FileLogger.e(TAG, "Failed to load submission file: $hash", e)
                emptyList()
            }
            _state.update {
                it.copy(commitFiles = it.commitFiles + (hash to files), loadingCommit = null)
            }
        }
    }

    fun closeCommitDetail() = _state.update { it.copy(commitDetailHash = null) }

    fun consumeToast() = _state.update { it.copy(toast = null) }

    /**
     * Paginated loading of older commits. Called when the UI scrolls to the bottom: take the loaded submission as the anchor point, use [repository.graphAppend]
     * `--skip` Take the page and recalculate the swim lane layout as a whole, return to the complete graph and directly replace state.graph. Leave busy unset to avoid blocking write operations.
     * Guard: Return directly when loading or no more. Fails the toast prompt and retains hasMore to allow retries.
     */
    fun loadMoreCommits() {
        val current = _state.value
        if (current.graphLoadingMore || !current.graph.hasMore) return
        _state.update { it.copy(graphLoadingMore = true) }
        viewModelScope.launch {
            try {
                val graph = repository.graphAppend(current.graph.commits, current.graph.refs)
                val commits = graph.toGitCommits()
                _state.update { it.copy(graph = graph, commits = commits, graphLoadingMore = false) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                FileLogger.e(TAG, "Failed to load more submissions", e)
                _state.update { it.copy(graphLoadingMore = false, toast = context.getString(R.string.git_toast_load_more_failed, e.message)) }
            }
        }
    }

    /**
     * Switch to the specified branch or tag. Refresh the full status after success.
     */
    fun checkoutBranch(ref: String, isRemote: Boolean = false) {
        if (_state.value.busy || _state.value.checkoutLoading != null) return
        _state.update { it.copy(checkoutLoading = ref, toast = null) }
        viewModelScope.launch {
            val msg = try {
                repository.checkout(ref, isRemote)
                context.getString(R.string.git_toast_checkout_success, ref)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                FileLogger.e(TAG, "Failed to switch branches", e)
                val reason = (e as? GitCommandFailureException)?.output ?: e.message
                context.getString(R.string.git_toast_checkout_failed, GitErrorMessage.friendly(reason ?: ""))
            }
            try {
                if (repository.isRepo()) {
                    val snap = loadSnapshot(includeIdentity = false)
                    val commits = snap.graph.toGitCommits()
                    _state.update { it.copy(checkoutLoading = null, status = snap.status, commits = commits, graph = snap.graph, hasRemote = snap.hasRemote, notARepo = false, toast = msg) }
                    // The branch list may change after switching branches. If it has been loaded, it will be refreshed.
                    refreshBranchesIfLoaded()
                } else {
                    _state.update { it.copy(checkoutLoading = null, notARepo = true, toast = msg) }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _state.update { it.copy(checkoutLoading = null, toast = context.getString(R.string.git_toast_action_refresh_failed, msg)) }
            }
        }
    }

    /**
     * Create a new branch. name is the new branch name; startPoint is the base branch (null/empty → from the current HEAD);
     * checkout=true creates and switches. Reuse runAction: set busy → run command → refresh → toast.
     */
    fun createBranch(name: String, startPoint: String?, checkout: Boolean) {
        if (name.isBlank()) return
        runAction(R.string.git_action_create_branch, { repository.createBranch(name, startPoint, checkout) })
    }

    /**
     * Safely delete local branches (git branch -d). When it is not merged or it is the current branch, git reports an error, which is revealed by runAction toast.
     */
    fun deleteBranch(name: String) {
        if (name.isBlank()) return
        runAction(R.string.git_action_delete_branch, { repository.deleteBranch(name) })
    }

    /**
     * Delete the remote branch (git push --delete). Will change the remote end, failure is revealed through runAction toast.
     */
    fun deleteRemoteBranch(ref: String) {
        if (ref.isBlank()) return
        runAction(R.string.git_action_delete_remote_branch, { repository.deleteRemoteBranch(ref) })
    }

    /**
     * Rename local branch (git branch -m). The current branch can also be renamed. Failure is exposed via runAction toast.
     */
    fun renameBranch(oldName: String, newName: String) {
        if (oldName.isBlank() || newName.isBlank()) return
        runAction(R.string.git_action_rename_branch, { repository.renameBranch(oldName, newName) })
    }

    /**
     * Create a lightweight tag (git tag <name>), pointing to the current HEAD or specified commit. Failure is exposed via runAction toast.
     */
    fun createTag(name: String, commitHash: String? = null) {
        if (name.isBlank()) return
        runAction(R.string.git_action_create_tag, { repository.createTag(name, commitHash) })
    }

    /**
     * Reset the current branch to the specified commit.
     */
    fun resetToCommit(commitHash: String, mode: String = "mixed") {
        if (commitHash.isBlank()) return
        runAction(R.string.git_reset_to_commit, { repository.resetToCommit(commitHash, mode) })
    }

    /**
     * Add rules to .gitignore.
     */
    fun addToGitignore(pattern: String) {
        if (pattern.isBlank()) return
        runAction(R.string.git_add_to_gitignore, { repository.addToGitignore(pattern) })
    }

    /**
     * Delete local tags (git tag -d). Failure is exposed via runAction toast.
     */
    fun deleteTag(name: String) {
        if (name.isBlank()) return
        runAction(R.string.git_action_delete_tag, { repository.deleteTag(name) })
    }

    /**
     * Merge branch to current branch.
     */
    fun mergeBranch(branch: String, noFf: Boolean = false) {
        if (branch.isBlank()) return
        runAction(R.string.git_action_merge, { repository.mergeBranch(branch, noFf) })
    }

    /**
     * Abort the current merge in progress.
     */
    fun abortMerge() {
        runAction(R.string.git_action_abort_merge, { repository.abortMerge() })
    }

    /**
     * Load the storage list.
     */
    fun loadStashes() {
        viewModelScope.launch {
            _state.update { it.copy(stashesLoading = true) }
            val list = runCatching { repository.stashList() }.getOrDefault(emptyList())
            _state.update { it.copy(stashes = list, stashesLoading = false) }
        }
    }

    /**
     * Storage workspace changes.
     */
    fun stashSave(message: String? = null, includeUntracked: Boolean = false) {
        runAction(R.string.git_action_stash, { repository.stashSave(message, includeUntracked) }) {
            loadStashes()
        }
    }

    /**
     * Pop up the specified storage (apply and delete).
     */
    fun stashPop(index: String = "stash@{0}") {
        runAction(R.string.git_stash_pop, { repository.stashPop(index) }) {
            loadStashes()
        }
    }

    /**
     * Application designated storage (retaining records).
     */
    fun stashApply(index: String = "stash@{0}") {
        runAction(R.string.git_stash_apply, { repository.stashApply(index) }) {
            loadStashes()
        }
    }

    /**
     * Discard the designated storage.
     */
    fun stashDrop(index: String) {
        runAction(R.string.git_stash_drop, { repository.stashDrop(index) }) {
            loadStashes()
        }
    }

    /**
     * Clear all storage records.
     */
    fun stashClear() {
        runAction(R.string.git_stash_clear, { repository.stashClear() }) {
            loadStashes()
        }
    }

    /**
     * Exit the diff view and clear the diff status.
     */
    fun clearDiff() = _state.update { it.copy(diffVisible = false, diffPath = null, diffData = null) }

    /**
     * Load the difference of a file in a commit (before changes vs after changes).
 * hash is the submission hash, path is the file path. The background thread calculates diff + highlight and fills in diffData after completion.
 */
    fun loadCommitFileDiff(hash: String, path: String) {
        openDiff(path)
        viewModelScope.launch {
            val data = runCatching { computeDiff(path, "${hash}^", hash, repository::showFileContent) }
                .getOrElse { e ->
                    FileLogger.e(TAG, "Failed to load commit file diff: $path", e)
                    null
                }
            finishDiff(data)
        }
    }

    /**
     * Load the unstaged difference (HEAD vs the current contents of the workspace) of a file in the workspace.
 * path is the file path. Use showFileContent("HEAD", path) to get the repository snapshot, and use worktreeFileContent(path) to get the current content of the workspace.
 */
    fun loadWorktreeDiff(path: String) {
        loadDiff(path, "HEAD", REF_WORKTREE) { ref, p ->
            if (ref == REF_WORKTREE) repository.worktreeFileContent(p)
            else repository.showFileContent(ref, p)
        }
    }

    /** Differences in loading the staging area of ​​a certain file (HEAD vs index). */
    fun loadStagedDiff(path: String) {
        loadDiff(path, "HEAD", REF_INDEX) { ref, p ->
            if (ref == REF_INDEX) repository.indexFileContent(p)
            else repository.showFileContent(ref, p)
        }
    }

    /**
     * Differences in loading untracked files: There is no version in the version library, the old side is always empty, and the entire file is presented as a new addition.
     */
    fun loadUntrackedDiff(path: String) {
        loadDiff(path, REF_EMPTY, REF_WORKTREE) { ref, p ->
            if (ref == REF_WORKTREE) repository.worktreeFileContent(p) else ""
        }
    }

    private fun loadDiff(
        path: String,
        oldRef: String,
        newRef: String,
        contentProvider: suspend (String, String) -> String
    ) {
        openDiff(path)
        viewModelScope.launch {
            val data = runCatching {
                computeDiff(path, oldRef, newRef, contentProvider)
            }.getOrElse { e ->
                FileLogger.e(TAG, "Failed to load diff: $path", e)
                null
            }
            finishDiff(data)
        }
    }

    /** Enter the diff full-screen page (loading within the page), ignore if there is already a diff page open. */
    private fun openDiff(path: String) {
        if (_state.value.diffVisible) return
        _state.update { it.copy(diffVisible = true, diffPath = path, diffData = null) }
    }

    /** The diff calculation is completed: successfully fill in the data, fail to close the diff page and toast. */
    private fun finishDiff(data: DiffData?) {
        if (data == null) {
            _state.update { it.copy(diffVisible = false, diffData = null, toast = context.getString(R.string.git_toast_diff_failed)) }
        } else {
            _state.update { it.copy(diffData = data) }
        }
    }

    /**
     * Take the contents of the old/new files, use [LineDiff] to calculate line-level differences, highlight each line's syntax, and assemble it into [DiffData].
 * Binary files (containing NUL bytes) or very large files (exceeding [MAX_DIFF_LINES] on either side) are downgraded.
 * [contentProvider] is responsible for retrieving file content by ref for reuse in submission diff and workspace diff.
 */
    private suspend fun computeDiff(
        path: String,
        oldRef: String,
        newRef: String,
        contentProvider: suspend (String, String) -> String
    ): DiffData = withContext(Dispatchers.Default) {
        val oldContent: String
        val newContent: String
        try {
            oldContent = contentProvider(oldRef, path)
            newContent = contentProvider(newRef, path)
        } catch (e: GitOutputTooLargeException) {
            FileLogger.i(TAG, "The file is too large, skip the diff content: $path")
            return@withContext DiffData(path, oldRef, newRef, emptyList(), 0, 0, isLarge = true)
        }

        // Binary detection: git show returns garbled characters to the binary file, directly check whether it contains NUL.
        if (oldContent.contains('\u0000') || newContent.contains('\u0000')) {
            return@withContext DiffData(path, oldRef, newRef, emptyList(), 0, 0, isBinary = true)
        }

        val oldLines = oldContent.split('\n')
        val newLines = newContent.split('\n')
        if (maxOf(oldLines.size, newLines.size) > MAX_DIFF_LINES ||
            oldLines.any { it.length > MAX_DIFF_LINE_LENGTH } ||
            newLines.any { it.length > MAX_DIFF_LINE_LENGTH }
        ) {
            return@withContext DiffData(path, oldRef, newRef, emptyList(), 0, 0, isLarge = true)
        }

        val diffLines = LineDiff.diff(oldContent, newContent)
        val language = inferSyntaxLanguage(path)

        // Highlight the entire old/new file once each to get the token range of the full text; intercept the corresponding SpanStyle according to the line offset during rendering.
        // The syntax theme follows the current UI theme to prevent the token colors of the light theme (such as = and {}) from being unclear in dark mode.
        // Both sides are calculated in parallel (the highlight is the time-consuming main part of diff). The whole process is already in the Default thread pool and does not touch the main thread.
        val darkMode = currentDarkMode()
        val (oldHighlighted, newHighlighted) = coroutineScope {
            val old = async { highlightCode(oldContent, language, darkMode) }
            val new = async { highlightCode(newContent, language, darkMode) }
            old.await() to new.await()
        }

        // Build line number + highlight interception. oldLineOffsets/newLineOffsets is the starting offset of each line in the full text.
        val oldOffsets = lineOffsets(oldContent)
        val newOffsets = lineOffsets(newContent)

        var oldNum = 0
        var newNum = 0
        val rows = diffLines.map { line ->
            val (oldN, newN) = when (line.type) {
                LineDiff.LineType.CONTEXT -> { oldNum++; newNum++; oldNum to newNum }
                LineDiff.LineType.REMOVE -> { oldNum++; oldNum to null }
                LineDiff.LineType.ADD -> { newNum++; null to newNum }
            }
            // Capture the SpanStyle of the line in the highlighted full text. Row index = row number - 1 (0-based).
            val highlighted = when (line.type) {
                LineDiff.LineType.REMOVE -> sliceLineHighlight(oldHighlighted, oldOffsets, oldN?.let { it - 1 })
                LineDiff.LineType.ADD -> sliceLineHighlight(newHighlighted, newOffsets, newN?.let { it - 1 })
                LineDiff.LineType.CONTEXT -> sliceLineHighlight(oldHighlighted, oldOffsets, oldN?.let { it - 1 })
            }
            DiffRow(line.type, line.text, highlighted, oldN, newN)
        }

        val added = rows.count { it.type == LineDiff.LineType.ADD }
        val removed = rows.count { it.type == LineDiff.LineType.REMOVE }
        return@withContext DiffData(path, oldRef, newRef, rows, added, removed)
    }

    /**
     * Current actual dark mode: AUTO follows the system, consistent with the darkTheme determination of AIEditorTheme in MainActivity.
     */
    private suspend fun currentDarkMode(): Boolean {
        val themeMode = themeSettings.themeModeFlow.first()
        val systemDark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        return when (themeMode) {
            AppThemeMode.AUTO -> systemDark
            AppThemeMode.DARK -> true
            AppThemeMode.LIGHT -> false
        }
    }

    /**
     * Intercept the SpanStyle of a certain line from the full-text highlighted AnnotatedString and return a new AnnotatedString containing only the text + style of the line.
 * Return null (downgraded to plain text) when lineIndex is out of range or highlight is null.
 */
    private fun sliceLineHighlight(
        highlighted: androidx.compose.ui.text.AnnotatedString?,
        offsets: IntArray,
        lineIndex: Int?
    ): androidx.compose.ui.text.AnnotatedString? {
        if (highlighted == null || lineIndex == null || lineIndex < 0 || lineIndex >= offsets.size) return null
        val start = offsets[lineIndex]
        val end = if (lineIndex + 1 < offsets.size) offsets[lineIndex + 1] - 1 else highlighted.length
        if (start >= highlighted.length || end <= start) return null
        return highlighted.subSequence(start, end)
    }

    /** Calculate the starting offset of each line in the full text (including the virtual offset after the last line = full text length). */
    private fun lineOffsets(text: String): IntArray {
        val lines = text.split('\n')
        val offsets = IntArray(lines.size + 1)
        var pos = 0
        for (i in lines.indices) {
            offsets[i] = pos
            pos += lines[i].length + 1 // +1 is the newline character
        }
        offsets[lines.size] = pos
        return offsets
    }
}
