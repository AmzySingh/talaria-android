package app.talaria.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.security.KeyStoreException
import java.security.ProviderException
import javax.crypto.KeyGenerator

/** DATA-6: a phone whose key store refuses: a save error to try again, or something that can't be read, never a crash. */
class KeyVaultTest {
    @Test fun aRefusedKeyIsASaveErrorAndAnUnreadableText() {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val sealed = GcmBox.seal(key, "secret")
        for (refusal in listOf(ProviderException("Keystore refused"), KeyStoreException("Keystore refused"))) {
            var refuse = true
            val c = KeystoreCipher("test") { if (refuse) throw refusal else key }
            assertNull(c.decrypt(sealed))
            val e = runCatching { c.encrypt("secret") }.exceptionOrNull()
            assertTrue("$e", e is IOException)
            refuse = false // asked again, not remembered as refused
            assertEquals("secret", c.decrypt(sealed)); assertEquals("secret", c.decrypt(c.encrypt("secret")))
        }
    }
}
