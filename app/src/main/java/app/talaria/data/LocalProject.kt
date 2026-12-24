package app.talaria.data

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import app.talaria.api.HermesJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.IOException

/** The titles and the owner's decisions stay on this phone. Chats remain independent Hermes sessions. */
@Serializable
data class ProjectChat(val agentId: String, val sessionId: String, val title: String)

@Serializable
data class LocalProject(val id: String, val name: String, val chats: List<ProjectChat>, val decisions: String = "")

/** The projects that could be read, and the ids and chats of those whose encrypted copy couldn't (kept until removed). */
data class ProjectShelf(val projects: List<LocalProject>, val unreadable: List<String>, val unreadableChats: List<ProjectChat> = emptyList())

/** Only identifiers sit outside encryption, so removal still works if an encrypted copy becomes unreadable. */
@Serializable
internal data class ProjectRecord(val id: String, val chats: List<ProjectChat>, val sealed: String)

internal object ProjectRecords {
    private val key = stringPreferencesKey("local_projects_v1")
    private val serializer = ListSerializer(ProjectRecord.serializer())
    /** As it is stored, still encrypted: it says whether anything changed without opening it. */
    fun raw(p: Preferences): String? = p[key]
    private fun records(raw: String?): List<ProjectRecord> = raw?.let {
        try { HermesJson.decodeFromString(serializer, it) } catch (e: Exception) { throw IOException("Saved projects could not be read", e) }
    } ?: emptyList()

    /** A record whose encrypted copy can't be opened is skipped, not fatal: the others stay usable (review r1). */
    private fun open(r: ProjectRecord, cipher: SecretCipher): LocalProject? = try {
        cipher.decrypt(r.sealed)?.let { HermesJson.decodeFromString(LocalProject.serializer(), it) }?.takeIf { it.id == r.id }
    } catch (_: Exception) { null }

    fun shelf(raw: String?, cipher: SecretCipher): ProjectShelf {
        val all = records(raw)
        val read = all.mapNotNull { open(it, cipher) }
        val lost = all.filter { r -> read.none { it.id == r.id } }
        return ProjectShelf(read, lost.map { it.id }, lost.flatMap { it.chats })
    }

    /** Removes those of [ids] that can't be opened now either. A key store that refuses makes them all look damaged: then none goes. */
    fun dropDamaged(p: MutablePreferences, ids: Set<String>, cipher: SecretCipher) {
        fun working() {
            val works = try { cipher.decrypt(cipher.encrypt("ok")) == "ok" } catch (e: Exception) { throw IOException("The phone's key store refused", e) }
            if (!works) throw IOException("The phone's key store refused")
        }
        working()
        // One that won't open is tried once more after the key store is seen to work: it can refuse a single time.
        drop(p, { it.id in ids && open(it, cipher) == null && run { working(); open(it, cipher) == null } })
    }

    fun read(p: Preferences, cipher: SecretCipher): List<LocalProject> = shelf(p[key], cipher).projects

    /** One project, for an edit: only its own record has to be readable. */
    fun one(p: Preferences, cipher: SecretCipher, id: String): LocalProject {
        val r = records(p[key]).firstOrNull { it.id == id } ?: throw IOException("Project removed")
        return open(r, cipher) ?: throw IOException("This project could not be read")
    }

    fun save(p: MutablePreferences, project: LocalProject, cipher: SecretCipher) {
        require(project.id.isNotBlank() && project.name.isNotBlank() && project.name.length <= 120)
        require(project.chats.size == 2 && project.chats.map { it.agentId }.distinct().size == 2)
        require(project.chats.all { it.agentId.isNotBlank() && it.sessionId.isNotBlank() })
        require(project.decisions.length <= 4000)
        val old = records(p[key])
        require(old.size < 40 || old.any { it.id == project.id })
        // The Keystore can refuse (key lookup, init, encryption): a save error the screens show and the owner can retry; nothing is written.
        val sealed = try { cipher.encrypt(HermesJson.encodeToString(LocalProject.serializer(), project)) }
        catch (e: Exception) { throw IOException("The project could not be encrypted", e) }
        val record = ProjectRecord(project.id, project.chats.map { it.copy(title = "") }, sealed)
        p[key] = HermesJson.encodeToString(serializer, old.filterNot { it.id == project.id } + record)
    }

    /** Removes matching records. If storage is unreadable during agent/chat cleanup, [rawGone] decides whether to clear it. */
    fun drop(p: MutablePreferences, gone: (ProjectRecord) -> Boolean, rawGone: ((String) -> Boolean)? = null) {
        val raw = p[key] ?: return
        val old = try { HermesJson.decodeFromString(serializer, raw) } catch (e: Exception) {
            if (rawGone != null) { if (rawGone(raw)) p.remove(key); return }
            throw IOException("Saved projects could not be read", e)
        }
        val next = old.filterNot(gone)
        if (next != old) p[key] = HermesJson.encodeToString(serializer, next)
    }
}
