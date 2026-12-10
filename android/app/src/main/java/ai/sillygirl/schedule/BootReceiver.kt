package ai.sillygirl.schedule

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
import ai.sillygirl.AgentService
import ai.sillygirl.config.ConfigRepository
import ai.sillygirl.remoteim.RemoteImControlService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class BootReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "BootReceiver"
        const val ACTION_QUICKBOOT_POWERON = "android.intent.action.QUICKBOOT_POWERON"
        const val ACTION_HTC_QUICKBOOT_POWERON = "com.htc.intent.action.QUICKBOOT_POWERON"

        private val BOOT_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            ACTION_QUICKBOOT_POWERON,
            ACTION_HTC_QUICKBOOT_POWERON,
        )

        fun isBootAction(action: String?): Boolean = action != null && action in BOOT_ACTIONS

        internal fun startServicesIfEnabled(
            config: ConfigRepository,
            startAgentService: () -> Unit,
            startRemoteImService: () -> Unit,
        ): Boolean {
            if (!config.autoStartOnBoot) return false
            try {
                startAgentService()
            } catch (e: Exception) {
                Log.w(TAG, "Failed to auto-start AgentService on boot: ${e.message}")
            }
            if (config.imRemoteEnabled) {
                try {
                    startRemoteImService()
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to auto-start RemoteImControlService on boot: ${e.message}")
                }
            }
            return true
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (!isBootAction(intent.action)) return
        Log.i(TAG, "Boot completed (${intent.action}), rescheduling routines")

        val config = ConfigRepository(context)
        if (startServicesIfEnabled(
                config = config,
                startAgentService = {
                    ContextCompat.startForegroundService(
                        context,
                        Intent(context, AgentService::class.java),
                    )
                },
                startRemoteImService = {
                    RemoteImControlService.start(context)
                },
            )
        ) {
            Log.i(TAG, "Auto-start on boot enabled; started background services")
        }

        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                ScheduleManager.rescheduleAll(context)
            } finally {
                pending.finish()
            }
        }
    }
}
