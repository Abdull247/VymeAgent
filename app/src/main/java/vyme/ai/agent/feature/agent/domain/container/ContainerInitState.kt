package vyme.ai.agent.feature.agent.domain.container

/**
 * Real-time progress status of container initialization. Exposed by [LinuxContainerEngine.initProgress], available to terminal pages/AI pages, etc.
 * The initialization portal shares the same progress (engine is @Singleton). StateFlow automatically conflation, high-frequency updates only retain the latest value.
 */
sealed interface ContainerInitState {
    /** has not started initialization yet. */
    data object Idle : ContainerInitState

    /** is cleaning the data left by the previous container (deletion of old rootfs after resetting/changing the image), [processed] is the number of cleaned entries. */
    data class CleaningOldRootfs(val processed: Int) : ContainerInitState

    /** Decompressing Alpine rootfs, [processed] is the number of processed tar entries. */
    data class ExtractingRootfs(val processed: Int) : ContainerInitState

    /** is installing the basic package (python3/git/pip/node/npm/rg), [line] is the real-time output line of the apk (can be null). */
    data class InstallingPackages(val line: String?) : ContainerInitState

    /** The container is ready (rootfs decompression + basic package installation are completed; proot is installed with the APK, no deployment is required). */
    data object Ready : ContainerInitState

    /** Initialization failed, [reason] is the reason. */
    data class Failed(val reason: String) : ContainerInitState
}
