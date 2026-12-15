package au.yehan.wolctl

import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

/** Cheap host reachability: TCP first (proves sshd is listening), ICMP second. */
object NetProbe {

    fun tcp(ip: String, port: Int, timeoutMs: Int = 900): Boolean = runCatching {
        Socket().use { s ->
            s.connect(InetSocketAddress(ip, port), timeoutMs)
            true
        }
    }.getOrDefault(false)

    fun icmp(ip: String): Boolean = runCatching {
        val p = ProcessBuilder("/system/bin/ping", "-c", "1", "-W", "1", ip)
            .redirectErrorStream(true)
            .start()
        val finished = p.waitFor(4, TimeUnit.SECONDS)
        finished && p.exitValue() == 0
    }.getOrDefault(false)

    /** Reachable if sshd answers; a host that blocks ICMP still counts if it pings. */
    fun reachable(ip: String, port: Int): Boolean = tcp(ip, port) || icmp(ip)
}
