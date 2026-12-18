package vyme.ai.agent.feature.editor.presentation.component

import android.net.Uri
import android.view.ContextThemeWrapper
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import vyme.ai.agent.R
import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.editor.presentation.MarkdownPreviewViewModel

/**
 * Markdown preview page: Use WebView to render complete Markdown (including embedded HTML), restoring the look and feel of GitHub.
 *
 * Local file links in the preview page will be navigated in place like a browser (the Markdown target is rendered into a new preview page by [MarkdownPreviewViewModel]);
 * The return key gives priority to rewinding the WebView history and then exiting the preview when it reaches the end; external links do not jump.
 *
 * and Compose rendering in the chat area are two independent paths and do not affect each other.
 */
@Composable
internal fun MarkdownPreviewWebView(
    text: String,
    path: String,
    onExitPreview: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: MarkdownPreviewViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val bgColor = if (dark) BG_DARK else BG_LIGHT
    val exitPreview by rememberUpdatedState(onExitPreview)

    val webView = remember {
        val themedContext = ContextThemeWrapper(context, webViewThemeRes(dark))
        WebView(themedContext).apply {
            settings.javaScriptEnabled = true
            // The page only obtains resources through assetLoader and does not expose the local file system.
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.domStorageEnabled = false
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            setBackgroundColor(bgColor)
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView,
                    request: WebResourceRequest
                ): WebResourceResponse? {
                    val response = viewModel.assetLoader.shouldInterceptRequest(request.url)
                    FileLogger.v(TAG, "Preview resource request: ${request.url} -> ${if (response == null) "network" else "intercepted"}")
                    return response
                }

                override fun shouldOverrideUrlLoading(
                    view: WebView,
                    request: WebResourceRequest
                ): Boolean {
                    val url = request.url
                    // In-page anchor point (#xxx): only the fragment changes, the path is consistent with the current page, and the scroll is released to WebView
                    if (url.fragment != null && url.path == view.url?.let { Uri.parse(it).path }) return false
                    // File links pointing to the workspace are released, allowing WebView to navigate in place (Markdown is rendered into a preview page by assetLoader)
                    if (viewModel.containerPathForUrl(url) != null) return false
                    // All other links (external links, etc.) will be blocked
                    return true
                }
            }
        }
    }

    // The isLightTheme of WebView is determined by the context theme and is updated synchronously when switching to dark color to avoid color mismatch of controls such as scroll bars.
    LaunchedEffect(dark) {
        (webView.context as? ContextThemeWrapper)?.setTheme(webViewThemeRes(dark))
        webView.setBackgroundColor(bgColor)
    }

    DisposableEffect(webView) {
        onDispose { webView.destroy() }
    }

    LaunchedEffect(text, path, dark) {
        val html = viewModel.buildHtml(text, dark)
        webView.loadDataWithBaseURL(viewModel.baseUrl(path), html, "text/html", "utf-8", null)
    }

    BackHandler {
        if (webView.canGoBack()) webView.goBack() else exitPreview()
    }

    AndroidView(factory = { webView }, modifier = modifier)
}

private fun webViewThemeRes(dark: Boolean): Int =
    if (dark) R.style.Theme_Vyme_WebView_Dark else R.style.Theme_Vyme_WebView

private const val BG_DARK = 0xFF0D1117.toInt()
private const val BG_LIGHT = 0xFFFFFFFF.toInt()
private const val TAG = "MarkdownPreview"
