package app.talaria.data

import app.talaria.api.DEFAULT_APPROVAL_TIMEOUT_MINUTES
import kotlinx.serialization.Serializable

/** One configured Hermes agent. The API key is stored separately, encrypted (see [KeyVault]). */
@Serializable
data class AgentConfig(
    val id: String,
    val name: String,
    val baseUrl: String,
    val color: Long,
    val lastModel: String? = null,
    val lastProvider: String? = null,
    val lastEffort: String? = null,
    /** #159: its chats in which Fast has been on, by chat id: the model, provider and Fast (on or off) last chosen there. Never carried to another chat, as the last model and effort are. */
    val fastChats: Map<String, app.talaria.run.ModelChoice> = emptyMap(),
    /** #57: a few seconds to take a message back before it leaves the phone (off by default). */
    val undoSend: Boolean = false,
    /** #133: display-only estimate when this agent doesn't send an approval timeout. */
    val approvalTimeoutMinutes: Int = DEFAULT_APPROVAL_TIMEOUT_MINUTES,
) {
    /** A chat on [model], as this phone last had it there; null: with the model used last. */
    fun choiceOf(chat: String?, model: String?): app.talaria.run.ModelChoice {
        fastChats[chat]?.takeIf { it.model == model }?.let { return it.copy(effort = lastEffort) } // the model it still has
        return if (model != null) app.talaria.run.ModelChoice(model, lastProvider?.takeIf { lastModel == model }, lastEffort) else app.talaria.run.ModelChoice(lastModel, lastProvider, lastEffort)
    }

    /** [c] was chosen last in [chat] (null: not known). A chat that never had Fast on isn't kept; the oldest of very many are forgotten, which is off. */
    fun withChosen(chat: String, c: app.talaria.run.ModelChoice?): AgentConfig = when {
        c == null -> copy(fastChats = fastChats - chat)
        !c.fast && chat !in fastChats -> this
        else -> copy(fastChats = (fastChats - chat + (chat to c.copy(effort = null))).entries.toList().takeLast(200).associate { it.key to it.value })
    }
}

/**
 * A task the app is following, saved so a killed app can re-attach (§6.3). It is saved *before* the
 * send is posted (with its idempotency key and the client-chosen chat id), so a restart replays the
 * exact same request instead of sending it twice; [queued] keeps a "send after it finishes" message.
 */
@Serializable
data class ActiveRun(
    val runId: String?,
    val sessionId: String,
    val agentId: String,
    val userText: String = "",
    val startedAtMs: Long = 0,
    /** #221: see `RunUi.sentAtMs`. */
    val sentAtMs: Long? = null,
    val requestedModel: String? = null,
    val localId: String = runId ?: sessionId,
    val idempotencyKey: String? = null,
    /** True once the chat exists on the agent (or was an existing chat). */
    val sessionCreated: Boolean = true,
    val provider: String? = null,
    val effort: String? = null,
    val fast: Boolean = false,
    val queued: String? = null,
    /** #108: [queued] goes only if this task finishes cleanly ("Only if successful"); otherwise it is kept for the owner. */
    val queuedIfOk: Boolean = false,
    /** What [queued] goes out with: the model and effort its chat showed last. Null: as this task (or an older version of the app wrote it). */
    val queuedChoice: app.talaria.run.ModelChoice? = null,
    /** The send failed: shown as "Not sent · Tap to retry", never re-sent by itself. */
    val failed: Boolean = false,
    /** The formatting note this send was posted with; null if an older version of the app posted it without one. */
    val instructions: String? = null,
    /** The address it was sent to: it never goes to another one by itself. Null if an older version of the app wrote it. */
    val address: String? = null,
    /** Stop was tapped before the agent had accepted it: stopped as soon as it has. */
    val stop: Boolean = false,
    /** The request has left the phone at least once. */
    val posted: Boolean = false,
    /** When that first left, on the running clock of which start of the phone (docs/SENDING.md, rule 2). */
    val postedBoot: String? = null,
    val postedAt: Long = 0,
    /** What goes with it. Their bytes are kept until the agent has accepted the message. */
    val files: List<app.talaria.attach.Attached> = emptyList(),
    /** #181: Cancel was tapped on an automatic compression retry: suppress final notice when settled. */
    val retryCancelled: Boolean = false,
    /** #181: clean compression deferrals already committed before this attempt of the same logical send. */
    val deferredAttempts: Int = 0,
    /** #181: confirmed last history row key before attempt 0 of this logical send ("" = empty/new session, null = unknown/fail-open). */
    val deferredBoundary: String? = null,
    /** #204: sent before the phone knew the chat's own model, and the agent hasn't said it yet: asked again before anything is posted. */
    val asksModel: Boolean = false,
)
