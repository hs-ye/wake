package au.yehan.wolctl

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.Security
import java.security.spec.PKCS8EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Ed25519 identity for SSH.
 *
 * The keypair is generated on the device and the private half is stored
 * encrypted under an AES-256-GCM key that never leaves the Android Keystore
 * (hardware-backed where the device supports it). Nothing secret is compiled
 * into the APK and nothing needs to be typed in.
 */
/**
 * Android ships a stripped-down BouncyCastle registered under the name "BC",
 * and it has no Ed25519. Adding the real provider silently does nothing while
 * that one holds the name, so it has to be evicted first. sshj's own
 * setRegisterBouncyCastle() only registers when the name is free, hence this.
 */
object Crypto {
    fun ensure() {
        if (Security.getProvider("BC") !is BouncyCastleProvider) {
            Security.removeProvider("BC")
            Security.insertProviderAt(BouncyCastleProvider(), 1)
        }
    }
}

class Keys(private val ctx: Context) {

    private val prefs = ctx.getSharedPreferences("keys", Context.MODE_PRIVATE)

    companion object {
        private const val WRAP_ALIAS = "wolctl.keywrap"
        private const val GCM_TAG_BITS = 128

        init {
            Crypto.ensure()
        }
    }

    init {
        Crypto.ensure()
    }

    fun ensure(): KeyPair {
        val priv = prefs.getString("priv", null)
        val pub = prefs.getString("pub", null)
        if (priv != null && pub != null) {
            runCatching { return load(priv, pub) }
        }
        return generate()
    }

    fun generate(): KeyPair {
        val kp = KeyPairGenerator.getInstance("Ed25519", "BC").generateKeyPair()
        prefs.edit()
            .putString("priv", seal(kp.private.encoded))
            .putString("pub", Base64.encodeToString(kp.public.encoded, Base64.NO_WRAP))
            .apply()
        return kp
    }

    fun reset(): KeyPair {
        prefs.edit().clear().apply()
        return generate()
    }

    /** The public half in OpenSSH `authorized_keys` form. */
    fun openSshPublic(comment: String = "wolctl@android"): String =
        "ssh-ed25519 " + Base64.encodeToString(wire(ensure().public.encoded), Base64.NO_WRAP) +
            " " + comment

    /**
     * SHA-256 of the SSH wire blob in OpenSSH's own format, so it can be compared
     * directly with `ssh-keygen -lf`. Hashing only the 32 raw key bytes gives a
     * different, useless value.
     */
    fun fingerprint(): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(wire(ensure().public.encoded))
        return "SHA256:" + Base64.encodeToString(digest, Base64.NO_WRAP).trimEnd('=')
    }

    /** ssh-ed25519 wire format: string "ssh-ed25519", then string <32 raw bytes>. */
    private fun wire(spki: ByteArray): ByteArray {
        val raw = rawPublic(spki)
        val bos = ByteArrayOutputStream()
        DataOutputStream(bos).use { d ->
            fun writeString(b: ByteArray) {
                d.writeInt(b.size)
                d.write(b)
            }
            writeString("ssh-ed25519".toByteArray(Charsets.US_ASCII))
            writeString(raw)
        }
        return bos.toByteArray()
    }

    /** ed25519 SubjectPublicKeyInfo is a 12 byte header plus the 32 raw bytes. */
    private fun rawPublic(spki: ByteArray): ByteArray =
        spki.takeLast(32).toByteArray()

    /**
     * Android Keystore keys are opaque: only the platform providers can use
     * them, and BouncyCastle (now first in the list, for Ed25519) fails on them
     * with an NPE. Pin the GCM cipher to the platform keystore provider.
     */
    private fun gcm(): Cipher = try {
        Cipher.getInstance("AES/GCM/NoPadding", "AndroidKeyStoreBCWorkaround")
    } catch (e: Exception) {
        Cipher.getInstance("AES/GCM/NoPadding")
    }

    private fun seal(pkcs8: ByteArray): String {
        // The Keystore picks the IV for encryption (caller-supplied IVs are
        // rejected unless setRandomizedEncryptionRequired(false)), so read it
        // back after init and store it alongside the ciphertext.
        val c = gcm()
        c.init(Cipher.ENCRYPT_MODE, wrapKey())
        val iv = c.iv
        val ct = c.doFinal(pkcs8)
        return Base64.encodeToString(iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(ct, Base64.NO_WRAP)
    }

    private fun load(sealed: String, pubB64: String): KeyPair {
        val (ivB64, ctB64) = sealed.split(":", limit = 2)
        val iv = Base64.decode(ivB64, Base64.NO_WRAP)
        val ct = Base64.decode(ctB64, Base64.NO_WRAP)
        val c = gcm()
        c.init(Cipher.DECRYPT_MODE, wrapKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        val pkcs8 = c.doFinal(ct)
        val priv = KeyFactory.getInstance("Ed25519", "BC")
            .generatePrivate(PKCS8EncodedKeySpec(pkcs8))
        val pub = KeyFactory.getInstance("Ed25519", "BC")
            .generatePublic(java.security.spec.X509EncodedKeySpec(Base64.decode(pubB64, Base64.NO_WRAP)))
        return KeyPair(pub, priv)
    }

    private fun wrapKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(WRAP_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        kg.init(
            KeyGenParameterSpec.Builder(
                WRAP_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return kg.generateKey()
    }
}
