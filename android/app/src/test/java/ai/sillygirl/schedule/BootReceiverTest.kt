package ai.sillygirl.schedule

import android.content.Intent
import ai.sillygirl.config.ConfigRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock

class BootReceiverTest {

    @Test
    fun `isBootAction recognizes standard and quickboot actions`() {
        assertTrue(BootReceiver.isBootAction(Intent.ACTION_BOOT_COMPLETED))
        assertTrue(BootReceiver.isBootAction(BootReceiver.ACTION_QUICKBOOT_POWERON))
        assertTrue(BootReceiver.isBootAction(BootReceiver.ACTION_HTC_QUICKBOOT_POWERON))
        assertFalse(BootReceiver.isBootAction(Intent.ACTION_AIRPLANE_MODE_CHANGED))
        assertFalse(BootReceiver.isBootAction(null))
    }

    @Test
    fun `startServicesIfEnabled does nothing when autoStartOnBoot is disabled`() {
        val config = mock<ConfigRepository> {
            on { autoStartOnBoot } doReturn false
            on { imRemoteEnabled } doReturn true
        }
        var agentStarts = 0
        var imStarts = 0

        val started = BootReceiver.startServicesIfEnabled(
            config = config,
            startAgentService = { agentStarts++ },
            startRemoteImService = { imStarts++ },
        )

        assertFalse(started)
        assertEquals(0, agentStarts)
        assertEquals(0, imStarts)
    }

    @Test
    fun `startServicesIfEnabled starts only AgentService when imRemoteEnabled is false`() {
        val config = mock<ConfigRepository> {
            on { autoStartOnBoot } doReturn true
            on { imRemoteEnabled } doReturn false
        }
        var agentStarts = 0
        var imStarts = 0

        val started = BootReceiver.startServicesIfEnabled(
            config = config,
            startAgentService = { agentStarts++ },
            startRemoteImService = { imStarts++ },
        )

        assertTrue(started)
        assertEquals(1, agentStarts)
        assertEquals(0, imStarts)
    }

    @Test
    fun `startServicesIfEnabled starts AgentService and RemoteImControlService when both enabled`() {
        val config = mock<ConfigRepository> {
            on { autoStartOnBoot } doReturn true
            on { imRemoteEnabled } doReturn true
        }
        var agentStarts = 0
        var imStarts = 0

        val started = BootReceiver.startServicesIfEnabled(
            config = config,
            startAgentService = { agentStarts++ },
            startRemoteImService = { imStarts++ },
        )

        assertTrue(started)
        assertEquals(1, agentStarts)
        assertEquals(1, imStarts)
    }

    @Test
    fun `startServicesIfEnabled still attempts RemoteImControlService if AgentService throws`() {
        val config = mock<ConfigRepository> {
            on { autoStartOnBoot } doReturn true
            on { imRemoteEnabled } doReturn true
        }
        var imStarts = 0

        val started = BootReceiver.startServicesIfEnabled(
            config = config,
            startAgentService = { throw IllegalStateException("blocked") },
            startRemoteImService = { imStarts++ },
        )

        assertTrue(started)
        assertEquals(1, imStarts)
    }
}
