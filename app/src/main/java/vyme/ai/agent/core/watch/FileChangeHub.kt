package vyme.ai.agent.core.watch

import android.os.FileObserver
import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.agent.domain.container.ContainerInstaller
import vyme.ai.agent.feature.settings.data.repository.ExecutionMode
import vyme.ai.agent.feature.settings.data.repository.ExecutionModeHolder
import vyme.ai.agent.feature.workspace.data.repository.WorkspaceRepository
import vyme.ai.agent.feature.workspace.domain.WorkspacePathMapper
import java.io.File
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * App-level file change monitoring center: monitors the current active workspace and the two roots of `~/.vyme` (you can also subscribe to any host directory),
 * Changes are merged into batches and then broadcast; subscribers declare scope and filtering rules as needed. Directories that no one subscribes to do not hold inotify handles and do not poll.
 *
 * There are two levels of event sources:
 * - Single-layer inotify per directory (automatically added with the new directory when the subscription statement is recursive);
 * - Subscription-level snapshot polling (recursively compare mtime/size by subscription range), covering the PRoot binding directory and the external FUSE directory
 *   Models with invalid inotify can also find incomplete changes in inotify events such as "the entire directory is moved/replaced".
 *
 * Filtering takes effect according to the subscriber: both recursive pruning and event delivery use the subscription's own [WatchFilter]. The same directory can be visible to one subscription.
 * Subscription to another is ignored. Pruning only looks at the parent path segment, so the additions and deletions of the pruned directory itself will still be reported (only the parent directory list can see it).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class FileChangeHub @Inject constructor(
    private val workspaceRepository: WorkspaceRepository,
    private val containerInstaller: ContainerInstaller,
    private val pathMapper: WorkspacePathMapper,
    private val executionModeHolder: ExecutionModeHolder
) {
    companion object {
        private const val TAG = "FileChangeHub"

        /** Default length of batch window: Changes to the same path in the window are merged into one, and the window will expire when it expires. */
        const val DEFAULT_BATCH_WINDOW_MS = 300

        /** The upper limit of single batch details, if exceeded, it will be truncated (only the "changed" signal will be retained). */
        private const val MAX_BATCH_SIZE = 512

        /** Snapshot polling interval. */
        private const val POLL_INTERVAL_MS = 2000L

        /** Probe interval when the subscription root does not yet exist. */
        private const val ROOT_WAIT_INTERVAL_MS = 2000L

        /** The maximum number of entries collected in a single snapshot to prevent the traversal overhead of each round of extremely large subscriptions from getting out of control. */
        private const val MAX_SNAPSHOT_ENTRIES = 4096

        /** The upper limit of the number of directories that a single subscription can hold inotify handles prevents large warehouses from running out of inotify watches. */
        private const val MAX_WATCHED_DIRS = 512

        /** The upper limit of the original event queue to be processed; when it is exceeded, the oldest events are discarded (with snapshot polling to protect the bottom) to prevent unbounded growth of memory when files increase rapidly. */
        private const val MAX_PENDING_EVENTS = 4096

        /** The upper limit of the queue of batches to be broadcast; when exceeded, the oldest batch is discarded. */
        private const val MAX_PENDING_BATCHES = 256

        /** The root path of the workspace as seen by the AI. */
        const val CONTAINER_ROOT = WorkspacePathMapper.CONTAINER_ROOT

        /** The root path of the AI ​​configuration directory within the container. */
        const val VYME_ROOT = WorkspacePathMapper.VYME_ROOT

        private const val IN_IGNORED = 0x00008000

        private val MASK = FileObserver.CREATE or FileObserver.DELETE or FileObserver.MOVED_TO or
            FileObserver.MOVED_FROM or FileObserver.CLOSE_WRITE
    }

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** FileObserver must be bound to Looper's thread creation and startWatching, so the observer starts and stops on the main thread. */
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Home directory path → Observer for this directory (multiple subscriptions share the same one). */
    private val dirWatches = ConcurrentHashMap<String, DirWatch>()

    /** Both roots are subscribed, recursively. */
    fun watchAll(
        filter: WatchFilter = WatchFilter.DEFAULT,
        fallbackPoll: Boolean = true,
        batchWindowMs: Int = DEFAULT_BATCH_WINDOW_MS
    ): Flow<FileChangeBatch> = merge(
        watchWorkspace(
            recursive = true,
            filter = filter,
            fallbackPoll = fallbackPoll,
            batchWindowMs = batchWindowMs
        ),
        watchVyme(
            recursive = true,
            filter = filter,
            fallbackPoll = fallbackPoll,
            batchWindowMs = batchWindowMs
        )
    )

    /**
     * Subscribe to the current workspace (rebuild automatically following workspace switching). [containerSubPath] is the container path, defaulting to the entire workspace root.
     * In remote mode, the workspace is on the server and the host does not have a corresponding directory, and the subscription degrades to an empty stream.
     */
    fun watchWorkspace(
        containerSubPath: String = CONTAINER_ROOT,
        recursive: Boolean = false,
        filter: WatchFilter = WatchFilter.DEFAULT,
        fallbackPoll: Boolean = true,
        batchWindowMs: Int = DEFAULT_BATCH_WINDOW_MS
    ): Flow<FileChangeBatch> = workspaceRepository.current
        .map { workspaceRepository.currentPath() }
        .distinctUntilChanged()
        .flatMapLatest {
            if (executionModeHolder.currentMode() == ExecutionMode.REMOTE_SSH) {
                emptyFlow()
            } else {
                watchHostDir(
                    hostDir = pathMapper.toHostFile(containerSubPath),
                    containerRootPath = containerSubPath.trimEnd('/'),
                    root = ChangeRoot.WORKSPACE,
                    recursive = recursive,
                    filter = filter,
                    fallbackPoll = fallbackPoll,
                    batchWindowMs = batchWindowMs
                )
            }
        }

    /** Subscribe to the subpath under the AI ​​configuration directory (`~/.vyme`). [containerSubPath] is empty to indicate the directory itself. */
    fun watchVyme(
        containerSubPath: String = "",
        recursive: Boolean = false,
        filter: WatchFilter = WatchFilter.DEFAULT,
        fallbackPoll: Boolean = true,
        batchWindowMs: Int = DEFAULT_BATCH_WINDOW_MS
    ): Flow<FileChangeBatch> {
        val sub = containerSubPath.trim('/')
        return watchHostDir(
            hostDir = if (sub.isEmpty()) containerInstaller.vymeDir else File(containerInstaller.vymeDir, sub),
            containerRootPath = if (sub.isEmpty()) VYME_ROOT else "$VYME_ROOT/$sub",
            root = ChangeRoot.VYME,
            recursive = recursive,
            filter = filter,
            fallbackPoll = fallbackPoll,
            batchWindowMs = batchWindowMs
        )
    }

    /**
     * Subscribe to any host directory (such as the local mirror directory of the synchronization engine). [containerRootPath] is null and the container path is given by
     * [WorkspacePathMapper.toContainerPath] Reverse. Do not give up the subscription when the directory does not exist yet - wait for it to appear before hanging watch.
     * and report "directory appearance" as a change (project-level `.vyme/skills` such directories are often built later).
     */
    fun watchHostDir(
        hostDir: File,
        containerRootPath: String? = null,
        root: ChangeRoot = ChangeRoot.OTHER,
        recursive: Boolean = false,
        filter: WatchFilter = WatchFilter.DEFAULT,
        fallbackPoll: Boolean = true,
        batchWindowMs: Int = DEFAULT_BATCH_WINDOW_MS
    ): Flow<FileChangeBatch> = flow {
        val subscription = Subscription(
            rootDir = hostDir,
            containerRootPath = containerRootPath,
            rootKind = root,
            recursive = recursive,
            filter = filter,
            fallbackPoll = fallbackPoll,
            windowMs = batchWindowMs
        )
        try {
            subscription.start()
            emitAll(subscription.batches)
        } finally {
            subscription.stop()
        }
    }

    private data class RawEvent(val hostPath: String, val kind: ChangeKind)

    /** A subscription: holds its own registered directory collection, filtering rules, batch windows and snapshot polling. */
    private inner class Subscription(
        private val rootDir: File,
        private val containerRootPath: String?,
        private val rootKind: ChangeRoot,
        private val recursive: Boolean,
        private val filter: WatchFilter,
        private val fallbackPoll: Boolean,
        private val windowMs: Int
    ) {
        private val events = Channel<RawEvent>(
            capacity = MAX_PENDING_EVENTS,
            onBufferOverflow = BufferOverflow.DROP_OLDEST
        )
        private val batchesChannel = Channel<FileChangeBatch>(
            capacity = MAX_PENDING_BATCHES,
            onBufferOverflow = BufferOverflow.DROP_OLDEST
        )
        val batches: Flow<FileChangeBatch> = batchesChannel.receiveAsFlow()

        private val myDirs = ConcurrentHashMap.newKeySet<String>()

        @Volatile
        private var rules: IgnoreRules = IgnoreRules.of(filter, emptyList())
        private var mergeJob: Job? = null
        private var pollJob: Job? = null
        private var attachJob: Job? = null

        fun start() {
            rules = IgnoreRules.of(
                filter,
                if (filter.followGitignore) readGitignorePatterns(rootDir) else emptyList()
            )
            mergeJob = ioScope.launch { mergeLoop() }
            if (rootDir.isDirectory) {
                attachTree()
            } else {
                awaitRoot()
            }
        }

        fun stop() {
            mergeJob?.cancel()
            mergeJob = null
            pollJob?.cancel()
            pollJob = null
            attachJob?.cancel()
            attachJob = null
            for (path in myDirs) dirWatches[path]?.unsubscribe(this)
            myDirs.clear()
            batchesChannel.close()
        }

        private fun attachTree() {
            registerTree(rootDir, reportNew = false)
            startPolling()
        }

        /** The subscription root does not exist yet: wait for it to appear before hanging watch. The appearance itself is considered a change. */
        private fun awaitRoot() {
            attachJob = ioScope.launch {
                while (isActive && !rootDir.isDirectory) delay(ROOT_WAIT_INTERVAL_MS)
                if (!isActive) return@launch
                events.trySend(RawEvent(rootDir.absolutePath, ChangeKind.CREATED))
                attachTree()
            }
        }

        /** Register the directory recursively; pruning only targets the parent path segment, so it is judged first and then registered. When [Newreport] is true, the inventory of direct children of the newly mounted directory will be supplemented. */
        private fun registerTree(dir: File, reportNew: Boolean) {
            val parts = relativePartsOf(rootDir, dir)
            if (parts.isNotEmpty() && rules.isIgnoredDir(parts)) return
            register(dir, reportNew)
            if (!recursive) return
            dir.listFiles()?.forEach { child -> if (child.isDirectory) registerTree(child, reportNew) }
        }

        private fun register(dir: File, reportNew: Boolean) {
            val path = dir.absolutePath
            if (!myDirs.add(path)) {
                FileLogger.d(TAG, "[diag] Directory monitoring has been registered, skip repeated registration: $path")
                return
            }
            if (dirWatches.size >= MAX_WATCHED_DIRS && !dirWatches.containsKey(path)) {
                myDirs.remove(path)
                FileLogger.w(TAG, "The number of monitoring directories reaches the upper limit $MAX_WATCHED_DIRS, and the expansion is stopped: $path")
                return
            }
            // Before watch takes effect, the entries in the newly appeared directory do not have any watcher present, and inotify will not report it.
            // Supplementally report the existing direct sub-items of the directory to cover this hole; subsequent additions will still be reported by inotify. No additional registration is required for initial registration.
            // Otherwise, when the subscription is created, the entire workspace will be reported as a new addition.
            val onReady: (() -> Unit)? = if (reportNew) {
                { ioScope.launch { reportExistingChildren(dir) } }
            } else null
            FileLogger.d(TAG, "[diag] Register directory monitoring: $path reportNew=$reportNew")
            dirWatches.computeIfAbsent(path) { DirWatch(dir) }.subscribe(this, onReady)
        }

        /** After mounting monitoring, scan sub-items to cover the directories created between the first scan and startWatching. */
        private fun reportExistingChildren(dir: File) {
            val children = dir.listFiles() ?: return
            FileLogger.d(TAG, "[diag] Supplementary report of new catalog sub-items: ${dir.absolutePath} Quantity=${children.size}")
            for (child in children) {
                events.trySend(RawEvent(child.absolutePath, ChangeKind.CREATED))
                if (recursive && child.isDirectory) registerTree(child, reportNew = true)
            }
        }

        fun onWatchInvalidated(path: String) {
            if (!myDirs.remove(path)) return
            FileLogger.w(TAG, "Directory monitoring failed, ready to remount: $path")
            val dir = File(path)
            if (dir.isDirectory) {
                registerTree(dir, reportNew = true)
            } else if (path == rootDir.absolutePath) {
                awaitRoot()
            }
        }

        fun onEvent(watch: DirWatch, hostPath: String, kind: ChangeKind) {
            events.trySend(RawEvent(hostPath, kind))
            // Recursive subscription: Newly appeared directories need to be supplemented (callback is in the main thread, and the file system check switches to IO).
            if (recursive && kind == ChangeKind.CREATED) {
                ioScope.launch {
                    val child = File(hostPath)
                    if (child.isDirectory) registerTree(child, reportNew = true)
                }
            }
        }

        /**
         * Snapshot polling: recursive comparison based on subscription range (non-recursive subscriptions are only one layer above the root directory).
         * Recursive snapshots can discover deep changes and "entire subtrees moved/replaced" missed by inotify.
         */
        private fun startPolling() {
            if (!fallbackPoll || pollJob != null) return
            pollJob = ioScope.launch {
                var last = snapshotOfScope()
                while (isActive) {
                    delay(POLL_INTERVAL_MS)
                    val now = snapshotOfScope()
                    val diff = diffSnapshot(last, now)
                    last = now
                    for ((rel, kind) in diff) {
                        val hostPath =
                            if (rel.isEmpty()) rootDir.absolutePath else File(rootDir, rel).absolutePath
                        events.trySend(RawEvent(hostPath, kind))
                        if (recursive && kind == ChangeKind.CREATED) {
                            val child = File(hostPath)
                            if (child.isDirectory) registerTree(child, reportNew = true)
                        }
                    }
                }
            }
        }

        /** Subscription scope snapshot: The key is the path relative to the subscription root (the root itself is an empty string); the pruning directory is not entered. */
        private fun snapshotOfScope(): Map<String, String> {
            val out = HashMap<String, String>()
            if (!rootDir.isDirectory) return out
            var count = 0

            fun walk(dir: File, rel: String) {
                val children = dir.listFiles() ?: return
                for (child in children) {
                    if (count >= MAX_SNAPSHOT_ENTRIES) return
                    val childRel = if (rel.isEmpty()) child.name else "$rel/${child.name}"
                    count++
                    if (child.isDirectory) {
                        out[childRel] = "d"
                        if (recursive && !rules.isIgnoredDir(relativePartsOf(rootDir, child))) {
                            walk(child, childRel)
                        }
                    } else {
                        out[childRel] = "f:${child.lastModified()}:${child.length()}"
                    }
                }
            }

            walk(rootDir, "")
            return out
        }

        private fun containerPathOf(hostPath: String): String {
            val base = containerRootPath ?: return pathMapper.toContainerPath(hostPath)
            val rel = relativePartsOf(rootDir, File(hostPath)).joinToString("/")
            return if (rel.isEmpty()) base else "$base/$rel"
        }

        private suspend fun mergeLoop() {
            while (true) {
                val first = events.receive()
                val merged = LinkedHashMap<String, ChangeKind>()
                var truncated = false

                fun accept(event: RawEvent) {
                    val existing = merged[event.hostPath]
                    if (existing == null) {
                        if (merged.size >= MAX_BATCH_SIZE) {
                            truncated = true
                            return
                        }
                        merged[event.hostPath] = event.kind
                    } else {
                        merged[event.hostPath] = mergeKind(existing, event.kind)
                    }
                }

                accept(first)
                // Fixed window: Expiration Betfair. Silent debounce will not be issued during the compilation of such continuous changes, swallowing up refreshes.
                val deadline = System.currentTimeMillis() + windowMs
                while (true) {
                    val remain = deadline - System.currentTimeMillis()
                    if (remain <= 0) break
                    val next = withTimeoutOrNull(remain) { events.receive() } ?: break
                    accept(next)
                }

                val changes = merged.map { (path, kind) ->
                    FileChange(rootKind, path, containerPathOf(path), kind)
                }
                batchesChannel.send(FileChangeBatch(changes, truncated))
            }
        }
    }

    /** An observer for the home directory, started and stopped based on the subscription reference count (multiple subscriptions share the same one). */
    private inner class DirWatch(private val dir: File) {
        private val path = dir.absolutePath
        private val subscribers: MutableSet<Subscription> =
            Collections.newSetFromMap(ConcurrentHashMap<Subscription, Boolean>())
        private val lock = Any()

        private var observer: FileObserver? = null

        fun subscribe(sub: Subscription, onReady: (() -> Unit)? = null) {
            val firstSubscriber = synchronized(lock) {
                val first = subscribers.isEmpty()
                subscribers.add(sub)
                first
            }
            // Callback immediately when the watch has taken effect; otherwise, it will be queued after the main thread startObserver, ensuring that onReady is later than startWatching.
            if (firstSubscriber) startObserver(onReady) else mainScope.launch { onReady?.invoke() }
        }

        fun unsubscribe(sub: Subscription) {
            val empty = synchronized(lock) {
                subscribers.remove(sub)
                subscribers.isEmpty()
            }
            if (empty) {
                stopObserver()
                dirWatches.remove(path, this)
            }
        }

        private fun startObserver(onReady: (() -> Unit)? = null) {
            mainScope.launch {
                if (observer != null) {
                    onReady?.invoke()
                    return@launch
                }
                @Suppress("DEPRECATION")
                val created = object : FileObserver(path, MASK) {
                    override fun onEvent(event: Int, child: String?) {
                        FileLogger.d(TAG, "[diag] FileObserver.onEvent path=$path event=0x${Integer.toHexString(event)} child=$child")
                        if (event and IN_IGNORED != 0) {
                            invalidate(this)
                            return
                        }
                        val name = child ?: return
                        val kind = kindOf(event) ?: return
                        dispatch(name, kind)
                    }
                }
                created.startWatching()
                observer = created
                FileLogger.d(TAG, "[diag] startWatching path=$path")
                // Must be after startWatching: from now on, inotify can capture new additions, and supplementary reporting is only responsible for earlier stocks. The two are seamlessly connected.
                onReady?.invoke()
            }
        }

        private fun invalidate(current: FileObserver) {
            if (observer !== current) return
            observer = null
            dirWatches.remove(path, this)
            val affected = synchronized(lock) {
                subscribers.toList().also { subscribers.clear() }
            }
            FileLogger.w(TAG, "Directory observer was removed by the system: $path, number of subscriptions=${affected.size}")
            for (sub in affected) sub.onWatchInvalidated(path)
        }

        private fun stopObserver() {
            val current = observer ?: return
            observer = null
            mainScope.launch { runCatching { current.stopWatching() } }
        }

        private fun dispatch(name: String, kind: ChangeKind) {
            val hostPath = File(dir, name).absolutePath
            FileLogger.d(TAG, "[diag] dispatch hostPath=$hostPath kind=$kind subscribers=${subscribers.size}")
            for (sub in subscribers) sub.onEvent(this, hostPath, kind)
        }

        private fun kindOf(event: Int): ChangeKind? = when {
            event and (FileObserver.CREATE or FileObserver.MOVED_TO) != 0 -> ChangeKind.CREATED
            event and (FileObserver.DELETE or FileObserver.MOVED_FROM) != 0 -> ChangeKind.DELETED
            event and FileObserver.CLOSE_WRITE != 0 -> ChangeKind.MODIFIED
            else -> null
        }
    }
}