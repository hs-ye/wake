package au.yehan.wolctl

import android.content.Context
import android.net.ConnectivityManager
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.util.Arrays

data class WakeReport(
    val attempts: Int,
    val sent: Int,
    val targets: List<String>,
    val errors: List<String>,
)

/**
 * Magic packet sender. Sends to every plausible broadcast address plus a
 * unicast copy to the host itself, on the two standard WoL ports.
 *
 * The unicast copy matters: some Wi-Fi stacks drop 255.255.255.255, and a
 * directed subnet broadcast is what the router actually forwards.
 */
object Wake {

    private val PORTS = intArrayOf(9, 7)

    /** 6 x 0xFF followed by the MAC repeated 16 times = 102 bytes. */
    fun magicPacket(mac: ByteArray): ByteArray {
        require(mac.size == 6) { "MAC must be 6 bytes" }
        val p = ByteArray(6 + 16 * 6)
        Arrays.fill(p, 0, 6, 0xFF.toByte())
        for (rep in 0 until 16) System.arraycopy(mac, 0, p, 6 + rep * 6, 6)
        return p
    }

    private fun subnetBroadcast(addr: Inet4Address, prefix: Int): Inet4Address? {
        val raw = addr.address
        if (raw.size != 4 || prefix !in 1..31) return null
        var ip = 0
        for (b in raw) ip = (ip shl 8) or (b.toInt() and 0xFF)
        val mask = (-1 shl (32 - prefix))
        val bc = ip or mask.inv()
        return InetAddress.getByAddress(
            byteArrayOf(
                (bc ushr 24).toByte(), (bc ushr 16).toByte(),
                (bc ushr 8).toByte(), bc.toByte()
            )
        ) as? Inet4Address
    }

    private fun targets(ctx: Context, hostIp: String): List<String> {
        val out = LinkedHashSet<String>()
        runCatching {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            cm.allNetworks.forEach { n ->
                val lp = cm.getLinkProperties(n) ?: return@forEach
                lp.linkAddresses.forEach { la ->
                    val a = la.address
                    if (a is Inet4Address && !a.isLoopbackAddress) {
                        subnetBroadcast(a, la.prefixLength)?.hostAddress?.let { out.add(it) }
                    }
                }
            }
        }
        out.add("255.255.255.255")
        hostIp.trim().let { ip ->
            if (ip.isNotEmpty()) {
                out.add(ip)
                runCatching { InetAddress.getByName(ip) as Inet4Address }.getOrNull()
                    ?.let { subnetBroadcast(it, 24)?.hostAddress?.let { b -> out.add(b) } }
            }
        }
        return out.filter { it.isNotEmpty() }
    }

    fun send(ctx: Context, host: Host): WakeReport {
        val mac = host.macBytes
            ?: return WakeReport(0, 0, emptyList(), listOf("invalid MAC address: ${host.mac}"))
        val packet = magicPacket(mac)
        val dests = targets(ctx, host.ip)
        val errors = mutableListOf<String>()
        var attempts = 0
        var sent = 0

        runCatching {
            DatagramSocket().use { sock ->
                sock.broadcast = true
                dests.forEach { t ->
                    val addr = runCatching { InetAddress.getByName(t) }.getOrNull()
                    if (addr == null) {
                        errors.add("cannot resolve $t")
                        return@forEach
                    }
                    PORTS.forEach { port ->
                        attempts++
                        runCatching {
                            sock.send(DatagramPacket(packet, packet.size, addr, port))
                            sent++
                        }.onFailure { errors.add("$t:$port ${it.message ?: it.javaClass.simpleName}") }
                    }
                }
            }
        }.onFailure { errors.add("socket: ${it.message ?: it.javaClass.simpleName}") }

        return WakeReport(attempts, sent, dests, errors)
    }
}
