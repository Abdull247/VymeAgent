package vyme.ai.agent.feature.terminal.presentation.component

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import vyme.ai.agent.core.util.FileLogger
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient
import kotlin.math.roundToInt

/**
 * Virtual modifier key states driven by extra key rows (Esc/Ctrl/Alt, etc.).
 *
 * [TerminalView] will call back `readControlKey()` when distributing keys/characters, etc. to read these flags,
 * thus supports Ctrl/Alt combinations (such as Ctrl-C) that are not available on mobile phone soft keyboards.
 *
 * The logo is carried by Compose observable state: the additional key row renders the "pressed" highlight accordingly, allowing the user to see whether the current
 * comes with Ctrl/Alt preset. Reading and writing all occur in the UI thread (key distribution, clicks, and consumption are all in the main thread), so it is safe.
 */
class TerminalKeyModifiers {
    var ctrl by mutableStateOf(false)
    var alt by mutableStateOf(false)
    var shift by mutableStateOf(false)
    var fn by mutableStateOf(false)

    /** One-time modifier keys: Automatically reset after sending a character (close to the intuition of a physical keyboard and click to use). */
    fun consume() {
        ctrl = false
        alt = false
        shift = false
        fn = false
    }
}

/**
 * [TerminalSessionClient]: Called back when the session generates output/title/end events. The main responsibility of
 * is to transfer screen refresh to [TerminalView] and connect to the system clipboard.
 */
class AppTerminalSessionClient(
    private val context: Context,
    private val viewProvider: () -> TerminalView?,
    private val onFinished: (TerminalSession) -> Unit,
    var cursorStyle: Int = 0
) : TerminalSessionClient {

    private companion object { const val TAG = "TerminalSession" }

    override fun onTextChanged(changedSession: TerminalSession) {
        viewProvider()?.onScreenUpdated()
    }

    override fun onTitleChanged(changedSession: TerminalSession) { /* Do not display title yet */ }

    override fun onSessionFinished(finishedSession: TerminalSession) {
        onFinished(finishedSession)
    }

    override fun onCopyTextToClipboard(session: TerminalSession, text: String?) {
        if (text.isNullOrEmpty()) return
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("terminal", text))
    }

    override fun onPasteTextFromClipboard(session: TerminalSession?) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val text = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString() ?: return
        if (text.isNotEmpty()) {
            val bytes = text.toByteArray(Charsets.UTF_8)
            session?.write(bytes, 0, bytes.size)
        }
    }

    override fun onBell(session: TerminalSession) { /* ignore ring */ }
    override fun onColorsChanged(session: TerminalSession) { viewProvider()?.onScreenUpdated() }
    override fun onTerminalCursorStateChange(state: Boolean) {}
    override fun getTerminalCursorStyle(): Int? = cursorStyle

    override fun logError(tag: String?, message: String?) { FileLogger.e(tag ?: TAG, message ?: "") }
    override fun logWarn(tag: String?, message: String?) { FileLogger.w(tag ?: TAG, message ?: "") }
    override fun logInfo(tag: String?, message: String?) { FileLogger.i(tag ?: TAG, message ?: "") }
    override fun logDebug(tag: String?, message: String?) { FileLogger.d(tag ?: TAG, message ?: "") }
    override fun logVerbose(tag: String?, message: String?) { FileLogger.d(tag ?: TAG, message ?: "") }
    override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) {
        FileLogger.e(tag ?: TAG, message ?: "", e)
    }
    override fun logStackTrace(tag: String?, e: Exception?) { FileLogger.e(tag ?: TAG, "", e) }
}

/**
 * [TerminalViewClient]: Input/gesture/zoom callbacks for the view layer.
 * Implemented with sensible defaults and handed virtual modifier keys like Ctrl/Alt to [TerminalKeyModifiers].
 */
class AppTerminalViewClient(
    private val context: Context,
    private val viewProvider: () -> TerminalView?,
    private val modifiers: TerminalKeyModifiers,
    private val currentFontSizeSp: () -> Int,
    private val onFontSizeCommit: (Int) -> Unit
) : TerminalViewClient {

    private companion object {
        const val TAG = "TerminalView"
        const val MIN_FONT_SP = 5
        const val MAX_FONT_SP = 22
    }

    private var baseFontSizeSp = 0
    private var accumulatedScale = 1f
    private var lastFontSizeSp = 0

    override fun onScaleBegin() {
        baseFontSizeSp = currentFontSizeSp()
        accumulatedScale = 1f
        lastFontSizeSp = baseFontSizeSp
    }

    // Pinch: Accumulate the incremental multiple to obtain the target font size (clamped at 10–22), and return the equivalent preview zoom multiple to the view for canvas scaling.
    // The font size is not changed here, nor is the PTY resized (to avoid sending SIGWINCH to the shell continuously, causing content confusion),
    // The gesture ends in onScaleEnd by resizing the final font size once.
    override fun onScale(scale: Float): Float {
        accumulatedScale *= scale
        val target = (baseFontSizeSp * accumulatedScale).roundToInt().coerceIn(MIN_FONT_SP, MAX_FONT_SP)
        lastFontSizeSp = target
        return if (baseFontSizeSp > 0) target.toFloat() / baseFontSizeSp else 1f
    }

    override fun onScaleEnd() {
        if (lastFontSizeSp != baseFontSizeSp) onFontSizeCommit(lastFontSizeSp)
    }

    override fun onSingleTapUp(e: MotionEvent?) {
        val view = viewProvider() ?: return
        view.requestFocus()
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
    }

    override fun shouldBackButtonBeMappedToEscape(): Boolean = false
    // Return false → Use InputType.TYPE_NULL for the input box (Termux upstream default). In this way, most input methods such as Gboard will
    // The direction keys/backspace, etc. are sent as real KeyEvents, so that TerminalView can be mapped into a cursor movement sequence; if true is returned, go
    // In "Character Input" mode (VISIBLE_PASSWORD), the arrow keys will be used by the input method as internal cursor movement and will never reach the terminal.
    override fun shouldEnforceCharBasedInput(): Boolean = false
    override fun shouldUseCtrlSpaceWorkaround(): Boolean = false
    override fun isTerminalViewSelected(): Boolean = true
    override fun copyModeChanged(copyMode: Boolean) {}

    override fun onKeyDown(keyCode: Int, e: KeyEvent?, session: TerminalSession?): Boolean = false
    override fun onKeyUp(keyCode: Int, e: KeyEvent?): Boolean = false
    override fun onLongPress(event: MotionEvent?): Boolean = false

    override fun readControlKey(): Boolean = modifiers.ctrl
    override fun readAltKey(): Boolean = modifiers.alt
    override fun readShiftKey(): Boolean = modifiers.shift
    override fun readFnKey(): Boolean = modifiers.fn

    override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession?): Boolean {
        // Character has been sent, reset one-time modifier key
        modifiers.consume()
        return false
    }

    override fun onEmulatorSet() {}

    override fun logError(tag: String?, message: String?) { FileLogger.e(tag ?: TAG, message ?: "") }
    override fun logWarn(tag: String?, message: String?) { FileLogger.w(tag ?: TAG, message ?: "") }
    override fun logInfo(tag: String?, message: String?) { FileLogger.i(tag ?: TAG, message ?: "") }
    override fun logDebug(tag: String?, message: String?) { FileLogger.d(tag ?: TAG, message ?: "") }
    override fun logVerbose(tag: String?, message: String?) { FileLogger.d(tag ?: TAG, message ?: "") }
    override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) {
        FileLogger.e(tag ?: TAG, message ?: "", e)
    }
    override fun logStackTrace(tag: String?, e: Exception?) { FileLogger.e(tag ?: TAG, "", e) }
}
