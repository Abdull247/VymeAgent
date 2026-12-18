package vyme.ai.agent.feature.agent.domain.device

import android.content.Context
import vyme.ai.agent.core.util.FileLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * ROOT "Pseudo Front Desk": As root, the system always treats the application as a foreground process, so that it no longer
 * hangs its network. It only takes effect when the device has obtained ROOT. If there is no ROOT, it will be skipped silently.
 *
 * ## Why must we do this?
 *
 * SSE hangs silently after switching to the background. According to actual measurements, there is a limitation that the two layers are independent of each other. Only one layer is not enough:
 *
 * 1. **cgroup v2 freezer**: The thread is suspended entirely and stops on socket `read()` - no advancement,
 *    does not throw an exception (so there is no error in the log); the backlog of RST at the moment of unfreezing bursts into
 *    `SocketException: Software caused connection abort`, two independent connections together in milliseconds
 *    Both died because it was a process-level event rather than a peer timeout.
 *
 *    Note that cgroup freezing is **hierarchical inheritance**. When UID level freeze=1, all subordinate processes are frozen.
 *    Even if the process-level file displays 0, it is invalid - just looking at the process level will lead to the wrong conclusion of "not frozen".
 *    And when frozen, `/proc/<pid>/status` is still `S (sleeping)` (`TASK_FROZEN` is just
 *    `TASK_INTERRUPTIBLE` plus flag bit), the process status cannot be used to determine freezing.
 *
 * 2. **ROM private background network control**: ColorOS (OPPO/OnePlus) has `hans` native guard,
 *    Write the background UID into netd’s eBPF map (`map_oplus-netd_app_drop_wlan_socket_uid_limit_map`
 *    etc.), packets are lost directly at the socket layer. At this time, there is not a single rule in iptables. Check the firewall.
 *    White check; it appears as `UnknownHostException` (DNS packets are lost), which is different from freezing.
 *
 * Both have nothing to do with the front-end service, `PARTIAL_WAKE_LOCK`, `WifiLock`, `netpolicy` whitelist——
 * Those that guarantee CPU/priority/background data quotas cannot control "thread not executing" and "socket packet loss".
 *
 * ## Countermeasure: Continuous maintenance rather than one-time setting
 *
 * The system will constantly change the status back, so the one-time setting cannot last more than a few seconds. Pull a root resident here
 * Daemon loop maintenance (marker file is used to ensure a single instance, and the application process will exit automatically after disappearing):
 *
 * - High frequency (every 2s): Unfreeze UID level + all process levels `cgroup.freeze`;
 * - Low frequency (every 10s): `standby bucket = active`, background running AppOps allow;
 * - Every check: `stop hans` (Only ColorOS when the service is present);
 * - One-time: Turn off the global `app_standby_enabled`, `netpolicy` background data whitelist.
 *
 * Deliberately **not apply for the Doze whitelist**: there is no need to continue working after the screen is paused, only the network is suspended.
 *
 * The guarded stdout/stderr must be redirected to `/dev/null`: the caller merged stderr into
 * stdout and read EOF, the background process holding the pipe will cause the `waitFor()` card to be full and time out.
 */
@Singleton
class RootNetworkGuard @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val deviceRootEngine: DeviceRootEngine
) {
    private val mutex = Mutex()

    @Volatile
    private var lastAppliedAtMs = 0L

    /**
     * App background network exemption. Must be called in the IO thread (internally via `su` subprocess).
     *
     * Throttling by [APPLY_INTERVAL_MS] within the same session: Once these settings are in effect, they remain in effect.
     * There is no need to fork su once for every message. If it fails, don't throw it away and leave it to the upper level to continue on the regular keep-alive path.
     *
     * @return Whether it has taken effect (or just this time); no ROOT returns false.
     */
    suspend fun applyIfRooted(): Boolean {
        // The ROOT detection itself has a cache and is silently skipped when ROOT is not obtained.
        if (!deviceRootEngine.isProvisioned()) return false

        return mutex.withLock {
            val now = System.currentTimeMillis()
            if (now - lastAppliedAtMs < APPLY_INTERVAL_MS) return@withLock true

            val pkg = context.packageName
            // One script at a time su: Make one-time settings first, then drop the daemon script and pull it up in the background.
            // $pkg is injected by Kotlin; \$xxx is a variable of the device shell and needs to be escaped.
            val script = buildString {
                append("uid=\$(stat -c %u /data/data/$pkg 2>/dev/null); ")
                // ---- One-time: Turn off the App Standby that will push back the background network, and add background data whitelist ----
                append("settings put global app_standby_enabled 0; ")
                append("[ -n \"\$uid\" ] && cmd netpolicy add restrict-background-whitelist \$uid; ")
                // ---- Unfreeze immediately without waiting for the first tick of guard ----
                append("if [ -n \"\$uid\" ]; then for f in /sys/fs/cgroup/apps/uid_\$uid/cgroup.freeze ")
                append("/sys/fs/cgroup/uid_\$uid/cgroup.freeze ")
                append("/sys/fs/cgroup/apps/uid_\$uid/pid_*/cgroup.freeze ")
                append("/sys/fs/cgroup/uid_\$uid/pid_*/cgroup.freeze; ")
                append("do [ -f \"\$f\" ] && echo 0 > \"\$f\" 2>/dev/null; done; fi; ")
                append("am set-standby-bucket $pkg active; ")
                append("cmd appops set $pkg RUN_IN_BACKGROUND allow; ")
                append("cmd appops set $pkg RUN_ANY_IN_BACKGROUND allow; ")
                // ---- Stop the ROM’s private background network management and control daemon (ColorOS’s hans) ----
                append("if [ \"\$(getprop init.svc.hans)\" = running ]; then stop hans; fi; ")
                // ---- Drop the daemon script: heredoc quotation marks to avoid early expansion of the shell ----
                append("cat > $GUARD_PATH <<'VYME_GUARD_EOF'\n")
                append("#!/system/bin/sh\n")
                append("u=\$(stat -c %u /data/data/$pkg 2>/dev/null)\n")
                append("op=\$(cat $GUARD_MARKER 2>/dev/null)\n")
                append("if [ -n \"\$op\" ] && [ -d /proc/\$op ]; then exit 0; fi\n")
                append("echo \$\$ > $GUARD_MARKER 2>/dev/null\n")
                append("i=0\n")
                append("while [ \$i -lt $GUARD_MAX_TICKS ]; do\n")
                append("  pidof $pkg >/dev/null 2>&1 || break\n")
                // High frequency: unfreeze (pure echo, negligible overhead)
                append("  for f in /sys/fs/cgroup/apps/uid_\$u/cgroup.freeze /sys/fs/cgroup/uid_\$u/cgroup.freeze ")
                append("/sys/fs/cgroup/apps/uid_\$u/pid_*/cgroup.freeze /sys/fs/cgroup/uid_\$u/pid_*/cgroup.freeze; do\n")
                append("    [ -f \"\$f\" ] && echo 0 > \"\$f\" 2>/dev/null\n")
                append("  done\n")
                // Every time: suppress the ROM private control guard (it will drop the background UID packet at the socket layer)
                append("  if [ \"\$(getprop init.svc.hans)\" = running ]; then stop hans; fi\n")
                // Low frequency: am/cmd is a java command, the fork overhead is large, and it needs to be executed at a reduced frequency.
                append("  if [ \$((i % $STATE_EVERY_TICKS)) -eq 0 ]; then\n")
                append("    am set-standby-bucket $pkg active >/dev/null 2>&1\n")
                append("    cmd appops set $pkg RUN_IN_BACKGROUND allow >/dev/null 2>&1\n")
                append("    cmd appops set $pkg RUN_ANY_IN_BACKGROUND allow >/dev/null 2>&1\n")
                append("  fi\n")
                append("  sleep $GUARD_TICK_SECONDS\n")
                append("  i=\$((i+1))\n")
                append("done\n")
                append("rm -f $GUARD_MARKER 2>/dev/null\n")
                append("VYME_GUARD_EOF\n")
                append("nohup sh $GUARD_PATH >/dev/null 2>&1 &\n")
                // ---- Read back the key status so that you can confirm at a glance whether the log is really effective ----
                append("echo \"freeze=\$(cat /sys/fs/cgroup/apps/uid_\$uid/cgroup.freeze 2>/dev/null) ")
                append("hans=\$(getprop init.svc.hans) bucket=\$(am get-standby-bucket $pkg)\"")
            }

            val result = runCatching {
                deviceRootEngine.runCommandSyncWithExit(script, null, TIMEOUT_MS)
            }.getOrElse {
                FileLogger.w(TAG, "ROOT network exemption execution failed: ${it.message}")
                return@withLock false
            }

            if (result.exitCode == null) {
                FileLogger.w(TAG, "ROOT network exemption not completed: ${result.output.take(200)}")
                return@withLock false
            }
            lastAppliedAtMs = now
            val status = result.output.lineSequence()
                .firstOrNull { it.contains("freeze=") }
                ?.trim()
            FileLogger.i(
                TAG,
                "ROOT pseudo front desk has been arranged (exit=$result.exitCode) $status"
            )
            true
        }
    }

    private companion object {
        const val TAG = "RootNetworkGuard"

        /** Single script timeout: `cmd netpolicy` Occasionally stuck, enough but not enough to delay task startup. */
        const val TIMEOUT_MS = 15_000L

        /**
         * Throttling interval: It only determines how often the guard will be re-verified and replenished, and the guard itself will continue to be maintained during this period.
         * cannot be too long - the guard may be cleared by the system, and if the interval is too long, it will leave an empty window that no one can maintain;
         * The script itself is idempotent (marker policy instance) and takes less than 1 second. Verification once every minute is cheap enough.
         */
        const val APPLY_INTERVAL_MS = 60 * 1000L

        /** Daemon script placement path. */
        const val GUARD_PATH = "/data/local/tmp/.vyme_guard.sh"

        /** Guard single instance marker: save the pid, and the process will be deemed invalid if it disappears. */
        const val GUARD_MARKER = "/data/local/tmp/.vyme_guard"

        /** Guard each cycle interval (seconds): The system refreezes at the second level, and 2 seconds is enough to suppress it. */
        const val GUARD_TICK_SECONDS = 2

        /** `am`/`cmd` are java commands and forks are expensive and are only executed once every N ticks. */
        const val STATE_EVERY_TICKS = 5

        /** The maximum number of ticks that the guard can survive: 2s × 1800 = 60 minutes, covering the order of a long task. */
        const val GUARD_MAX_TICKS = 1800
    }
}
