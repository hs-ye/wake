package au.yehan.wolctl

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * One machine the app can wake or suspend.
 *
 * @param mac   colon/hyphen separated, any case
 * @param ip    LAN address; also the SSH target
 * @param suspendCmd command run over SSH. Defaults to plain systemctl because
 *        logind is expected to allow it via a polkit rule; set it to
 *        "sudo -n systemctl suspend" for a passwordless-sudo host.
 */
data class Host(
    val id: String,
    val name: String,
    val mac: String,
    val ip: String,
    val sshUser: String,
    val sshPort: Int = 22,
    val suspendCmd: String = "sudo -n systemctl suspend",
) {
    val macBytes: ByteArray? get() = parseMac(mac)

    companion object {
        // Example hosts. The MACs are locally-administered placeholders and the
        // user is a stand-in; replace both in the app before use.
        fun defaults(): List<Host> = listOf(
            Host("main", "pop-os main", "02:00:00:00:00:01", "192.168.1.99", "hs-ye"),
            Host("media", "pop-os media", "02:00:00:00:00:02", "192.168.1.100", "hs-ye"),
        )

        fun parseMac(s: String): ByteArray? {
            val clean = s.trim().replace(":", "").replace("-", "").replace(".", "")
            if (clean.length != 12) return null
            if (!clean.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return null
            return ByteArray(6) { i -> clean.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        }
    }
}

class HostStore(private val ctx: Context) {

    private val prefs = ctx.getSharedPreferences("hosts", Context.MODE_PRIVATE)

    fun load(): List<Host> {
        val raw = prefs.getString("list", null) ?: return Host.defaults()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Host(
                    id = o.getString("id"),
                    name = o.getString("name"),
                    mac = o.getString("mac"),
                    ip = o.getString("ip"),
                    sshUser = o.getString("sshUser"),
                    sshPort = o.optInt("sshPort", 22),
                    suspendCmd = o.optString("suspendCmd", "systemctl suspend"),
                )
            }
        }.getOrElse { Host.defaults() }
    }

    fun save(list: List<Host>) {
        val arr = JSONArray()
        list.forEach { h ->
            arr.put(
                JSONObject().apply {
                    put("id", h.id)
                    put("name", h.name)
                    put("mac", h.mac)
                    put("ip", h.ip)
                    put("sshUser", h.sshUser)
                    put("sshPort", h.sshPort)
                    put("suspendCmd", h.suspendCmd)
                }
            )
        }
        prefs.edit().putString("list", arr.toString()).apply()
    }

    fun reset() {
        prefs.edit().remove("list").apply()
    }
}
