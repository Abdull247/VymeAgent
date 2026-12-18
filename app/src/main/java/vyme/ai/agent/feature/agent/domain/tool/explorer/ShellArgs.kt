package vyme.ai.agent.feature.agent.domain.tool.explorer

/**
 * Shell parameter parsing and security whitelist logic common to explorer tools (search/list).
 *
 * Models often write shell pipes like `| head -30` directly into tool args (such as `search(args="-n \"foo\" src | head -30")`).
 * Here, `|` is separated from the rg/ls parameter and parsed separately: **Only the head line number is truncated**, and all other pipeline commands are rejected.
 * Prevent arbitrary commands from being executed in the container using pipe syntax.
 */

/** Split args into tokens according to shell lexicon; if the quotation marks are not closed, null is returned. `\|`/`|` is parsed as an independent token `|`, and `|` in quotation marks is a literal. */
fun parseShellWords(input: String): List<String>? {
    val result = mutableListOf<String>()
    val current = StringBuilder()
    var quote: Char? = null
    var tokenStarted = false
    var i = 0
    while (i < input.length) {
        val c = input[i]
        when {
            quote == '\'' -> {
                if (c == '\'') quote = null else current.append(c)
                tokenStarted = true
            }
            quote == '"' -> {
                when (c) {
                    '"' -> quote = null
                    '\\' -> {
                        if (i + 1 < input.length) {
                            i++
                            current.append(input[i])
                        } else {
                            current.append(c)
                        }
                    }
                    else -> current.append(c)
                }
                tokenStarted = true
            }
            c.isWhitespace() -> {
                if (tokenStarted) {
                    result.add(current.toString())
                    current.clear()
                    tokenStarted = false
                }
            }
            c == '\'' || c == '"' -> {
                quote = c
                tokenStarted = true
            }
            c == '\\' -> {
                if (i + 1 < input.length) {
                    i++
                    current.append(input[i])
                } else {
                    current.append(c)
                }
                tokenStarted = true
            }
            else -> {
                current.append(c)
                tokenStarted = true
            }
        }
        i++
    }
    if (quote != null) return null
    if (tokenStarted) result.add(current.toString())
    return result
}

/**
 * Split the tokens into independent `|` (tokens before the pipeline, pipeline segment list).
 * No pipeline returns (tokens, empty list); `|` returns null if there are no parameters before it.
 * belongs to the token itself and will not trigger splitting.
 */
fun splitPipes(tokens: List<String>): Pair<List<String>, List<List<String>>>? {
    val pipeIndex = tokens.indexOf("|")
    if (pipeIndex < 0) return tokens to emptyList()
    val headTokens = tokens.subList(0, pipeIndex)
    if (headTokens.isEmpty()) return null
    val segments = mutableListOf<List<String>>()
    var i = pipeIndex
    while (i < tokens.size) {
        if (tokens[i] != "|") return null
        i++
        val segStart = i
        while (i < tokens.size && tokens[i] != "|") i++
        segments += tokens.subList(segStart, i)
    }
    return headTokens to segments
}

/**
 * head pipeline segment whitelist: only `head` (default 10 lines), `head -N`, `head -n N`, N must be purely numeric.
 * Returns the number of lines allowed to be output in this section; if the command is not head, or has other parameters (including `;`, redirection, `head -c`, etc.), null is returned.
 */
fun headLinesOf(seg: List<String>): Int? = when {
    seg.isEmpty() -> null
    seg[0] != "head" -> null
    seg.size == 1 -> 10
    seg.size == 2 -> {
        val n = seg[1]
        if (n.length > 1 && n[0] == '-' && n.drop(1).all(Char::isDigit)) n.drop(1).toInt() else null
    }
    seg.size == 3 && seg[1] == "-n" -> {
        val n = seg[2]
        if (n.isNotEmpty() && n.all(Char::isDigit)) n.toInt() else null
    }
    else -> null
}

/**
 * Assemble the rg search command passed to the container: basic parameters + all parameter tokens (escaped single quotes, `~/` expanded to [home]),
 * If there is a pipeline, the `| head ...` segment that has been verified by the whitelist will be appended as is. Returns null when the pipeline segment contains non-head commands/illegal parameters.
 *
 * [home] is the home of the command execution environment (local PRoot container is /root, remote SSH is the remote user home),
 * is used to expand `~/` parameter - the shell will not automatically expand `~` after quote, so it is explicitly expanded when constructing the command.
 */
fun buildSearchCommand(tokens: List<String>, home: String = "/root"): String? {
    val (rgTokens, pipeSegments) = splitPipes(tokens) ?: return null
    val args = mutableListOf(
        "rg",
        "--line-number",
        "--no-heading",
        "--with-filename",
        "--color",
        "never"
    )
    args.addAll(rgTokens.map { shellQuote(expandTilde(it, home)) })
    var command = args.joinToString(" ")
    for (seg in pipeSegments) {
        if (headLinesOf(seg) == null) return null
        command += " | " + seg.joinToString(" ")
    }
    return command
}

/** Expand the path parameters starting with `~`/`~/` into the [home] path to prevent the shell from not expanding `~` after being wrapped in single quotes. */
fun expandTilde(arg: String, home: String = "/root"): String =
    when {
        arg == "~" -> home
        arg.startsWith("~/") -> home.trimEnd('/') + arg.removePrefix("~")
        else -> arg
    }

/** Wrapped in single quotes, shell commands are safe. */
fun shellQuote(value: String): String {
    return "'" + value.replace("'", "'\"'\"'") + "'"
}
