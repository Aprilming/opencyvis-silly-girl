package ai.sillygirl

import android.app.Application
import android.content.pm.ApplicationInfo
import android.util.Log
import ai.sillygirl.remoteim.ImChannelManager
import ai.sillygirl.remoteim.ImPairingManager
import ai.sillygirl.remoteim.RemoteImControlService
import ai.sillygirl.config.ConfigRepository
import ai.sillygirl.sandbox.Sandbox
import ai.sillygirl.schedule.ScheduleManager
import ai.sillygirl.soul.SoulStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class App : Application() {

    companion object {
        private const val TAG = "SillyGirlApp"

        @Volatile
        var appContext: android.content.Context? = null

        @Volatile
        var agentService: AgentService? = null

        @Volatile
        var imChannelManager: ImChannelManager? = null

        @Volatile
        var imPairingManager: ImPairingManager? = null
    }

    override fun onCreate() {
        super.onCreate()
        appContext = applicationContext
        Sandbox.init(this)
        SoulStore.ensureExists(this)
        SoulStore.refreshCache(this)
        AppIconManager.sync(this)
        if (isDebuggableBuild()) {
            TestShellService.register()
        }

        // Start remote IM control if enabled
        val config = ConfigRepository(this)
        config.applyThemeMode()
        if (config.imRemoteEnabled) {
            try {
                RemoteImControlService.start(this)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to start RemoteImControlService in App.onCreate: ${e.message}")
            }
        }

        // Ensure default system scheduled tasks exist and active alarms are registered
        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                ScheduleManager.rescheduleAll(applicationContext)
            }.onFailure { e ->
                Log.w(TAG, "Failed to reschedule routines in App.onCreate: ${e.message}")
            }
        }
    }

    private fun isDebuggableBuild(): Boolean =
        (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
}
