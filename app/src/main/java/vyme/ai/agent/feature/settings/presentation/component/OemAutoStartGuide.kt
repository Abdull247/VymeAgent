package vyme.ai.agent.feature.settings.presentation.component

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import vyme.ai.agent.core.util.FileLogger

/**
 * Manufacturer self-start management jump: Domestic ROMs (MIUI/EMUI/ColorOS/OriginOS/Flyme) prohibit application self-start by default.
 * Both background processes and foreground services will be recycled by the system. Click "Auto-Start Management" on the settings page and jump to the corresponding auto-start settings page according to the manufacturer.
 * intent will fall back to this application details page when the corresponding ROM is unavailable (the user can manually enable background running/self-starting).
 */
object OemAutoStartGuide {
    private const val TAG = "OemAutoStartGuide"

    private data class VendorEntry(val component: String, val keywords: List<String>)

    // Each manufacturer launches its own management page (package name/Activity). Use resolveActivity to verify existence before jumping.
    private val vendorEntries = listOf(
        VendorEntry(
            "com.miui.securitycenter/com.miui.permcenter.autostart.AutoStartManagementActivity",
            listOf("xiaomi", "redmi")
        ),
        VendorEntry(
            "com.huawei.systemmanager/com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
            listOf("huawei", "honor")
        ),
        VendorEntry(
            "com.coloros.safecenter/com.coloros.safecenter.permission.startup.StartupAppListActivity",
            listOf("oppo", "realme", "oneplus")
        ),
        VendorEntry(
            "com.vivo.permissionmanager/com.vivo.permissionmanager.activity.BgStartUpManagerActivity",
            listOf("vivo", "iqoo")
        ),
        VendorEntry(
            "com.meizu.safe/com.meizu.safe.permission.SmartBGActivity",
            listOf("meizu")
        )
    )

    /** Try to jump to the manufacturer's self-starting management page; if there is no match or the jump fails, it will return to the application details page. */
    fun openAutoStartSettings(context: Context) {
        val manufacturer = Build.MANUFACTURER.lowercase()
        val entry = vendorEntries.firstOrNull { vendor ->
            vendor.keywords.any { manufacturer.contains(it) }
        }
        if (entry != null && startResolved(context, entry.component)) return
        openAppDetails(context)
    }

    private fun startResolved(context: Context, component: String): Boolean {
        val (pkg, cls) = component.split("/", limit = 2)
        val intent = Intent().setComponent(ComponentName(pkg, cls))
        if (intent.resolveActivity(context.packageManager) == null) {
            FileLogger.w(TAG, "Auto-start setting page is unavailable: $component")
            return false
        }
        return runCatching { context.startActivity(intent) }
            .onFailure { FileLogger.e(TAG, "Jump to auto-start setting failed: $component", it) }
            .isSuccess
    }

    /** Jump to the system settings details page (permissions page) of this application. For permission reminder pop-up windows to be reused. */
    internal fun openAppDetails(context: Context) {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}")
        )
        runCatching { context.startActivity(intent) }
            .onFailure { FileLogger.e(TAG, "Failed to jump to application details page", it) }
    }
}