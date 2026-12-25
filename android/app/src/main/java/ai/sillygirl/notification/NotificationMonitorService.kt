package ai.sillygirl.notification

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import ai.sillygirl.config.ConfigRepository
import ai.sillygirl.webremote.WebNotificationEntry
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

        @Volatile
        var instance: NotificationMonitorService? = null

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

        /**
         * Whether a status bar notification is safe for the web remote panel to
         * dismiss: clearable, not ongoing, not a group summary and not FLAG_NO_CLEAR.
         */
        internal fun isClearableNotification(
            sbnClearable: Boolean,
            sbnOngoing: Boolean,
            flags: Int,
        ): Boolean {
            if (!sbnClearable || sbnOngoing) return false
            if ((flags and Notification.FLAG_GROUP_SUMMARY) != 0) return false
            if ((flags and Notification.FLAG_NO_CLEAR) != 0) return false
            if ((flags and Notification.FLAG_ONGOING_EVENT) != 0) return false
            return true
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

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
    }

    override fun onListenerDisconnected() {
        if (instance === this) {
            instance = null
        }
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        eventQueue.close()
        scope.cancel()
        super.onDestroy()
    }

    /** Current active notifications, newest first, for the web remote panel. */
    fun listActiveNotifications(): List<WebNotificationEntry> {
        val entries = ArrayList<WebNotificationEntry>()
        try {
            val active = activeNotifications ?: emptyArray()
            for (sbn in active) {
                try {
                    val notification = sbn.notification ?: continue
                    if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) continue
                    val extras = notification.extras
                    val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
                    val text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
                    val bigText = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
                    val subText = extras?.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()
                    var body = if (bigText.length > text.length) bigText else text
                    if (title.isBlank() && body.isBlank()) {
                        body = notification.tickerText?.toString()?.trim().orEmpty()
                    }
                    if (title.isBlank() && body.isBlank() && subText.isBlank()) continue
                    val pkg = sbn.packageName ?: ""
                    entries.add(
                        WebNotificationEntry(
                            key = sbn.key ?: "",
                            packageName = pkg,
                            appName = resolveAppName(pkg),
                            title = title,
                            text = body,
                            subText = subText,
                            postTime = sbn.postTime,
                            isClearable = sbn.isClearable,
                            isOngoing = sbn.isOngoing,
                        )
                    )
                } catch (_: Exception) {
                    // Skip a malformed notification and keep listing the rest.
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to list active notifications: ${e.message}")
        }
        return entries.sortedByDescending { it.postTime }
    }

    /** Dismiss the given active clearable notifications; returns how many were requested. */
    fun dismissNotifications(keys: List<String>): Int {
        val unique = keys.filter { it.isNotBlank() }.toSet()
        if (unique.isEmpty()) return 0
        return try {
            val active = activeNotifications ?: emptyArray()
            var count = 0
            for (sbn in active) {
                try {
                    val key = sbn.key ?: continue
                    if (key !in unique) continue
                    val notification = sbn.notification ?: continue
                    if (!isClearableNotification(sbn.isClearable, sbn.isOngoing, notification.flags)) continue
                    cancelNotification(key)
                    count++
                } catch (_: Exception) {
                }
            }
            count
        } catch (e: Exception) {
            Log.w(TAG, "Failed to dismiss notifications: ${e.message}")
            0
        }
    }

    /** Cancel every active clearable non-ongoing notification; returns how many were requested. */
    fun clearAllClearableNotifications(): Int {
        return try {
            val active = activeNotifications ?: emptyArray()
            var count = 0
            for (sbn in active) {
                try {
                    val notification = sbn.notification ?: continue
                    if (!isClearableNotification(sbn.isClearable, sbn.isOngoing, notification.flags)) continue
                    val key = sbn.key ?: continue
                    cancelNotification(key)
                    count++
                } catch (_: Exception) {
                }
            }
            count
        } catch (e: Exception) {
            Log.w(TAG, "Failed to clear notifications: ${e.message}")
            0
        }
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
