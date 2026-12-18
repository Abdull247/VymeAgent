package vyme.ai.agent.feature.agent.domain.permission

/**
 * Built-in security whitelist: Common and indeed "read-only, no side effects, no network, no child process forking" command prefixes, automatically allowed without pop-up windows.
 *
 * This is an immutable whitelist built into the code - it is deliberately not included in the DataStore, let alone `~/workspace`, and is consistent with the authorization layer.
 * The security principle of "Rules will never be transferred to the container": AI in the container cannot read and write this table to extend its own rights.
 *
 * Design principles (must be maintained):
 * - Only commands that read "no matter what parameters are passed" are included. Any commands that can write files, change status, connect to the Internet, or spawn sub-processes will not be accepted.
 * - Derived execution classes will not be accepted: `node`/`python`/`ruby`/`sh -c`/`xargs`/`find -exec`/`env CMD`/`command CMD`/
 *   `source`/`.`/`eval`/`sed -i`/`awk system()` - Otherwise, `env rm -rf /` and the like will be mistakenly allowed by the prefix rule.
 * - Writable commands are not accepted: `find` (can -exec/-delete), `sed`/`awk` (can -i/system), `tee`, `cp`/`mv`/`rm`/`ln`/
 *   `mkdir`/`rmdir`/`chmod`/`chown`/`touch`/`dd`。
 * - Network categories are not accepted: `curl`/`wget`/`ssh`/`scp`/`rsync`.
 * - Leaked/derivable but not accepted: `env`/`printenv` (leaks environment variables and `env CMD` is derived).
 * - git only accepts the subcommand "any parameters are read-only"; pull/clone/push/commit/add/reset/checkout/branch/tag/merge/rebase is not accepted.
 *
 * matches the token prefix semantics of [ShellCommandParser.matches]: `git status` hits `git status -s`, but does not hit `git push`.
 *
 * Security: Users can add DENY rules in the management interface to override this whitelist (DENY takes precedence over all ALLOWs in evaluation, including built-in).
 * Non-statically determined commands (including command substitution/grouping/absolute path redirection) do not go through this whitelist and still pop up.
 */
object BuiltInSafeCommands {

    /** Subcommand prefix for "any parameters are read-only" in git; write operation subcommands are not included in this list and still require pop-up window authorization. */
    private val GIT_READ_ONLY_PREFIXES: List<String> = listOf(
        "git status", "git log", "git diff", "git show", "git blame",
        "git rev-parse", "git ls-files", "git describe", "git for-each-ref",
        "git cat-file", "git ls-tree", "git config --get",
        "git stash list", "git remote -v"
    )

    /** Security command prefix for automatic release (matched by token prefix). */
    val SAFE_PREFIXES: List<String> = listOf(
        // ——Directory/file meta information view (read-only)——
        "ls", "pwd", "tree", "stat", "file", "du", "df",
        "basename", "dirname", "realpath", "readlink", "lsof",
        // ——File content viewing (read-only; relative redirections to write workspace files are considered acceptable by the ShellCommandParser established policy)——
        "cat", "head", "tail", "less", "more", "wc", "nl", "tac", "paste", "column",
        // ——Search (read only)——
        "grep", "egrep", "fgrep", "rg", "ack", "zgrep",
        // ——Text processing (read-only, output to stdout; does not include sed/awk, both can change the file with -i/ system)——
        "sort", "uniq", "cut", "tr", "fold", "fmt", "expand", "unexpand", "rev", "comm", "diff", "cmp",
        // ——Information/Search/System Monitoring (read-only; does not include env/printenv - will leak environment variables and can be executed fork)——
        "echo", "printf", "date", "whoami", "id", "uname", "hostname", "uptime", "nproc", "cal",
        "which", "type", "whereis", "locate", "getconf",
        "ps", "top", "free", "htop", "vmstat", "lscpu", "lsblk", "arch", "clear", "history", "true", "false"
    ) + GIT_READ_ONLY_PREFIXES

    /** Whether this segment hits any built-in security prefix. */
    fun isSafe(segmentTokens: List<String>): Boolean =
        SAFE_PREFIXES.any { ShellCommandParser.matches(it, segmentTokens) }
}
