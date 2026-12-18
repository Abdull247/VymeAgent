package vyme.ai.agent.feature.credentials.presentation.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import vyme.ai.agent.feature.credentials.data.CredentialRequestBridge

/**
 * Global credential pop-up host: subscribe to [CredentialRequestBridge.request], or render [CredentialPromptDialog] if it is not null.
 *
 * Hangs on the application root Composable (covering all pages), causing the command line git to trigger a pop-up window when the lack of credentials (AI Bash / interactive terminal)
 * Users can currently access the chat page/terminal page/Git page - credential detection is unified by the custom credential helper in the container.
 * has nothing to do with the page the user is on. User confirmation → [CredentialRequestBridge.respond], cancellation → [CredentialRequestBridge.cancel].
 */
@Composable
fun GlobalCredentialDialogHost(bridge: CredentialRequestBridge) {
    val request by bridge.request.collectAsStateWithLifecycle()
    request?.let { req ->
        CredentialPromptDialog(
            host = req.host,
            onConfirm = { username, token ->
                bridge.respond(req.requestId, req.host, username, token)
            },
            onDismiss = { bridge.cancel(req.requestId) }
        )
    }
}
