package vyme.ai.agent.feature.agent.domain.shizuku

import android.os.Bundle
import vyme.ai.agent.feature.agent.domain.container.BoundedOutput
import java.util.concurrent.TimeUnit

/**
 * Shizuku UserService: Instantiated by Shizuku in the shell (uid 2000) process, it executes shell commands on behalf of the App.
 *
 * This process is not a legal Android application process. It can only use Java/system-level API and cannot use Context-related capabilities.
 * (getContentResolver / registerReceiver, etc.), so the implementation only uses [ProcessBuilder].
 *
 * Class names and constructors will be loaded reflectively by Shizuku and cannot be obfuscated by R8 (see proguard-rules.pro).
 */
class ShizukuShellService : IShizukuShellService.Stub() {

    /** Shizuku reserved destruction entry: triggered when unbindUserService(remove=true) is used to end this process. */
    override fun destroy() {
        System.exit(0)
    }

    override fun exec(command: String, timeoutMs: Int): Bundle {
        val result = Bundle()
        var process: Process? = null
        try {
            process = ProcessBuilder("sh", "-c", command)
                .redirectErrorStream(true)
                .start()
            // Output reading and waiting for completion must be parallel: if the pipe is full, the child process will be blocked, and waitingFor first and then reading will cause a deadlock.
            // Simultaneous limiting: Binder transaction buffer upper limit is 1MB, direct return of extremely large output will throw TransactionTooLargeException.
            val output = BoundedOutput()
            val reader = Thread {
                runCatching {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            output.append(line)
                            output.append("\n")
                        }
                    }
                }
            }
            reader.start()
            val finished = process.waitFor(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            if (!finished) process.destroyForcibly()
            reader.join(READER_JOIN_TIMEOUT_MS)
            result.putString(KEY_OUTPUT, output.build())
            result.putInt(KEY_EXIT_CODE, if (finished) process.exitValue() else EXIT_TIMEOUT)
        } catch (e: Exception) {
            result.putString(KEY_OUTPUT, e.message ?: "Execution failed")
            result.putInt(KEY_EXIT_CODE, EXIT_FAILURE)
        } finally {
            process?.destroy()
        }
        return result
    }

    companion object {
        const val KEY_OUTPUT = "output"
        const val KEY_EXIT_CODE = "exitCode"

        /** The exit code when the command times out (the process is forcibly killed). */
        const val EXIT_TIMEOUT = -1000

        /** Exit code when startup/read exception occurs. */
        const val EXIT_FAILURE = -1

        private const val READER_JOIN_TIMEOUT_MS = 2_000L
    }
}
