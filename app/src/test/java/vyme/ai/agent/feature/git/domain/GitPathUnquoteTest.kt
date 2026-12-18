package vyme.ai.agent.feature.git.domain

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Restore quoted paths in git output ([unquoteGitPath]).
 *
 * The focus is on multi-byte restoration of octal escape: git outputs `\344\270\255` byte by byte, and if you `toChar()` segment by segment, you will get
 * Three Latin-1 characters (the reason why the Chinese directory name on the Git page is garbled) must be converted into a byte sequence and then decoded as a whole according to UTF-8.
 */
class GitPathUnquoteTest {

    @Test
    fun plainPath_returnedAsIs() {
        assertEquals("src/Main.kt", unquoteGitPath("src/Main.kt"))
        assertEquals("\u4e2d\u6587\u76ee\u5f55/\u6587\u4ef6.txt", unquoteGitPath("\u4e2d\u6587\u76ee\u5f55/\u6587\u4ef6.txt"))
    }

    @Test
    fun quotedPath_withSpace() {
        assertEquals("c d.txt", unquoteGitPath("\"c d.txt\""))
    }

    @Test
    fun quotedPath_escapedQuoteAndBackslash() {
        assertEquals("a\"b.txt", unquoteGitPath("\"a\\\"b.txt\""))
        assertEquals("a\\b.txt", unquoteGitPath("\"a\\\\b.txt\""))
    }

    @Test
    fun quotedPath_controlCharEscapes() {
        assertEquals("a\tb.txt", unquoteGitPath("\"a\\tb.txt\""))
        assertEquals("a\nb.txt", unquoteGitPath("\"a\\nb.txt\""))
        assertEquals("a\u0001b.txt", unquoteGitPath("\"a\\001b.txt\""))
    }

    @Test
    fun quotedPath_octalUtf8_decodedAsWholeSequence() {
        assertEquals("\u4e2d\u6587", unquoteGitPath("\"\\344\\270\\255\\346\\226\\207\""))
        assertEquals(
            "\u4e2d\u6587\u76ee\u5f55/\u6587\u4ef6.txt",
            unquoteGitPath("\"\\344\\270\\255\\346\\226\\207\\347\\233\\256\\345\\275\\225/\\346\\226\\207\\344\\273\\266.txt\"")
        )
    }

    @Test
    fun quotedPath_octalMixedWithAscii() {
        assertEquals("\u4e2d \u6587.txt", unquoteGitPath("\"\\344\\270\\255 \\346\\226\\207.txt\""))
        assertEquals("\u4e2d\u6587\u0001\u540d.txt", unquoteGitPath("\"\u4e2d\u6587\\001\u540d.txt\""))
    }
}
