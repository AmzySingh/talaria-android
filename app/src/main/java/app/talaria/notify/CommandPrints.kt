package app.talaria.notify

import app.talaria.api.Prompt
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * What an approval's notice shows as asked, as a print: the same number asking for another command is another request. The agent may put
 * one in the place of the other, and the button says which it was shown for without carrying the command to one more place.
 *
 * Made with a random key of this phone, kept in [file] and in no backup: other apps may be allowed to read notices, and must not be able
 * to try commands on a print. The key opens nothing, and the chats lie beside it: so it is a plain file, which the phone's key store can't refuse.
 */
class CommandPrints(private val file: File) {
    private class Key(val name: String, val key: ByteArray)

    /** Read or made once. Null: it couldn't be kept, so a print would mean nothing after the app is started again. */
    private val key: Key? by lazy {
        val had = runCatching { file.readBytes() }.getOrNull()?.takeIf { it.size == SIZE }
        (had ?: made())?.let { b -> Key(hex(b.copyOf(NAME)), b.copyOfRange(NAME, SIZE)) }
    }

    private fun made(): ByteArray? = try {
        val b = ByteArray(SIZE).also(SecureRandom()::nextBytes)
        file.parentFile?.mkdirs()
        val part = File(file.path + ".part")
        part.writeBytes(b)
        if (part.renameTo(file)) b else null
    } catch (_: IOException) { null }

    /** Null without a key: then nothing can be denied from the notice. */
    fun of(p: Prompt): String? = key?.let { k ->
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(k.key, "HmacSHA256")) }
        k.name + "." + hex(mac.doFinal(p.command.ifBlank { p.description }.toByteArray()))
    }

    /** Made with the key there is now. Any other one says nothing about a command, neither that it is the same nor that it isn't. */
    fun knows(print: String?): Boolean = key?.let { print?.startsWith(it.name + ".") } == true

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    private companion object {
        const val NAME = 4
        const val SIZE = NAME + 32
    }
}
