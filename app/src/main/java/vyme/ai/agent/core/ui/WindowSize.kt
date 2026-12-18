package vyme.ai.agent.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Window width gear, breakpoint follows Material 3 window size class: 600dp / 840dp.
 *
 * - [COMPACT] Narrow window after mobile phone vertical screen and split screen
 * - [MEDIUM] Most tablets have vertical screens, mobile phones have horizontal screens, and folding screens can be held vertically when unfolded
 * - [EXPANDED] Tablet horizontal screen, desktop window mode - only dual columns and permanent side columns are available from this level onwards
 */
enum class WindowWidthClass { COMPACT, MEDIUM, EXPANDED }

/** Breakpoint determination. Pure function, convenient for single test to cover boundary values. */
fun windowWidthClassOf(widthDp: Int): WindowWidthClass = when {
    widthDp < 600 -> WindowWidthClass.COMPACT
    widthDp < 840 -> WindowWidthClass.MEDIUM
    else -> WindowWidthClass.EXPANDED
}

/**
 * Current window width level.
 *
 * takes `Configuration.screenWidthDp` instead of the physical screen size: in split screen/free window it gives the width of **this window**,
 * Therefore, when the window is dragged into a 1/3 narrow window on the tablet, it will automatically return to the single-column layout of [WindowWidthClass.COMPACT].
 */
@Composable
fun currentWindowWidthClass(): WindowWidthClass {
    val widthDp = LocalConfiguration.current.screenWidthDp
    return remember(widthDp) { windowWidthClassOf(widthDp) }
}

/** Whether it is a large screen (tablet landscape screen or above), the switch condition of double column layout. */
@Composable
fun isExpandedWidth(): Boolean = currentWindowWidthClass() == WindowWidthClass.EXPANDED

/** Whether it is a compact width (mobile phone vertical screen, narrow split screen, etc., < 600dp). */
@Composable
fun isCompactWidth(): Boolean = currentWindowWidthClass() == WindowWidthClass.COMPACT

object ContentWidth {
    /** Maximum text column width: If it is wider, one line of text will be too long, and scanning back and forth will be costly. */
    val readable = 800.dp

    /** Sidebar width: Keep the original size for narrow windows, and leave a little more horizontal space for the file tree on large screens. */
    val drawerCompact = 300.dp
    val drawerWide = 340.dp
}

/**
 * The upper limit of the text column width: narrowed to [ContentWidth.readable] and centered for large screens, and there are no restrictions on the other positions.
 *
 * When [Dp.Unspecified] is returned, `Modifier.widthIn(max = …)` is equivalent to no constraints, and the call point does not need to branch.
 */
@Composable
fun readableContentMaxWidth(): Dp =
    if (isExpandedWidth()) ContentWidth.readable else Dp.Unspecified

/** Sidebar width: Switch with the window gear. */
@Composable
fun drawerWidth(): Dp =
    if (currentWindowWidthClass() == WindowWidthClass.COMPACT) {
        ContentWidth.drawerCompact
    } else {
        ContentWidth.drawerWide
    }
