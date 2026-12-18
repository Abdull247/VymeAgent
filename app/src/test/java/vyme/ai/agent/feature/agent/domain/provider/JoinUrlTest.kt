package vyme.ai.agent.feature.agent.domain.provider

import org.junit.Assert.assertEquals
import org.junit.Test

class JoinUrlTest {

    /** base has a slash at the end: remove it before splicing to avoid double slashes. */
    @Test
    fun baseTrailingSlash_trimmed() {
        assertEquals(
            "https://api.openai.com/v1/chat/completions",
            joinUrl("https://api.openai.com/v1/", "chat/completions")
        )
    }

    /** The end of base and the beginning of path are the same version segment (v1): only one copy is left after deduplication. */
    @Test
    fun duplicateVersionSegment_deduplicated() {
        assertEquals(
            "https://api.openai.com/v1/chat/completions",
            joinUrl("https://api.openai.com/v1", "v1/chat/completions")
        )
    }

    /** The end of base is v1beta and the path also starts with v1beta: the same deduplication occurs. */
    @Test
    fun duplicateV1betaSegment_deduplicated() {
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.0-flash:generateContent",
            joinUrl(
                "https://generativelanguage.googleapis.com/v1beta",
                "v1beta/models/gemini-2.0-flash:generateContent"
            )
        )
    }

    /** The end of base is the version segment, and path also starts with the version segment and is different: the base version shall prevail, and the path version segment shall be discarded. */
    @Test
    fun baseVersionWins_pathVersionDropped() {
        assertEquals(
            "https://open.bigmodel.cn/api/paas/v4/chat/completions",
            joinUrl("https://open.bigmodel.cn/api/paas/v4", "v1/chat/completions")
        )
    }

    /** base is v2 and path is v1: The base version still prevails. */
    @Test
    fun baseV2Wins_pathV1Dropped() {
        assertEquals(
            "https://host/v2/models",
            joinUrl("https://host/v2", "v1/models")
        )
    }

    /** path has only version segment and no subsequent path: return base itself. */
    @Test
    fun versionOnlyPath_returnsBase() {
        assertEquals(
            "https://host/v2",
            joinUrl("https://host/v2", "v1")
        )
    }

    /** base without version segment: ordinary splicing. */
    @Test
    fun plainJoin_pathAppended() {
        assertEquals(
            "https://api.deepseek.com/v1/chat/completions",
            joinUrl("https://api.deepseek.com", "v1/chat/completions")
        )
    }

    /** host root path base (no subpath): direct splicing. */
    @Test
    fun hostOnlyBase_pathAppended() {
        assertEquals(
            "https://host/v1/chat",
            joinUrl("https://host", "v1/chat")
        )
    }

    /** path leading slash: remove it before splicing to avoid double slashes. */
    @Test
    fun pathLeadingSlash_trimmed() {
        assertEquals(
            "https://host/v1/chat",
            joinUrl("https://host", "/v1/chat")
        )
    }

    /** Base leading and trailing blanks: removed before splicing. */
    @Test
    fun baseWhitespace_trimmed() {
        assertEquals(
            "https://host/v1/chat/completions",
            joinUrl(" https://host/v1 ", "v1/chat/completions")
        )
    }

    /** Version segment deduplication ignores case and retains the original writing of base. */
    @Test
    fun duplicateSegment_ignoreCaseKeepsBaseCase() {
        assertEquals(
            "https://host/V1/chat",
            joinUrl("https://host/V1", "v1/chat")
        )
    }
}