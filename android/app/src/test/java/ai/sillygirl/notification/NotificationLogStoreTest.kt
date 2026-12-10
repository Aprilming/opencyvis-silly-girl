package ai.sillygirl.notification

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationLogStoreTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        NotificationLogStore.clear(context)
    }

    @Test
    fun `append, readAll, format and clear work as expected`() {
        val ev1 = NotificationEvent("com.tencent.mm", "微信", "张三", "晚上一起吃饭吗")
        val ev2 = NotificationEvent("com.eg.android.AlipayGphone", "支付宝", "收款提醒", "收款100元")

        NotificationLogStore.append(context, ev1, NotificationLogStatus.IGNORED, "Filtered out")
        NotificationLogStore.append(context, ev2, NotificationLogStatus.FORWARDED, "Sent via Remote IM: feishu.")

        val list = NotificationLogStore.readAll(context)
        assertEquals(2, list.size)
        assertEquals(NotificationLogStatus.FORWARDED, list[0].status)
        assertEquals("支付宝", list[0].appName)
        assertEquals(NotificationLogStatus.IGNORED, list[1].status)

        val formattedZh = NotificationLogStore.formatForDisplay(list, isChinese = true)
        assertTrue(formattedZh.contains("[已转发] 支付宝"))
        assertTrue(formattedZh.contains("[已忽略] 微信"))

        NotificationLogStore.clear(context)
        assertTrue(NotificationLogStore.readAll(context).isEmpty())
    }

    @Test
    fun `caps stored entries at 100`() {
        for (i in 1..110) {
            NotificationLogStore.append(
                context,
                NotificationEvent("pkg.$i", "App$i", "Title $i", "Body $i"),
                NotificationLogStatus.SKIPPED,
                "reason $i",
            )
        }
        val list = NotificationLogStore.readAll(context)
        assertEquals(100, list.size)
        assertEquals("App110", list[0].appName)
        assertEquals("App11", list[99].appName)
    }
}
