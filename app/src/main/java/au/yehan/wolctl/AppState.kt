package au.yehan.wolctl

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

enum class Phase { Idle, Checking, Up, Down, Waking, Woke, Suspending, Suspended, Failed }

data class Run(val phase: Phase = Phase.Idle, val note: String = "")

class AppState(private val ctx: Context) {

    private val store = HostStore(ctx)
    private val keys = Keys(ctx)
    private val hostKeys = ctx.getSharedPreferences("hostkeys", Context.MODE_PRIVATE)

    var hosts by mutableStateOf(store.load())
        private set

    val runs = mutableStateMapOf<String, Run>()

    fun run(id: String): Run = runs[id] ?: Run()

    /** A host with nothing filled in yet; the dialog supplies the id and values. */
    fun blankHost(): Host = Host(
        id = "h" + java.util.UUID.randomUUID().toString().take(8),
        name = "",
        mac = "",
        ip = "",
        sshUser = "",
    )

    fun isExisting(id: String): Boolean = hosts.any { it.id == id }

    /** Insert or replace, then persist. */
    fun upsertHost(h: Host) {
        hosts = if (hosts.any { it.id == h.id }) hosts.map { if (it.id == h.id) h else it }
        else hosts + h
        store.save(hosts)
    }

    fun deleteHost(id: String) {
        hosts = hosts.filterNot { it.id == id }
        store.save(hosts)
        runs.remove(id)
    }

    /** Generate the SSH identity on first launch so it can be copied immediately. */
    suspend fun warmKey() = withContext(Dispatchers.IO) {
        try {
            keys.ensure()
            android.util.Log.i("wolctl", "key ready ${keys.fingerprint()}")
        } catch (e: Throwable) {
            android.util.Log.e("wolctl", "key generation failed", e)
        }
        Unit
    }

    private fun set(id: String, r: Run) {
        runs[id] = r
    }

    suspend fun refresh(h: Host) = withContext(Dispatchers.IO) {
        set(h.id, Run(Phase.Checking, "probing ${h.ip}"))
        val up = NetProbe.reachable(h.ip, h.sshPort)
        set(
            h.id,
            if (up) Run(Phase.Up, "answering on :${h.sshPort}")
            else Run(Phase.Down, "no answer")
        )
    }

    suspend fun wake(h: Host) = withContext(Dispatchers.IO) {
        if (h.macBytes == null) {
            set(h.id, Run(Phase.Failed, "invalid MAC address"))
            return@withContext
        }
        set(h.id, Run(Phase.Waking, "sending magic packet"))
        val report = Wake.send(ctx, h)
        if (report.sent == 0) {
            set(h.id, Run(Phase.Failed, report.errors.firstOrNull() ?: "packet not sent"))
            return@withContext
        }
        if (NetProbe.tcp(h.ip, h.sshPort)) {
            set(h.id, Run(Phase.Up, "already up"))
            return@withContext
        }
        var waited = 0
        while (waited < 90) {
            delay(3000)
            waited += 3
            set(h.id, Run(Phase.Waking, "waiting for sshd… ${waited}s"))
            if (NetProbe.tcp(h.ip, h.sshPort)) {
                set(h.id, Run(Phase.Woke, "up after ${waited}s"))
                return@withContext
            }
        }
        set(
            h.id,
            Run(Phase.Down, "${report.sent} packets to ${report.targets.size} addresses, nothing after 90s")
        )
    }

    suspend fun suspendHost(h: Host) = withContext(Dispatchers.IO) {
        set(h.id, Run(Phase.Suspending, "ssh ${h.sshUser}@${h.ip}"))
        var output = ""
        try {
            output = Ssh.runSuspend(h, keys.ensure(), TofuVerifier(hostKeys, h.id))
        } catch (e: Throwable) {
            // the link normally dies as the machine suspends; not an error
            output = e.message ?: e.javaClass.simpleName
        }

        // The command returns (or the link drops) *before* the host is offline -
        // systemd still has to park processes and spin the NIC down. Probing once
        // here reports "still up" on a machine that suspends a few seconds later,
        // so poll until it actually disappears.
        var waited = 0
        while (waited <= 30) {
            if (!NetProbe.tcp(h.ip, h.sshPort, 800)) {
                set(
                    h.id,
                    Run(Phase.Suspended, if (waited == 0) "suspended" else "asleep after ${waited}s")
                )
                return@withContext
            }
            delay(2000)
            waited += 2
            set(h.id, Run(Phase.Suspending, "waiting for suspend… ${waited}s"))
        }
        set(
            h.id,
            Run(
                Phase.Failed,
                "still answering after 30s" + if (output.isNotBlank()) ": ${output.take(100)}" else ""
            )
        )
    }

    suspend fun testSsh(h: Host) = withContext(Dispatchers.IO) {
        set(h.id, Run(Phase.Checking, "testing ssh key"))
        val res = runCatching {
            Ssh.testConnection(h, keys.ensure(), TofuVerifier(hostKeys, h.id))
        }.getOrElse { "failed: ${it.message ?: it.javaClass.simpleName}" }
        set(
            h.id,
            if (res.startsWith("authenticated")) Run(Phase.Up, res) else Run(Phase.Failed, res)
        )
    }

    fun resetHosts() {
        store.reset()
        hosts = store.load()
        runs.clear()
    }

    fun publicKey(): String = keys.openSshPublic()

    fun fingerprint(): String = runCatching { keys.fingerprint() }.getOrDefault("unavailable")

    fun regenerateKey() {
        runCatching { keys.reset() }
        hostKeys.edit().clear().apply()
    }
}
