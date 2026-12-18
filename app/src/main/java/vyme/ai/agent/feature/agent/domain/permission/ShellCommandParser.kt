package vyme.ai.agent.feature.agent.domain.permission

/**
 * Secure static analyzer for shell commands - the security core of authorization systems.
 *
 * Responsibility: Split a command line into "top-level segments" and word segmentation, and determine whether the command can be statically determined.
 * Automatic release only occurs when "it can be determined and every segment hits the ALLOW rule"; any structure that cannot be statically determined will release the command
 * Downgraded to "required pop-up window, unmemorable" to avoid authorization bypass.
 *
 * Safety agreement (must be maintained):
 * - Quotation mark awareness: `&& || | ;` etc. within single/double quotes are not regarded as delimiters and will not be incorrectly segmented.
 * - Trigger conditions that cannot be determined statically ([Analysis.analyzable] = false):
 *     · Command substitution `$(...)`, backtick `` `...` `` (double quotation marks still take effect, single quotation marks do not take effect);
 *     · Subshell/grouping brackets `(` `)`, process replacement `<(` `>(` (all hit with naked `(`);
 *     · Output redirection to **absolute path** (`> /...`, `>> /...`, absolute path wrapped in quotes) - can bypass cwd and write outside the workspace;
 *     · Unclosed quotation marks.
 *   Relative redirects (falling within cwd=workspace) are considered safe. Input redirection `<` does not trigger (read risk is low).
 * - Matching by **literal first token**: `/usr/bin/node` will not be hit by the `node` rule (it is better to ask more than to put it by mistake).
 * - The environment assignment (`FOO=bar cmd`) at the beginning of the segment is skipped when fetching the program name/matching, so that `FOO=bar git ...` is still processed as `git`.
 */
object ShellCommandParser {

    /**
     * @param segments The token list of each top-level segment (quotation marks removed, word segmentation based on whitespace; tokens are not included in the redirection operator).
     * @param analyzable Whether it can be determined statically; false means it will never be automatically released/memorized, and can only be released once.
     */
    data class Analysis(
        val segments: List<List<String>>,
        val analyzable: Boolean
    )

    private const val NONE = 0
    private const val SINGLE = 1
    private const val DOUBLE = 2

    /** The environment assignment at the beginning of the paragraph is in the form of `NAME=value`. */
    private val ENV_ASSIGN = Regex("^[A-Za-z_][A-Za-z0-9_]*=.*$")

    fun analyze(command: String): Analysis {
        val segments = mutableListOf<List<String>>()
        var current = mutableListOf<String>()
        val token = StringBuilder()
        var tokenStarted = false
        var analyzable = true
        var quote = NONE
        // It is true when the previous operator is output redirection (`>`/`>>`): if the next token is an absolute path, it is determined to be undeterminable statically.
        var expectRedirectTarget = false
        var i = 0
        val n = command.length

        fun flushToken() {
            if (tokenStarted) {
                val t = token.toString()
                if (expectRedirectTarget) {
                    if (t.startsWith("/")) analyzable = false
                    expectRedirectTarget = false
                }
                current.add(t)
                token.setLength(0)
                tokenStarted = false
            }
        }
        fun flushSegment() {
            flushToken()
            if (current.isNotEmpty()) {
                segments.add(current)
                current = mutableListOf()
            }
        }

        while (i < n) {
            val c = command[i]
            when (quote) {
                SINGLE -> {
                    if (c == '\'') quote = NONE else { token.append(c); tokenStarted = true }
                    i++
                }
                DOUBLE -> {
                    when {
                        c == '"' -> { quote = NONE; tokenStarted = true; i++ }
                        // Command substitution/backticks within double quotes will still be executed → cannot be determined statically.
                        c == '`' -> { analyzable = false; token.append(c); tokenStarted = true; i++ }
                        c == '$' && i + 1 < n && command[i + 1] == '(' -> {
                            analyzable = false; token.append(c); tokenStarted = true; i++
                        }
                        else -> { token.append(c); tokenStarted = true; i++ }
                    }
                }
                else -> { // Outside quotation marks
                    when {
                        c == '\'' -> { quote = SINGLE; tokenStarted = true; i++ }
                        c == '"' -> { quote = DOUBLE; tokenStarted = true; i++ }
                        c == '\\' -> {
                            // Line continuation at the end of the line `\<newline>`: Skip the entire line; the remaining escapes take the literal value of the next character.
                            if (i + 1 < n) {
                                val nx = command[i + 1]
                                if (nx != '\n') { token.append(nx); tokenStarted = true }
                                i += 2
                            } else i++
                        }
                        // Backticks/grouping brackets/process replacement `<( >(` (all include bare `(`)→ cannot be determined statically.
                        c == '`' || c == '(' || c == ')' -> {
                            analyzable = false; token.append(c); tokenStarted = true; i++
                        }
                        // Top-level segment separator.
                        c == '\n' || c == ';' -> { flushSegment(); i++ }
                        c == '&' -> { flushSegment(); i += if (i + 1 < n && command[i + 1] == '&') 2 else 1 }
                        c == '|' -> { flushSegment(); i += if (i + 1 < n && command[i + 1] == '|') 2 else 1 }
                        // Redirection: The operator itself does not enter the token; it outputs the redirection mark and waits for the target token to determine whether it is an absolute path.
                        c == '>' -> { flushToken(); i += if (i + 1 < n && command[i + 1] == '>') 2 else 1; expectRedirectTarget = true }
                        c == '<' -> { flushToken(); i++ }
                        c.isWhitespace() -> { flushToken(); i++ }
                        else -> { token.append(c); tokenStarted = true; i++ }
                    }
                }
            }
        }
        if (quote != NONE) analyzable = false // Unclosed quotation marks: not trustworthy
        flushSegment()
        return Analysis(segments, analyzable)
    }

    /** Skip the valid token after the environment assignment at the beginning of the segment (used for program name acquisition and matching). */
    private fun effectiveTokens(tokens: List<String>): List<String> {
        var idx = 0
        while (idx < tokens.size && ENV_ASSIGN.matches(tokens[idx])) idx++
        return if (idx == 0) tokens else tokens.subList(idx, tokens.size)
    }

    /** The default memorized command prefix of this section = program name token; empty section returns null. */
    fun programPrefix(tokens: List<String>): String? = effectiveTokens(tokens).firstOrNull()

    /**
     * Known "subcommand dispatcher" program: its first non-flag parameter is the subcommand (`git pull`/`npm install`/`cargo build`).
     * For this type of program, "always allow" should be memorized together with the sub-commands to avoid just remembering `git` and then `git push`/`git reset --hard` etc.
     * released together. Non-distributor programs are still stored as a whole by program name (`cat`/`ls`, etc.).
     */
    private val SUBCOMMAND_DISPATCHERS = setOf(
        "git", "gh",
        "npm", "npx", "yarn", "pnpm", "pnpx",
        "cargo", "rustup",
        "go",
        "pip", "pip3", "poetry", "uv", "conda",
        "gradle", "mvn", "sbt",
        "docker", "kubectl", "helm",
        "adb", "fastlane",
        "brew", "apt", "apt-get", "gem", "bundle",
        "az", "aws", "gcloud", "terraform", "ansible"
    )

    data class RmInfo(
        val isRm: Boolean,
        val isRecursive: Boolean,
        val isWildcard: Boolean,
        val targetPaths: List<String>
    )

    /** Parse whether the command segment is an rm deletion operation and its parameter information (whether it is recursive, wildcarded, and the operation target path). */
    fun parseRmInfo(tokens: List<String>): RmInfo {
        val eff = effectiveTokens(tokens)
        val program = eff.firstOrNull()
        if (program != "rm" && program?.endsWith("/rm") != true) {
            return RmInfo(isRm = false, isRecursive = false, isWildcard = false, targetPaths = emptyList())
        }
        var isRecursive = false
        var isWildcard = false
        val targetPaths = mutableListOf<String>()
        var hasDoubleDash = false
        for (i in 1 until eff.size) {
            val t = eff[i]
            if (!hasDoubleDash && t == "--") {
                hasDoubleDash = true
                continue
            }
            if (!hasDoubleDash && t.startsWith("-") && t != "-") {
                if (t == "--recursive" || (!t.startsWith("--") && (t.contains('r') || t.contains('R')))) {
                    isRecursive = true
                }
                continue
            }
            if (t.contains('*') || t.contains('?')) {
                isWildcard = true
            }
            targetPaths.add(t)
        }
        return RmInfo(isRm = true, isRecursive = isRecursive, isWildcard = isWildcard, targetPaths = targetPaths)
    }

    /**
     * "Always Allow" Memorable command prefix:
     * - Fine processing of rm command: recursive/wildcard deletion cannot be memorized; fine memory for ordinary single file deletion is the complete command prefix;
     * - Non-distributor program: only program name (`cat`/`ls`), consistent with [programPrefix];
     * - Subcommand dispatcher: program name + first following non-flag subcommand (`git pull`/`git clone`/`npm install`),
     *   When the program name is followed by flag (such as `git --version`), it degenerates into only the program name. Empty segments return null.
     *
     * Matching still uses the token prefix semantics of [matches]: `git pull` hits `git pull origin main`, but does not hit `git clone`,
     * Therefore, different subcommands are memorized independently and are not linked to each other.
     */
    fun rememberablePrefix(tokens: List<String>): String? {
        val eff = effectiveTokens(tokens)
        val program = eff.firstOrNull() ?: return null
        val rmInfo = parseRmInfo(tokens)
        if (rmInfo.isRm) {
            if (rmInfo.targetPaths.isEmpty() || rmInfo.isRecursive || rmInfo.isWildcard) {
                return null
            }
            return eff.joinToString(" ")
        }
        if (program !in SUBCOMMAND_DISPATCHERS) return program
        val subcommand = eff.getOrNull(1)?.takeIf { !it.startsWith("-") } ?: return program
        return "$program $subcommand"
    }

    /** Token prefix matching: The token sequence of rule [pattern] is the prefix of the valid token sequence in this section, that is, a hit. */
    fun matches(pattern: String, segmentTokens: List<String>): Boolean {
        val patternTokens = pattern.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (patternTokens.isEmpty()) return false
        val eff = effectiveTokens(segmentTokens)
        if (eff.size < patternTokens.size) return false
        for (k in patternTokens.indices) if (eff[k] != patternTokens[k]) return false
        return true
    }
}
