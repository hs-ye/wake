package au.yehan.wolctl

import android.content.SharedPreferences
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.common.KeyType
import net.schmizz.sshj.common.SecurityUtils
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import net.schmizz.sshj.userauth.keyprovider.KeyProvider
import java.security.KeyPair
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.util.concurrent.TimeUnit

/**
 * Trust on first use: the first connection records the host key fingerprint and
 * every later connection must match it. A changed key fails closed rather than
 * being silently accepted, which is the difference between TOFU and
 * PromiscuousVerifier (blindly accept anything).
 */
class TofuVerifier(
    private val prefs: SharedPreferences,
    private val slot: String,
) : HostKeyVerifier {

    override fun verify(hostname: String?, port: Int, key: PublicKey): Boolean {
        val fp = MessageDigest.getInstance("SHA-256").digest(key.encoded)
            .joinToString(":") { "%02x".format(it) }
        val stored = prefs.getString(slot, null)
        return when {
            stored == null -> {
                prefs.edit().putString(slot, fp).apply()
                true
            }
            stored == fp -> true
            else -> false
        }
    }

    override fun findExistingAlgorithms(hostname: String?, port: Int): MutableList<String> =
        mutableListOf()
}

/** Wraps an in-memory Ed25519 keypair for sshj's publickey auth. */
private class PairProvider(private val pair: KeyPair) : KeyProvider {
    override fun getPrivate(): PrivateKey = pair.private
    override fun getPublic(): PublicKey = pair.public
    override fun getType(): KeyType = KeyType.fromKey(pair.public)
}

object Ssh {

    init {
        // sshj needs an Ed25519 provider; BouncyCastle is bundled but Android's
        // stub "BC" has to be evicted first - see Crypto.ensure()
        Crypto.ensure()
        SecurityUtils.setRegisterBouncyCastle(true)
    }

    private fun client(host: Host, verifier: HostKeyVerifier, timeoutMs: Int): SSHClient {
        val ssh = SSHClient()
        ssh.addHostKeyVerifier(verifier)
        ssh.connectTimeout = timeoutMs
        ssh.timeout = timeoutMs
        ssh.connect(host.ip, host.sshPort)
        return ssh
    }

    /**
     * Runs the host's suspend command and returns whatever it printed.
     *
     * A dropped connection is expected, not an error: the machine suspends
     * mid-session. Callers should re-probe reachability rather than trust the
     * throwable.
     */
    fun runSuspend(
        host: Host,
        keyPair: KeyPair,
        verifier: HostKeyVerifier,
        timeoutMs: Int = 8000,
    ): String {
        val ssh = client(host, verifier, timeoutMs)
        try {
            ssh.authPublickey(host.sshUser, PairProvider(keyPair))
            val session = ssh.startSession()
            try {
                val cmd = session.exec(host.suspendCmd)
                val out = runCatching { cmd.inputStream.bufferedReader().readText().trim() }
                    .getOrDefault("")
                val err = runCatching { cmd.errorStream.bufferedReader().readText().trim() }
                    .getOrDefault("")
                runCatching { cmd.join(8, TimeUnit.SECONDS) }
                return listOf(out, err).filter { it.isNotEmpty() }.joinToString("\n")
            } finally {
                runCatching { session.close() }
            }
        } finally {
            runCatching { ssh.disconnect() }
        }
    }

    /** Proves the key is accepted without running anything. */
    fun testConnection(host: Host, keyPair: KeyPair, verifier: HostKeyVerifier): String {
        val ssh = client(host, verifier, 8000)
        try {
            ssh.authPublickey(host.sshUser, PairProvider(keyPair))
            return "authenticated as ${host.sshUser}@${host.ip}"
        } catch (e: Exception) {
            return "failed: ${e.message ?: e.javaClass.simpleName}"
        } finally {
            runCatching { ssh.disconnect() }
        }
    }
}
