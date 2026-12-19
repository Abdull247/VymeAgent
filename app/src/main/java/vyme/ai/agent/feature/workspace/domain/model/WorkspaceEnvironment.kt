package vyme.ai.agent.feature.workspace.domain.model

/**
 * Where the agent runs the important work of a workspace.
 *
 * The selection is per workspace and shown in the sidebar "Environments" menu. It travels to the
 * agent inside the request context, so the model always knows where it must run commands.
 */
enum class WorkspaceEnvironment(val storageValue: String) {
    /** The Android device itself (terminal emulator, local files). */
    DEVICE("device"),

    /** instaBox remote sandbox, driven by the `linux_machine` tool. */
    INSTABOX("instabox"),

    /** E2B remote sandbox, driven by the `e2b_sandbox` tool. */
    E2B("e2b");

    val isRemote: Boolean get() = this != DEVICE

    /** Agent-facing name, used in the system prompt fragment. */
    val promptLabel: String
        get() = when (this) {
            DEVICE -> "Device (this Android phone)"
            INSTABOX -> "instaBox remote sandbox"
            E2B -> "E2B remote sandbox"
        }

    /** Tool that drives this environment, null when the work runs on the device. */
    val remoteToolName: String?
        get() = when (this) {
            DEVICE -> null
            INSTABOX -> "linux_machine"
            E2B -> "e2b_sandbox"
        }

    companion object {
        fun fromStorage(raw: String?): WorkspaceEnvironment =
            entries.firstOrNull { it.storageValue == raw } ?: DEVICE
    }
}
