package vyme.ai.agent.feature.agent.domain.permission

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BuiltInSafeCommandsTest {

    private fun safe(command: String): Boolean =
        BuiltInSafeCommands.isSafe(ShellCommandParser.analyze(command).segments.first())

    @Test
    fun readOnlyInspection_isSafe() {
        assertTrue(safe("ls"))
        assertTrue(safe("ls -la"))
        assertTrue(safe("pwd"))
        assertTrue(safe("cat README.md"))
        assertTrue(safe("grep -rn foo src/"))
        assertTrue(safe("rg pattern"))
        assertTrue(safe("wc -l file.txt"))
        assertTrue(safe("stat ."))
        assertTrue(safe("du -sh ."))
        assertTrue(safe("echo hello"))
        assertTrue(safe("which node"))
        assertTrue(safe("ps aux"))
        assertTrue(safe("top -n 1"))
        assertTrue(safe("free -m"))
        assertTrue(safe("htop"))
        assertTrue(safe("clear"))
        assertTrue(safe("history"))
    }

    @Test
    fun gitReadOnlySubcommands_areSafe() {
        assertTrue(safe("git status"))
        assertTrue(safe("git status -s"))
        assertTrue(safe("git log --oneline -5"))
        assertTrue(safe("git diff HEAD~1"))
        assertTrue(safe("git show abc1234"))
        assertTrue(safe("git blame src/Main.kt"))
        assertTrue(safe("git rev-parse HEAD"))
        assertTrue(safe("git ls-files"))
        assertTrue(safe("git config --get user.name"))
    }

    @Test
    fun gitWriteSubcommands_areNotSafe() {
        // The write operation subcommand is not in the whitelist and a pop-up window is required - consistent with "git pull/clone separate authorization".
        assertFalse(safe("git pull"))
        assertFalse(safe("git clone https://x/y"))
        assertFalse(safe("git push"))
        assertFalse(safe("git commit -m msg"))
        assertFalse(safe("git add ."))
        assertFalse(safe("git reset --hard"))
        assertFalse(safe("git checkout main"))
        assertFalse(safe("git branch -D feature"))
        assertFalse(safe("git tag v1.0"))
        assertFalse(safe("git merge feature"))
    }

    @Test
    fun mutatingOrExecutingCommands_areNotSafe() {
        // Derived executable/writable/network commands will not be allowed to be allowed to avoid env rm -rf / and the like being misplaced by prefix rules.
        assertFalse(safe("rm -rf /"))
        assertFalse(safe("env rm -rf /"))   // env can spawn child processes and never accept
        assertFalse(safe("command rm"))      // command can be derived
        assertFalse(safe("xargs rm"))
        assertFalse(safe("find . -exec rm {} \\;"))
        assertFalse(safe("sed -i s/a/b/ f"))
        assertFalse(safe("tee /etc/hosts"))
        assertFalse(safe("cp a b"))
        assertFalse(safe("mv a b"))
        assertFalse(safe("chmod 777 ."))
        assertFalse(safe("curl http://x"))
        assertFalse(safe("wget http://x"))
        assertFalse(safe("node -e code"))
        assertFalse(safe("python script.py"))
        assertFalse(safe("dd if=/dev/zero of=x"))
    }

    @Test
    fun leadingFlagOnGit_isNotSafe() {
        // git --version does not match any read-only subcommand prefix → no built-in release (harmless but not in the whitelist, pops up once).
        assertFalse(safe("git --version"))
    }
}
