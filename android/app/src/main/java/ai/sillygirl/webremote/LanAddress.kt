package ai.sillygirl.webremote

import ai.sillygirl.App
import ai.sillygirl.proxy.VpnConnectionState
import ai.sillygirl.proxy.VpnStatusStore
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections

/**
 * Best-effort discovery of the phone's IPv4 addresses for the web remote URL.
 *
 * The server itself binds the wildcard address, so it is reachable on every
 * interface — Wi-Fi, Ethernet, hotspot and VPN (tun/tap/wg/ppp). This helper
 * only decides which URLs to show to the user.
 */
object LanAddress {

    private const val MIHOMO_LOCAL_TUN_IP = "198.18.0.1"

    data class Entry(val interfaceName: String, val address: String)

    fun ipv4Entries(): List<Entry> {
        val entries = mutableListOf<Entry>()
        try {
            val interfaces = Collections.list(NetworkInterface.getNetworkInterfaces())
            interfaces
                .asSequence()
                .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
                .sortedByDescending { interfacePriority(it.name) }
                .flatMap { nif ->
                    Collections.list(nif.inetAddresses).asSequence()
                        .filterIsInstance<Inet4Address>()
                        .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress }
                        .mapNotNull { addr ->
                            addr.hostAddress
                                ?.takeIf { it != MIHOMO_LOCAL_TUN_IP }
                                ?.let { Entry(nif.name, it) }
                        }
                }
                .forEach { entries += it }
        } catch (_: Exception) {
            // ignore
        }

        // Include the active built-in OpenVPN virtual IP (forwarded inbound by mihomo-bridge)
        App.appContext?.let { ctx ->
            runCatching {
                val status = VpnStatusStore.read(ctx)
                val ovpnIp = status.activeOpenVpnIp
                if (status.state == VpnConnectionState.CONNECTED && !ovpnIp.isNullOrBlank() && '.' in ovpnIp) {
                    entries += Entry("openvpn", ovpnIp)
                }
            }
        }

        return entries
            .sortedByDescending { interfacePriority(it.interfaceName) }
            .distinctBy { it.address }
    }

    fun ipv4Addresses(): List<String> = ipv4Entries().map { it.address }

    fun primaryIpv4(): String? = ipv4Addresses().firstOrNull()

    fun interfaceLabel(name: String): String = when {
        name == "openvpn" -> "OpenVPN"
        name.startsWith("wlan") -> "Wi-Fi"
        name.startsWith("eth") -> "Ethernet"
        isVpnInterface(name) -> "VPN"
        name.startsWith("ap") || name.startsWith("swlan") -> "Hotspot"
        else -> name
    }

    fun isVpnInterface(name: String): Boolean =
        name == "openvpn" ||
            name.startsWith("tun") ||
            name.startsWith("tap") ||
            name.startsWith("wg") ||
            name.startsWith("ppp") ||
            name.startsWith("ipsec") ||
            name.startsWith("vpn")

    private fun interfacePriority(name: String): Int = when {
        name.startsWith("wlan") -> 5
        name.startsWith("eth") -> 4
        name == "openvpn" -> 4
        isVpnInterface(name) -> 3
        name.startsWith("ap") || name.startsWith("swlan") -> 2
        else -> 1
    }
}
