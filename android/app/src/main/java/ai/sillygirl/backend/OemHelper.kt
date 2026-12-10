package ai.sillygirl.backend

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

object OemHelper {

    val manufacturer: String get() = Build.MANUFACTURER ?: ""

    fun isMiui(mfr: String = manufacturer): Boolean =
        mfr.equals("Xiaomi", ignoreCase = true) || mfr.equals("Redmi", ignoreCase = true)

    fun isColorOS(mfr: String = manufacturer): Boolean =
        mfr.equals("OPPO", ignoreCase = true) ||
        mfr.equals("OnePlus", ignoreCase = true) ||
        mfr.equals("realme", ignoreCase = true)

    fun isOriginOS(mfr: String = manufacturer): Boolean =
        mfr.equals("vivo", ignoreCase = true)

    fun isSamsung(mfr: String = manufacturer): Boolean =
        mfr.equals("samsung", ignoreCase = true)

    fun isHuawei(mfr: String = manufacturer): Boolean =
        mfr.equals("HUAWEI", ignoreCase = true) || mfr.equals("HONOR", ignoreCase = true)

    fun isMeizu(mfr: String = manufacturer): Boolean =
        mfr.equals("Meizu", ignoreCase = true)

    fun supportsRemoteInput(): Boolean = !isMiui()

    fun getAboutPhoneIntent(): String? = when {
        isMiui() -> "android.settings.DEVICE_INFO_SETTINGS"
        else -> null
    }

    /**
     * Candidate (package, class) pairs for OEM auto-start / app-launch management screens,
     * ordered from most specific to fallback.
     */
    fun getAutoStartComponentCandidates(mfr: String = manufacturer): List<Pair<String, String>> = when {
        isMiui(mfr) -> listOf(
            "com.miui.securitycenter" to "com.miui.permcenter.autostart.AutoStartManagementActivity",
        )
        isColorOS(mfr) -> listOf(
            "com.coloros.safecenter" to "com.coloros.safecenter.permission.startup.StartupAppListActivity",
            "com.coloros.safecenter" to "com.coloros.safecenter.startupapp.StartupAppListActivity",
            "com.oppo.safe" to "com.oppo.safe.permission.startup.StartupAppListActivity",
            "com.oplus.safecenter" to "com.oplus.safecenter.permission.startup.StartupAppListActivity",
        )
        isOriginOS(mfr) -> listOf(
            "com.iqoo.secure" to "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity",
            "com.vivo.permissionmanager" to "com.vivo.permissionmanager.activity.BgStartUpManagerActivity",
            "com.iqoo.secure" to "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager",
        )
        isHuawei(mfr) -> listOf(
            "com.huawei.systemmanager" to "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
            "com.huawei.systemmanager" to "com.huawei.systemmanager.optimize.process.ProtectActivity",
            "com.huawei.systemmanager" to "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity",
            "com.hihonor.systemmanager" to "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
        )
        isSamsung(mfr) -> listOf(
            "com.samsung.android.lool" to "com.samsung.android.sm.battery.ui.BatteryActivity",
            "com.samsung.android.lool" to "com.samsung.android.sm.ui.battery.BatteryActivity",
            "com.samsung.android.sm" to "com.samsung.android.sm.ui.battery.BatteryActivity",
        )
        isMeizu(mfr) -> listOf(
            "com.meizu.safe" to "com.meizu.safe.permission.SmartBGActivity",
        )
        else -> emptyList()
    }

    /**
     * Opens the OEM auto-start management screen if available, falling back to
     * this app's standard App Info settings page.
     *
     * @return true if an OEM-specific screen was launched, false if fell back to App Info.
     */
    fun openAutoStartSettings(context: Context): Boolean {
        val pm = context.packageManager
        for ((pkg, cls) in getAutoStartComponentCandidates()) {
            val intent = Intent().apply {
                component = ComponentName(pkg, cls)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (pm.resolveActivity(intent, 0) != null) {
                try {
                    context.startActivity(intent)
                    return true
                } catch (_: Exception) {
                    // Try next candidate
                }
            }
        }
        val fallback = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null),
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(fallback)
        return false
    }
}
