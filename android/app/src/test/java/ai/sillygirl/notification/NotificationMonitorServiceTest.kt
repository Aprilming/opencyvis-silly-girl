package ai.sillygirl.notification

import android.app.Notification
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationMonitorServiceTest {

    @Test
    fun `isClearableNotification only accepts normal clearable notifications`() {
        assertTrue(
            NotificationMonitorService.isClearableNotification(
                sbnClearable = true,
                sbnOngoing = false,
                flags = 0,
            )
        )
        assertTrue(
            NotificationMonitorService.isClearableNotification(
                sbnClearable = true,
                sbnOngoing = false,
                flags = Notification.FLAG_AUTO_CANCEL,
            )
        )
        assertFalse(
            NotificationMonitorService.isClearableNotification(
                sbnClearable = false,
                sbnOngoing = false,
                flags = 0,
            )
        )
        assertFalse(
            NotificationMonitorService.isClearableNotification(
                sbnClearable = true,
                sbnOngoing = true,
                flags = 0,
            )
        )
        assertFalse(
            NotificationMonitorService.isClearableNotification(
                sbnClearable = true,
                sbnOngoing = false,
                flags = Notification.FLAG_ONGOING_EVENT,
            )
        )
        assertFalse(
            NotificationMonitorService.isClearableNotification(
                sbnClearable = true,
                sbnOngoing = false,
                flags = Notification.FLAG_NO_CLEAR,
            )
        )
        assertFalse(
            NotificationMonitorService.isClearableNotification(
                sbnClearable = true,
                sbnOngoing = false,
                flags = Notification.FLAG_GROUP_SUMMARY,
            )
        )
        assertFalse(
            NotificationMonitorService.isClearableNotification(
                sbnClearable = true,
                sbnOngoing = false,
                flags = Notification.FLAG_NO_CLEAR or Notification.FLAG_ONGOING_EVENT,
            )
        )
    }
}
