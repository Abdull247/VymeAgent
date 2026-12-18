package vyme.ai.agent.core.db

/**
 * Split the SQL script according to statements, identify comments and literals, and ensure that semicolons are not involved in segmentation.
 *
 * The old implementation is directly `split(";")`. A semicolon (such as `';base64,'`) appearing in a string literal will be truncated.
 * The entire migration failed. State machine coverage: `--` line comment, `/* */` block comment, single quote/double quote/backtick mark
 * literal (including double-write escape `''`), `[...]` identifier. Block comments do not support nesting per SQLite semantics.
 */
object SqlScriptSplitter {

    fun split(script: String): List<String> {
        val statements = mutableListOf<String>()
        val current = StringBuilder()
        var currentHasContent = false
        var i = 0
        val n = script.length
        while (i < n) {
            val c = script[i]
            when {
                c == '-' && i + 1 < n && script[i + 1] == '-' -> {
                    current.append("--")
                    i += 2
                    while (i < n && script[i] != '\n') {
                        current.append(script[i])
                        i++
                    }
                }

                c == '/' && i + 1 < n && script[i + 1] == '*' -> {
                    current.append("/*")
                    i += 2
                    while (i < n && !(script[i] == '*' && i + 1 < n && script[i + 1] == '/')) {
                        current.append(script[i])
                        i++
                    }
                    if (i < n) {
                        current.append("*/")
                        i += 2
                    }
                }

                c == '\'' || c == '"' || c == '`' -> {
                    current.append(c)
                    i++
                    while (i < n) {
                        if (script[i] == c) {
                            // Double-writing is escape (SQL’s '', ``, "") and remains in the literal
                            current.append(c)
                            i++
                            if (i < n && script[i] == c) {
                                current.append(c)
                                i++
                            } else {
                                break
                            }
                        } else {
                            current.append(script[i])
                            i++
                        }
                    }
                    currentHasContent = true
                }

                c == '[' -> {
                    current.append(c)
                    i++
                    while (i < n && script[i] != ']') {
                        current.append(script[i])
                        i++
                    }
                    if (i < n) {
                        current.append(']')
                        i++
                    }
                    currentHasContent = true
                }

                c == ';' -> {
                    if (currentHasContent) {
                        val stmt = current.toString().trim()
                        if (stmt.isNotEmpty()) statements.add(stmt)
                    }
                    current.setLength(0)
                    currentHasContent = false
                    i++
                }

                else -> {
                    current.append(c)
                    if (!c.isWhitespace()) currentHasContent = true
                    i++
                }
            }
        }
        val last = current.toString().trim()
        if (currentHasContent && last.isNotEmpty()) statements.add(last)
        return statements
    }
}