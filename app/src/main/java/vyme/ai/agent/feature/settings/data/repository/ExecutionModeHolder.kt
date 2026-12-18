package vyme.ai.agent.feature.settings.data.repository

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Synchronous cache of execution mode: When the App starts, read the first frame mode cache from [ExecutionModeRepository] to the memory.
 * For each delegation layer (`DelegatingCommandEngine`/`DelegatingFileAccess`/`DelegatingTerminalSessionProvider`)
 * Read synchronously every time it is called, and decide whether to forward it to local or remote implementation.
 *
 * After switching the mode (setting page), call [setMode] to update the cache. The switch will take effect immediately without restarting.
 */
@Singleton
class ExecutionModeHolder @Inject constructor() {
    private val _mode = MutableStateFlow(ExecutionMode.LOCAL_PROOT)
    val mode: StateFlow<ExecutionMode> = _mode.asStateFlow()

    fun setMode(mode: ExecutionMode) {
        _mode.value = mode
    }

    fun currentMode(): ExecutionMode = _mode.value
}
