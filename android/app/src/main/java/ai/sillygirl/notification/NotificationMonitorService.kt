package ai.sillygirl.notification

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import ai.sillygirl.config.ConfigRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/**
 * Listens for posted Android notifications and routes eligible ones to
 * [NotificationTriage] for lightweight LLM evaluation and Remote IM forwarding.
 */
class NotificationMonitorService : NotificationListenerService() {

    companion object {
        private const val TAG = "NotificationMonitorSvc"
        private const val DEDUP_WINDOW_MS = 60_000L
        private const val MAX_DEDUP_ENTRIES = 128

        fun isNotificationAccessGranted(context: Context): Boolean {
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners",
            ) ?: return false
            val component = ComponentName(context, NotificationMonitorService::class.java)
            val flat = component.flattenToString()
            val shortFlat = component.flattenToShortString()
            return enabled.split(':').any { it == flat || it == shortFlat }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val eventQueue = Channel<NotificationEvent>(
        capacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    private val recentSignatures = LinkedHashMap<String, Long>(32, 0.75f, true)

    override fun onCreate() {
        super.onCreate()
        scope.launch {
            for (event in eventQueue) {
                try {
                    NotificationTriage.evaluateAndNotify(applicationContext, event)
                } catch (e: Exception) {
                    Log.e(TAG, "Error processing notification from ${event.packageName}", e)
                }
            }
        }
    }

    override fun onDestroy() {
        eventQueue.close()
        scope.cancel()
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val statusBarNotification = sbn ?: return
        val pkg = statusBarNotification.packageName ?: return

        val config = ConfigRepository(applicationContext)
        if (!config.notificationListenerEnabled) return

        if (!NotificationTriage.shouldMonitorPackage(
                packageName = pkg,
                ownPackageName = packageName,
                scope = config.notificationListenerScope,
                selectedPackages = config.notificationListenerPackages,
            )
        ) {
            return
        }

        val notification = statusBarNotification.notification ?: return
        if ((notification.flags and Notification.FLAG_ONGOING_EVENT) != 0) return
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val extras = notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()

        val body = if (bigText.length > text.length) bigText else text
        if (title.isBlank() && body.isBlank()) return

        val now = System.currentTimeMillis()
        if (isDuplicate(pkg, title, body, now)) return

        val appName = resolveAppName(pkg)
        val event = NotificationEvent(
            packageName = pkg,
            appName = appName,
            title = title,
            text = body,
            subText = subText,
            postTime = statusBarNotification.postTime,
        )
        eventQueue.trySend(event)
    }

    private fun resolveAppName(pkg: String): String {
        return try {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString().ifBlank { pkg }
        } catch (_: Exception) {
            pkg
        }
    }

    @Synchronized
    private fun isDuplicate(pkg: String, title: String, body: String, now: Long): Boolean {
        val signature = "$pkg|$title|$body"
        val prev = recentSignatures[signature]
        if (prev != null && now - prev < DEDUP_WINDOW_MS) {
            return true
        }
        recentSignatures[signature] = now
        if (recentSignatures.size > MAX_DEDUP_ENTRIES) {
            val iterator = recentSignatures.entries.iterator()
            while (iterator.hasNext() && recentSignatures.size > MAX_DEDUP_ENTRIES) {
                iterator.next()
                iterator.remove()
            }
        }
        return false
    }
}
