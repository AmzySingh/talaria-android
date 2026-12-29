package app.talaria.attach

import app.talaria.data.SecretCipher
import java.io.File
import java.util.Base64
import java.util.UUID

/** The bytes of what is attached, from the moment it's attached until the agent has it. Encrypted, and never backed up. */
class AttachStore(private val dir: File, private val cipher: SecretCipher) {
    private fun file(id: String): File { require(id.length == 32 && id.all { it in '0'..'9' || it in 'a'..'f' }); return File(dir, id) }

    /** Returns only once it is on disk. */
    @Synchronized
    fun put(name: String, kind: Attached.Kind, bytes: ByteArray): Attached {
        dir.mkdirs()
        val size = if (kind == Attached.Kind.Picture) runCatching { SentPictures.sizeOf(bytes) }.getOrNull() else null
        val a = Attached(UUID.randomUUID().toString().replace("-", ""), name, kind, bytes.size, hash = size?.let { SentPictures.sha256(bytes) }, w = size?.first ?: 0, h = size?.second ?: 0)
        val tmp = File(dir, a.id + ".tmp")
        try {
            java.io.FileOutputStream(tmp).use { it.write(cipher.encrypt(Base64.getEncoder().encodeToString(bytes)).toByteArray()); it.fd.sync() }
            check(tmp.renameTo(file(a.id)))
        } finally { tmp.delete() }
        return a
    }

    /** What the file of [id] holds. Null: it can't be made out. Throws if it can't be read, or there is no room for it in memory. */
    fun read(id: String): ByteArray? = cipher.decrypt(file(id).readText())?.let { Base64.getDecoder().decode(it) }
    fun get(a: Attached): ByteArray? = runCatching { read(a.id) }.getOrNull()?.takeIf { it.size == a.bytes }

    /** All of them, or null if one is gone. */
    fun all(items: List<Attached>): List<Pair<Attached, ByteArray>>? = items.map { a -> a to (get(a) ?: return null) }

    /** Still on the phone (not read or decrypted: a quick look before sending; a file that can't be read fails the send as before). */
    fun has(a: Attached): Boolean = has(a.id)
    fun has(id: String): Boolean = runCatching { file(id).isFile }.getOrDefault(false)

    /** #181: re-stores exact attachment bytes under their existing [Attached.id] before an automatic retry. Returns only once on disk. */
    @Synchronized
    fun restore(items: List<Pair<Attached, ByteArray>>) {
        if (items.isEmpty()) return
        dir.mkdirs()
        for ((a, bytes) in items) {
            val dest = file(a.id)
            if (dest.isFile) continue
            val tmp = File(dir, a.id + ".tmp")
            try {
                java.io.FileOutputStream(tmp).use { it.write(cipher.encrypt(Base64.getEncoder().encodeToString(bytes)).toByteArray()); it.fd.sync() }
                if (!tmp.renameTo(dest)) throw java.io.IOException("could not restore attachment ${a.id}")
            } finally { tmp.delete() }
        }
    }

    /** 0.0.9: its file goes to [to] as it is ([SentPictures]). False: it isn't here, or can't be moved. */
    @Synchronized
    fun move(a: Attached, to: File): Boolean = runCatching { to.mkdirs(); file(a.id).renameTo(File(to, a.id)) }.getOrDefault(false)

    @Synchronized
    fun drop(items: Collection<Attached>) { items.forEach { runCatching { file(it.id).delete() } } }

    /** What nothing refers to any more (the app died in between). */
    @Synchronized
    fun sweep(keep: Set<String>, olderThanMs: Long = System.currentTimeMillis()) { dir.listFiles()?.forEach { if (it.name !in keep && it.lastModified() <= olderThanMs) it.delete() } }
}
