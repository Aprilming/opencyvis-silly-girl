package ai.sillygirl.webremote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LanAddressTest {

    @Test
    fun `labels common Android interfaces`() {
        assertEquals("Wi-Fi", LanAddress.interfaceLabel("wlan0"))
        assertEquals("Ethernet", LanAddress.interfaceLabel("eth0"))
        assertEquals("VPN", LanAddress.interfaceLabel("tun0"))
        assertEquals("VPN", LanAddress.interfaceLabel("tap0"))
        assertEquals("VPN", LanAddress.interfaceLabel("wg0"))
        assertEquals("VPN", LanAddress.interfaceLabel("ppp0"))
        assertEquals("VPN", LanAddress.interfaceLabel("vpn0"))
        assertEquals("Hotspot", LanAddress.interfaceLabel("ap0"))
        assertEquals("Hotspot", LanAddress.interfaceLabel("swlan0"))
        assertEquals("rmnet_data0", LanAddress.interfaceLabel("rmnet_data0"))
    }

    @Test
    fun `detects VPN interfaces`() {
        assertTrue(LanAddress.isVpnInterface("tun0"))
        assertTrue(LanAddress.isVpnInterface("tap1"))
        assertTrue(LanAddress.isVpnInterface("wg0"))
        assertTrue(LanAddress.isVpnInterface("ppp0"))
        assertTrue(LanAddress.isVpnInterface("ipsec0"))
        assertTrue(LanAddress.isVpnInterface("vpn0"))
        assertFalse(LanAddress.isVpnInterface("wlan0"))
        assertFalse(LanAddress.isVpnInterface("eth0"))
    }
}
