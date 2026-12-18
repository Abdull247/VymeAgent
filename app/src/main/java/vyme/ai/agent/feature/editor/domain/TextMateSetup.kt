package vyme.ai.agent.feature.editor.domain

import android.content.Context
import io.github.rosemoe.sora.lang.analysis.AsyncIncrementalAnalyzeManager
import io.github.rosemoe.sora.langs.textmate.registry.FileProviderRegistry
import io.github.rosemoe.sora.langs.textmate.registry.GrammarRegistry
import io.github.rosemoe.sora.langs.textmate.registry.ThemeRegistry
import io.github.rosemoe.sora.langs.textmate.registry.model.ThemeModel
import io.github.rosemoe.sora.langs.textmate.registry.provider.AssetsFileResolver
import org.eclipse.tm4e.core.registry.IThemeSource

/**
 * One-time initialization of TextMate syntax and themes.
 *
 * The grammar package is nearly 1 MB in size. [GrammarRegistry.loadGrammars] will be fully parsed and must be called in the IO thread.
 * Cannot put Application.onCreate or the main thread, otherwise it will slow down the cold start/stuck in the first frame.
 */
object TextMateSetup {

    const val THEME_DARK = "dark_plus"
    const val THEME_LIGHT = "light_plus"

    @Volatile
    private var initialized = false

    /** Idempotent: It will be called every time the editor page is opened, only the first time it is actually loaded. */
    fun ensureInitialized(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            // TextMate analysis runs sequentially from the first line to the last line (the status of each line depends on the previous line), and it takes several seconds to complete a large file.
            // After turning on this switch, the obtained coloring will be pushed to the editor every 1000 lines analyzed, and the first screen does not need to wait for the full text analysis to end.
            AsyncIncrementalAnalyzeManager.setUpdateStylesDuringAnalysis(true)
            FileProviderRegistry.getInstance()
                .addFileProvider(AssetsFileResolver(context.applicationContext.assets))
            loadThemes()
            GrammarRegistry.getInstance().loadGrammars(ASSET_LANGUAGES)
            initialized = true
        }
    }

    private fun loadThemes() {
        val registry = ThemeRegistry.getInstance()
        listOf(THEME_DARK to true, THEME_LIGHT to false).forEach { (name, dark) ->
            val path = "textmate/$name.json"
            val source = IThemeSource.fromInputStream(
                FileProviderRegistry.getInstance().tryGetInputStream(path),
                path,
                null
            )
            registry.loadTheme(ThemeModel(source, name).apply { isDark = dark })
        }
    }

    /** Switching the current grammar theme must be consistent with the Compose theme, otherwise the token color matching and background will not match. */
    fun applyTheme(dark: Boolean) {
        ThemeRegistry.getInstance().setTheme(if (dark) THEME_DARK else THEME_LIGHT)
    }

    /**
     * Gives TextMate scopeName, which only covers the actual packaged syntax in assets/textmate/languages.json.
     * Return null to indicate no highlighting and display as plain text.
     *
     * Must be called after [ensureInitialized]: extension mapping and languages.json are two independent lists,
     * Unpackaged syntax should be blocked here - TextMateLanguage.create throws IllegalArgumentException for unregistered scope.
     * will crash directly on the editor structure.
     */
    fun scopeNameFor(path: String): String? {
        val fileName = path.substringAfterLast('/')
        val scope = scopeByExtension(fileName.substringAfterLast('.', "").lowercase()) ?: return null
        return scope.takeIf { GrammarRegistry.getInstance().findGrammar(it) != null }
    }

    private fun scopeByExtension(ext: String): String? = when (ext) {
        "kt", "kts" -> "source.kotlin"
        "java" -> "source.java"
        "py", "pyw", "pyi" -> "source.python"
        "js", "mjs", "cjs", "jsx" -> "source.js"
        "ts", "mts", "cts" -> "source.ts"
        "tsx" -> "source.tsx"
        "json" -> "source.json"
        "jsonc", "json5" -> "source.json.comments"
        "yaml", "yml" -> "source.yaml"
        "sh", "bash", "zsh", "ksh", "bashrc", "zshrc", "profile" -> "source.shell"
        "go" -> "source.go"
        "rs" -> "source.rust"
        "c", "h" -> "source.c"
        "cpp", "cc", "cxx", "hpp", "hh", "hxx" -> "source.cpp"
        "css" -> "source.css"
        "php" -> "source.php"
        "lua" -> "source.lua"
        "xml" -> "text.xml"
        "html", "htm" -> "text.html.basic"
        "md", "markdown" -> "text.html.markdown"
        else -> null
    }

    private const val ASSET_LANGUAGES = "textmate/languages.json"
}
