package app.talaria.run

import app.talaria.data.AgentConfig

/** A message sent as the app sends one ([RunRegistry.prepare], then [RunRegistry.begin]), for tests that start a task without a screen. */
fun RunRegistry.send(agent: AgentConfig, sessionId: String?, text: String, choice: ModelChoice): RunTracker =
    prepare(agent, sessionId, text, choice).also { begin(it) }

/** The task has ended, one way or another. */
val RunPhase.terminal: Boolean get() = this == RunPhase.Done || this == RunPhase.Failed || this == RunPhase.Cancelled

/** "Send after it finishes" as the chat does it ([RunTracker.queueWith]): queued in one write with the task's record. */
suspend fun RunHost.queue(t: RunTracker, text: String, onlyIfOk: Boolean = false): Boolean =
    t.queueWith(text, onlyIfOk) { q, ifOk -> try { persist(t.state.value.copy(queued = q, queuedIfOk = ifOk)); true } catch (_: java.io.IOException) { false } } == RunTracker.Queued.Yes
