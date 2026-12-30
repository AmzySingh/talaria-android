package app.talaria.run

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** The model choice a send carries (and locks onto a new chat). [fast] (#159) was chosen for this very model and provider: with another one it is off. */
@Serializable
data class ModelChoice(val model: String?, val provider: String?, val effort: String?, val fast: Boolean = false) {
    fun sameModel(o: ModelChoice) = model == o.model && provider == o.provider
    /** With this model instead; Fast stays only if it is the same one. */
    fun at(model: String, provider: String?) = copy(model = model, provider = provider).let { it.copy(fast = fast && it.sameModel(this)) }
    /** Fast off sends nothing, as before there was one: the agent's own setting then counts (Hermes reads `false` as "never fast"). */
    fun options(): JsonObject? = if (effort == null && !fast) null else buildJsonObject {
        effort?.let { put("reasoning", buildJsonObject { put("effort", JsonPrimitive(it)) }) }
        if (fast) put("fast", JsonPrimitive(true))
    }
}
