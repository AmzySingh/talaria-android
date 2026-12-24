package app.talaria.attach

import java.io.File

/**
 * Where the phone's camera app writes a photo for us (cache/camera, shared through the FileProvider), and which of those are
 * still waiting to be read. 1.11.1 review r2/r3: a photo is never cleaned up at start from the camera being asked until it
 * has been read and deleted ([taking]) or dropped ([done]), however long that takes (the app can be closed meanwhile);
 * a mark older than [WAIT_MS] is let go (the answer never came), and its photo goes as any other left over.
 */
object CameraFiles {
    /** Longer than anyone keeps a camera open. */
    const val WAIT_MS = 2 * 86_400_000L
    /** Left over from a kill, and not waiting for an answer: deleted at start. */
    const val LEFT_OVER_MS = 3_600_000L

    fun dir(cacheDir: File) = File(cacheDir, "camera")
    private fun marks(cacheDir: File) = File(cacheDir, "camera-waiting")

    /** The camera was asked to write [name]: its answer is awaited, in storage, so a new start of the app knows. */
    fun waiting(cacheDir: File, name: String) { runCatching { marks(cacheDir).mkdirs(); File(marks(cacheDir), name).apply { createNewFile(); setLastModified(System.currentTimeMillis()) } } }

    /**
     * The camera's photo [f] is read with [read]; then the file goes, and only then its wait (review r3: a clean-up at start
     * between the camera's answer and this read would otherwise take it). Whatever happens to the read.
     */
    fun <T> taking(f: File, read: (File) -> T): T = try { read(f) } finally { done(f) }

    /** No photo after all (cancelled, or empty): the file goes, then its wait. */
    fun done(f: File) { f.delete(); f.parentFile?.parentFile?.let { runCatching { File(marks(it), f.name).delete() } } }

    /** At start: photos left over from before [startedMs] go, except those still waiting for the camera's answer. */
    fun sweep(cacheDir: File, startedMs: Long) {
        val waitingFor = marks(cacheDir).listFiles().orEmpty().filter { m -> (m.lastModified() >= startedMs - WAIT_MS).also { if (!it) m.delete() } }.map { it.name }.toSet()
        dir(cacheDir).listFiles()?.filter { it.name !in waitingFor && it.lastModified() < startedMs - LEFT_OVER_MS }?.forEach { it.delete() }
    }
}
