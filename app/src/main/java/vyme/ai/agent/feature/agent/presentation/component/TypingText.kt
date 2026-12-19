package vyme.ai.agent.feature.agent.presentation.component

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.delay

/** Total time budget for a rename animation, so long titles do not type forever. */
private const val TYPING_BUDGET_MS = 700L

/**
 * Text that "writes itself" only when a program rewrites it, such as the AI giving a chat its
 * final title.
 *
 * Every other change shows at once: a first composition, a session switch (the [sessionKey]
 * resets the shown text) and the temporary title made from the first message do not type.
 * [rewriteToken] changes only when the text must type; any other change snaps.
 */
@Composable
internal fun TypingText(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    maxLines: Int = 1,
    overflow: TextOverflow = TextOverflow.Ellipsis,
    sessionKey: Any? = null,
    rewriteToken: Any? = null
) {
    var shown by remember(sessionKey) { mutableStateOf(text) }
    var lastToken by remember(sessionKey) { mutableStateOf(rewriteToken) }

    LaunchedEffect(text, rewriteToken) {
        if (text == shown) {
            lastToken = rewriteToken
            return@LaunchedEffect
        }
        val isRewrite = rewriteToken != null && rewriteToken != lastToken
        lastToken = rewriteToken
        if (!isRewrite) {
            shown = text
            return@LaunchedEffect
        }
        // Only the new suffix types when the rewrite extends the shown title.
        if (!text.startsWith(shown)) shown = ""
        val remaining = text.length - shown.length
        if (remaining <= 0) {
            shown = text
            return@LaunchedEffect
        }
        val step = (TYPING_BUDGET_MS / remaining).coerceIn(12L, 60L)
        while (shown.length < text.length) {
            shown = text.substring(0, shown.length + 1)
            delay(step)
        }
    }

    Text(
        text = shown,
        style = style,
        color = color,
        maxLines = maxLines,
        overflow = overflow,
        modifier = modifier
    )
}
