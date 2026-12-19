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
 * Text that "writes itself" when its content changes after the first composition.
 *
 * A first composition shows the full text at once (list scrolling must not retype titles). A later
 * change, such as the AI renaming a chat, types the new title character by character.
 */
@Composable
internal fun TypingText(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    maxLines: Int = 1,
    overflow: TextOverflow = TextOverflow.Ellipsis
) {
    var shown by remember { mutableStateOf(text) }

    LaunchedEffect(text) {
        if (text == shown) return@LaunchedEffect
        // A pure rename replaces the whole word: type it from the start. A growing title (streaming
        // or a longer rename) only types the new suffix.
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
