package ai.sillygirl

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

/**
 * Switches the launcher icon by enabling exactly one of the LauncherAlias1..8
 * activity-alias components declared in AndroidManifest.xml.
 *
 * The alias component lives in the runtime package (applicationId, which may
 * carry the ".standard" suffix) while its class name stays in [ai.sillygirl.ui].
 */
object AppIconManager {

    const val VARIANT_COUNT = 8
    const val DEFAULT_VARIANT = 5

    private const val PREFS_NAME = "sillygirl_config"
    private const val KEY_VARIANT = "launcher_icon_variant"
    private const val ALIAS_CLASS_PREFIX = "ai.sillygirl.ui.LauncherAlias"

    fun selected(context: Context): Int {
        val saved = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_VARIANT, DEFAULT_VARIANT)
        return saved.coerceIn(1, VARIANT_COUNT)
    }

    fun set(context: Context, variant: Int) {
        val target = variant.coerceIn(1, VARIANT_COUNT)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putInt(KEY_VARIANT, target).apply()
        applyAliases(context, target)
    }

    /** Re-apply the saved choice, e.g. after an app update or process restart. */
    fun sync(context: Context) = applyAliases(context, selected(context))

    private fun applyAliases(context: Context, target: Int) {
        val pm = context.packageManager
        for (variant in 1..VARIANT_COUNT) {
            val component = ComponentName(context.packageName, "$ALIAS_CLASS_PREFIX$variant")
            val shouldEnable = variant == target
            if (isEnabled(pm, component) == shouldEnable) continue
            val state = if (shouldEnable) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            } else {
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            }
            try {
                pm.setComponentEnabledSetting(component, state, PackageManager.DONT_KILL_APP)
            } catch (_: IllegalArgumentException) {
                // Alias missing (e.g. downgraded install); ignore.
            }
        }
    }

    private fun isEnabled(pm: PackageManager, component: ComponentName): Boolean =
        when (pm.getComponentEnabledSetting(component)) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED -> false
            // COMPONENT_ENABLED_STATE_DEFAULT: use the manifest's android:enabled.
            else -> component.className == "$ALIAS_CLASS_PREFIX$DEFAULT_VARIANT"
        }
}
