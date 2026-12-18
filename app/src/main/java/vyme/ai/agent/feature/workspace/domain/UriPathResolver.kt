package vyme.ai.agent.feature.workspace.domain

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract

/**
 * Resolve the SAF tree uri (returned by the system directory selector) to the real path of the host.
 *
 * Only supports explicit docId form of Android external storage provider:
 * - `primary:<relative path>` → `<main storage root>/<relative path>` (The main storage root is `Environment.getExternalStorageDirectory()`, it is not fixed `/storage/emulated/0` under multi-user/work profile)
 * - `<roll UUID>:<relative path>` → `/storage/<roll UUID>/<relative path>` (e.g. `XXXX-XXXX:Download`)
 *
 * Other provider-defined docIds will always return null to avoid using the opaque ID defined by the provider as the host path.
 */
object UriPathResolver {

    /** tree uri → The real directory path of the host; if it cannot be parsed, null will be returned. */
    fun toFilePath(context: Context, uri: Uri): String? {
        if (!DocumentsContract.isTreeUri(uri)) return null
        if (uri.authority != "com.android.externalstorage.documents") return null
        val primaryRoot = runCatching { Environment.getExternalStorageDirectory().absolutePath }
            .getOrDefault("/storage/emulated/0")
        return resolveDocId(DocumentsContract.getTreeDocumentId(uri), primaryRoot)
    }

    /** Pure function: externalstorage docId → host real directory path; returns null if it cannot be parsed.
     *  [primaryRoot] is the primary storage root of primary: branch mapping. It defaults to the common path of the primary user and can be injected into the test. * /
    fun resolveDocId(docId: String, primaryRoot: String = "/storage/emulated/0"): String? {
        if (docId.startsWith("primary:")) {
            val sub = docId.substringAfter("primary:", "")
            if (!isSafeSubpath(sub)) return null
            return primaryRoot.trimEnd('/') + "/" + sub.trimStart('/')
        }
        val separator = docId.indexOf(':')
        if (separator <= 0) return null
        val volume = docId.substring(0, separator)
        val sub = docId.substring(separator + 1)
        if (!volume.matches(Regex("[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}")) || !isSafeSubpath(sub)) return null
        return "/storage/$volume/" + sub.trimStart('/')
    }

    private fun isSafeSubpath(subpath: String): Boolean =
        subpath.trimStart('/').split('/').none { it == ".." }
}
