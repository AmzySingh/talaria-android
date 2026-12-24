package app.talaria.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypts small secrets (API keys). The ciphertext is stored in DataStore; the key never leaves this. */
interface SecretCipher {
    fun encrypt(plain: String): String
    fun decrypt(blob: String): String?
}

/** The phone's key store wouldn't make, find or use its key: nothing was encrypted, and it may work a moment later. */
class KeyRefused(cause: Throwable) : IOException("The phone's key store refused", cause)

/**
 * AES-256-GCM with a non-exportable key held in the Android Keystore (§3, §9).
 * Blob format: base64(iv[12] || ciphertext+tag).
 */
class KeystoreCipher(private val alias: String = "talaria_api_keys_v1", private val find: ((String) -> SecretKey)? = null) : SecretCipher {
    /** Looked up (or made) once, under a lock: two first uses at once must not each make a key, losing what the first sealed. */
    private val key: SecretKey by lazy { find?.invoke(alias) ?: load() }

    private fun load(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return gen.generateKey()
    }

    private inline fun <T> asked(what: () -> T): T = try { what() }
        catch (e: GeneralSecurityException) { throw KeyRefused(e) } catch (e: ProviderException) { throw KeyRefused(e) }

    /** Throws [KeyRefused] if the key store won't. */
    override fun encrypt(plain: String): String = asked { GcmBox.seal(key, plain) }
    override fun decrypt(blob: String): String? = GcmBox.open(try { asked { key } } catch (_: KeyRefused) { return null }, blob)
}

object GcmBox {
    fun seal(key: SecretKey, plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key)
        val iv = c.iv
        val ct = c.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(iv + ct)
    }

    fun open(key: SecretKey, blob: String): String? = runCatching {
        val raw = Base64.getDecoder().decode(blob)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, raw, 0, 12))
        String(c.doFinal(raw, 12, raw.size - 12), Charsets.UTF_8)
    }.getOrNull()
}
