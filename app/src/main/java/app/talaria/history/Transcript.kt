package app.talaria.history

import app.talaria.api.HermesJson
import app.talaria.api.MessageDto
import app.talaria.links.Page
import app.talaria.links.Pages
import app.talaria.links.StepPages
import app.talaria.run.LogItem
import app.talaria.run.StepStatus
import app.talaria.run.verbFor
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/** A turn rebuilt from history: what you asked, what the agent did, what it answered. */
data class Turn(
    val key: String,
    val userKey: String?,
    val userText: String?,
    val userImages: Int = 0,
    /** The names of the text files that went with it. */
    val userFiles: List<String> = emptyList(),
    val log: List<LogItem>,
    val answer: String,
    val answerImages: Int = 0,
    val startedAt: Double?,
    val endedAt: Double?,
    /** #221: when the agent wrote its last row in it: when the reply was done. Null if that row doesn't say. */
    val repliedAtMs: Long? = null,
    /** #221: when the owner's words in it were sent: not [startedAt], which only says where it stands. Null: nobody knows, or they aren't the owner's. */
    val sentAtMs: Long? = null,
    /** The pages this turn's web steps returned. */
    val pages: Pages = Pages.None,
    /** Its last row is reply text: nothing came after it. */
    val endsWithAnswer: Boolean = false,
    /** Hermes's own line about a failed task. Shown, but it isn't a reply and never takes one's place. */
    val notice: String = "",
    /** Hermes marks the row that starts a task; a steer's isn't marked. */
    val startsTask: Boolean = false,
    /** Kept by the phone from a task that failed or was stopped. */
    val cut: Boolean = false,
    /** A helper's result that Hermes wrote as a user row: words for the model, never the owner's. */
    val machine: Boolean = false,
    /** What such a result says, without what is only for the model (paths, its own instructions). */
    val result: String = "",
    /** A helper was sent off in this turn and its result isn't in the chat (yet). It can also be lost. */
    val helperOut: Boolean = false,
    val helperIds: List<String> = emptyList(),
    /** #222: such a result says only that Hermes was cut off while the helper worked: nobody knows if it finished. */
    val lost: Boolean = false,
    /** #222: the step whose helpers' report this is ([SentOff.units]). */
    val report: String? = null,
    /** #222: Hermes never put it in the chat (busy for too long): it is the helper's own last message, only on this phone. */
    val fetched: Boolean = false,
    /** Its plan, from its own last `todo_list` row. None if that row can't be read: never an earlier one instead. */
    val plan: Plan? = null,
    /** #109: the files its `patch` steps recorded changing, one per file. Rows the phone only has shortened can't say. */
    val changes: List<FileChange> = emptyList(),
    /** #223: what the owner added to the task before it, while that worked: the same task goes on here. */
    val added: Boolean = false,
    /** #223: the task goes on in the next turn. */
    val goesOn: Boolean = false,
    /** #223: the model never answered its words (it failed, or was stopped first), here or later in the chat. */
    val unanswered: Boolean = false,
    /** KEEP-3: [userText] is Hermes's own (work in the background, a repair of its own, a switch of model), not what the owner asked. */
    val fromHermes: Boolean = false,
    /** 0.0.9: of the pictures that went with it, those its row names, by the hash of their bytes ([app.talaria.attach.SentPictures]). */
    val userPictures: List<String> = emptyList(),
) {
    /** What can be read without opening the log: the reply, or the last thing the agent said while working if there is none. */
    val readable: String get() = answer.ifBlank { (log.lastOrNull { it is LogItem.Note } as? LogItem.Note)?.text.orEmpty() }
}

/**
 * READ-3: a step's call as the agent made it. Only read whole when its step is opened: it can be a whole file, and the row holds
 * the same words already.
 */
data class StepCall(private val tool: String, private val arguments: String?) {
    /** Nothing was asked beyond the tool itself. */
    val blank: Boolean get() = arguments.isNullOrBlank() || arguments.trim() == "{}"
    val whole: String by lazy { Transcript.whole(tool, arguments) }
}

object Transcript {
    private val primaryArgs = mapOf(
        "terminal" to "command", "web_search" to "query", "web_extract" to "urls", "read_file" to "path",
        "write_file" to "path", "patch" to "path", "search_files" to "pattern", "browser_navigate" to "url",
        "skill_view" to "name", "skills_list" to "category", "execute_code" to "code", "delegate_task" to "goal",
        "vision_analyze" to "question", "clarify" to "question", "image_generate" to "prompt",
    )
    private val fallbackKeys = listOf("query", "text", "command", "path", "name", "prompt", "code", "goal")

    /** Sort, de-duplicate and merge pages by message id. */
    fun merge(a: List<MessageDto>, b: List<MessageDto>): List<MessageDto> {
        val byKey = LinkedHashMap<String, MessageDto>()
        // A row from the phone's cache (shortened) never replaces the agent's full one.
        (a + b).forEach { if (it.talaria_cut == null || byKey[it.key].let { old -> old == null || old.talaria_cut != null }) byKey[it.key] = it }
        return byKey.values.sortedWith(compareBy<MessageDto> { it.numericId ?: Long.MAX_VALUE }.thenBy { it.timestamp ?: 0.0 })
    }

    fun overlaps(a: List<MessageDto>, b: List<MessageDto>): Boolean {
        val keys = a.mapTo(HashSet()) { it.key }
        return b.any { it.key in keys }
    }

    /** Tool names by call id: result rows don't always carry theirs. */
    fun toolNames(rows: List<MessageDto>): Map<String?, String> = rows.flatMap { (it.tool_calls as? JsonArray).orEmpty() }.mapNotNull { it as? JsonObject }.mapNotNull { c ->
        val id = (c["id"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
        (((c["function"] as? JsonObject)?.get("name") ?: c["name"]) as? JsonPrimitive)?.contentOrNull?.let { id to it }
    }.toMap()

    /**
     * Reads what [turns] asks of each row and the row then keeps: a step's result or arguments can be a whole file. For rows just fetched, off the main
     * thread: else the first screen to draw them does it.
     */
    fun readAhead(rows: List<MessageDto>) {
        val tools = toolNames(rows)
        for (m in rows) when (m.role) { // lazy: asking is enough
            "assistant" -> { m.callLabels; m.stepCalls }
            "tool" -> {
                m.step; m.plan
                val tool = tools[m.tool_call_id] ?: m.tool_name
                if (tool in StepPages.TOOLS) m.pages(tool)
                if ((m.tool_name ?: tool) == "patch" && m.talaria_cut == null) m.changes()
            }
        }
    }

    /** Told the rows each time [turns] runs (tests: not once for every word that streams in). */
    @Volatile internal var onTurns: ((List<MessageDto>) -> Unit)? = null

    fun turns(rows: List<MessageDto>): List<Turn> {
        onTurns?.invoke(rows)
        val out = mutableListOf<Turn>()
        val done = HashSet<String>() // helpers whose result is here
        var cur: Builder? = null
        var cutOff = false
        val answered = HashSet<String>() // turns with a row of the agent's that isn't Hermes's line about a failure
        val steps = mutableListOf<List<FileChange>>() // what each turn changed, step by step
        fun flush() { cur?.let { out += it.build(); steps += it.changes; if (it.answered) answered += it.key }; cur = null }
        // [timed]: words that came after a report in one row have its time, not their own.
        for ((m, timed) in rows.flatMap { r -> HelperRows.apart(r).mapIndexed { i, m -> m to (i == 0) } }) {
            if (m.hidden) continue
            val cutBefore = cutOff
            cutOff = m.role == "assistant" && m.finish_reason == "length"
            when (m.role) {
                "user" -> {
                    if (cutBefore && m.text.startsWith("[System: The previous response was cut off")) continue // Hermes to itself, right after a reply that hit the limit; never the owner's
                    flush()
                    if (HelperRows.early(m)) continue // #222: the helpers' list says it now, and the full report again
                    val steer = AddedRows.words(m) // #223: without Hermes's marker around it
                    val read = app.talaria.attach.Parts.read(steer ?: JobWords.asked(m.text), m.imageCount) // the owner's own words, without the files' contents and the agent's paths
                    val ended = HelperRows.ended(m)
                    val machine = m.display_kind == "async_delegation_complete" || m.display_kind == "process_complete"
                    // #159: a row can hold a picture and also name where the agent keeps it: that is one picture.
                    // A result ends the task before it as a new question would, and is nobody's question. #185: a helper's is an agent's reply.
                    cur = (if (machine) Builder(m.key, m.key, null, 0, m.timestamp).also { it.lost = m.display_kind == HelperRows.KIND && HelperRows.lost(m.text); it.report = ended.firstOrNull(); it.result = if (m.display_kind == HelperRows.KIND) ReplyMarkers.clean(helperResult(m.text)) else m.text.trim(); it.startsTask = true; it.machine = true }
                        else Builder(m.key, m.key, read.text, maxOf(m.imageCount, read.pictures), m.timestamp, read.files, read.hashes).also { it.startsTask = m.display_kind == "internal_notification"; if (!(it.startsTask && hermesOwn(m.text)) && timed && !HelperRows.reportFirst(m)) it.sent = m.timestamp; it.added = steer != null; it.fromHermes = steer == null && byHermes(m, read.text) })
                    done += ended
                }
                "assistant" -> {
                    val b = cur ?: Builder("a-${m.key}", null, null, 0, m.timestamp).also { cur = it }
                    b.end = m.timestamp ?: b.end; b.replied = m.timestamp
                    val reasoning = (m.reasoning ?: m.reasoning_content)?.takeIf { it.isNotBlank() }
                    if (reasoning != null) b.log += LogItem.Thought("th-${m.key}", reasoning)
                    val calls = (m.tool_calls as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
                    val text = ReplyMarkers.clean(m.text) // #185: the agent's words without the model's citation markers
                    if (text.trim() == "[SILENT]" && m.tool_calls !is JsonArray) { b.endsWithAnswer = true; continue } // how Hermes writes down an empty reply: an end all the same
                    if (!m.failedTurn) b.answered = true
                    if (m.failedTurn) { b.notice = text.trim(); b.endsWithAnswer = false; continue }
                    if (calls.isNotEmpty() || text.isNotBlank() || m.imageCount > 0) b.endsWithAnswer = calls.isEmpty()
                    if (calls.isNotEmpty()) {
                        // Text beside tool calls is commentary: a note in the log, not the answer.
                        if (text.isNotBlank()) b.log += LogItem.Note("n-${m.key}", text.trim())
                        calls.forEachIndexed { i, c ->
                            val name = callName(c)
                            val id = (c["id"] as? JsonPrimitive)?.contentOrNull ?: "${m.key}-$i"
                            b.log += LogItem.Tool(id, name, m.callLabels[i], StepStatus.Ok, helper = name == "delegate_task", noResult = true, call = m.stepCalls[i], row = "${m.key}-$i")
                        }
                    } else if (text.isNotBlank() || m.imageCount > 0) {
                        if (b.answer.isNotBlank() && text.isNotBlank()) b.answer.append("\n\n")
                        b.answer.append(text.trim())
                        b.answerImages += m.imageCount
                        // Hit the length limit: cut off, unless Hermes went on (its next part is another row, and decides again).
                        b.cut = m.finish_reason == "length"
                    }
                }
                "tool" -> {
                    val b = cur ?: continue
                    b.end = m.timestamp ?: b.end; b.replied = m.timestamp
                    b.endsWithAnswer = false
                    val idx = b.log.indexOfLast { it is LogItem.Tool && (it.id == m.tool_call_id || (m.tool_call_id == null && it.tool == m.tool_name)) }
                    if (m.tool_name == "todo_list") b.plan = m.plan
                    // #109: also a row whose call isn't here (as for plans). One the phone only has shortened can't say.
                    if ((m.tool_name ?: (b.log.getOrNull(idx) as? LogItem.Tool)?.tool) == "patch" && m.talaria_cut == null) b.changes += m.changes()
                    if (idx >= 0) {
                        val t = b.log[idx] as LogItem.Tool
                        if (t.tool in StepPages.TOOLS) b.pages += m.pages(t.tool)
                        if (t.tool == "delegate_task" || t.tool == "tool_call") HelperRows.sent(m.text)?.let { b.sentOff += it.units }
                        val s = m.step
                        val command = verbFor(t.tool) == "Ran"
                        b.log[idx] = t.copy(output = s.preview, status = if (s.failed) StepStatus.Fail else StepStatus.Ok, noResult = false,
                            nothing = command && s.nothing, unsure = s.unsure, exit = s.exit?.takeIf { command }?.let { "exit $it" }, why = if (s.failed || command) s.why else "",
                            fullKey = m.key.takeIf { s.length > s.preview.length || m.talaria_cut != null }, fullLength = s.length,
                            colours = if (m.talaria_cut == null && s.length == s.preview.length) Diff.spans(m.tool_name ?: t.tool, m.text, s.preview) else emptyList())
                        if (MissedApprovals.says(m, m.tool_name ?: t.tool)) { // CMP-1: in the words the live log has for it
                            b.log[idx] = (b.log[idx] as LogItem.Tool).copy(why = MissedApprovals.WORDS)
                            b.log.add(idx + 1, LogItem.You("missed-${m.key}", MissedApprovals.WORDS))
                        } else if (MissedQuestions.says(m, m.tool_name ?: t.tool)) b.log.add(idx + 1, LogItem.You("missed-${m.key}", MissedQuestions.WORDS)) // #145
                    }
                }
            }
        }
        flush()
        // #109: the whole task's changes go with its reply. A turn with no reply, no notice from Hermes and not cut short, followed
        // by the owner's next words, is most likely the same task steered: what it changed is counted with the reply after it.
        // One that failed (Hermes's notice), was cut short or answered (also with nothing to say, or only a picture) keeps its own: the next question may be another matter.
        var task = emptyList<FileChange>()
        val whole = out.mapIndexed { i, t ->
            val before = out.getOrNull(i - 1)
            val steered = before != null && before.answer.isBlank() && !before.endsWithAnswer && before.notice.isBlank() && !before.cut && !t.startsTask && !t.machine
            val carried = if (steered) task else emptyList()
            task = carried + steps[i] // not t.changes: once merged, their order is lost, and a name given to another file since can't be told apart
            if (carried.isEmpty()) t else t.copy(changes = RecordedChanges.merge(task))
        }
        // A turn that didn't answer, followed by the owner's next words and a newer plan: most likely the same task, steered. Its older plan isn't shown.
        return whole.mapIndexed { i, t ->
            val next = out.getOrNull(i + 1)
            val t0 = t.copy(goesOn = next?.added == true, unanswered = t.notice.isNotBlank() && t.key !in answered && out.drop(i + 1).none { it.key in answered })
            val t1 = if (t0.plan != null && !t.endsWithAnswer && next != null && next.plan != null && !next.startsTask && !next.machine) t0.copy(plan = null) else t0
            if (t1.helperOut && t1.helperIds.all { it in done }) t1.copy(helperOut = false) else t1
        }
    }

    /** The label of each of a row's tool calls. Kept by the row ([MessageDto.callLabels]): the arguments can hold a whole file. */
    internal fun callLabels(m: MessageDto): List<String> = (m.tool_calls as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty().map { c ->
        val fn = c["function"] as? JsonObject
        preview(callName(c), (fn?.get("arguments") as? JsonPrimitive)?.contentOrNull)
    }

    /** READ-3: the calls themselves, for the whole command. Kept by the row as the labels are. */
    internal fun stepCalls(m: MessageDto): List<StepCall> = (m.tool_calls as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty().map { c -> StepCall(callName(c), ((c["function"] as? JsonObject)?.get("arguments") as? JsonPrimitive)?.contentOrNull) }

    private fun callName(c: JsonObject) = ((c["function"] as? JsonObject)?.get("name") as? JsonPrimitive)?.contentOrNull ?: (c["name"] as? JsonPrimitive)?.contentOrNull ?: "tool"

    /** What a helper's result says. Its first line names the batch, its last ones a path on the agent: neither is for the owner. */
    fun helperResult(text: String): String {
        if (HelperRows.lost(text)) return NO_REPORT // #222: what follows is Hermes's log, with paths
        return headings(HelperRows.words(text)).trim()
    }

    /** Hermes's line over each helper's result (agent/completion_notices/rendering.py): `--- ✓ TASK 1/3: the goal  (status=completed, api_calls=4, 6.2s) ---`. */
    internal val taskLine = Regex("""^--- (?:\S )?TASK (\d+)/(\d+)(?:: ([\s\S]*?))? +\(status=([^,)\n]*)([^\n]*)\) ---$""", RegexOption.MULTILINE)

    /** #222: it has the report of one helper at least. */
    internal fun hasTask(text: String) = taskLine.containsMatchIn(text)
    /** #222: where the agent's name isn't at hand: copied, found, in the outline. */
    const val NO_REPORT = "No report. The agent restarted while this helper worked. Nobody knows if it finished."

    /** READ-18: in the owner's words: "2 of 3 · count the files", nothing over the only one; and whether it didn't finish. */
    private fun headings(text: String): String = taskLine.replace(text) { m ->
        val (n, of, goal, status, more) = m.destructured
        val done = (status == "completed" || status == "success") && "TRUNCATED" !in more // cut off at its own limit: Hermes marks that one ⚠
        val said = listOfNotNull(if (of == "1") null else "$n of $of", app.talaria.links.WebAddress.plain(goal, 120).takeIf { of != "1" && it.isNotEmpty() }, "Didn't finish".takeIf { !done })
        if (said.isEmpty()) "" else said.joinToString(" · ") + "\n"
    }

    fun preview(tool: String, arguments: String?): String {
        if (arguments.isNullOrBlank()) return tool
        val o = runCatching { HermesJson.parseToJsonElement(arguments).jsonObject }.getOrNull() ?: return oneLine(arguments)
        val s = when (val v = asked(tool, o)) {
            is JsonPrimitive -> v.contentOrNull
            is JsonArray -> (v.firstOrNull() as? JsonPrimitive)?.contentOrNull
            else -> null
        } ?: return tool
        return oneLine(s).ifBlank { tool }
    }

    /** What the step was asked: the one of its arguments that says what it is about. */
    private fun asked(tool: String, o: JsonObject): kotlinx.serialization.json.JsonElement? = questions(tool, o) ?: (primaryArgs[tool]?.takeIf { o.containsKey(it) } ?: fallbackKeys.firstOrNull { o.containsKey(it) })?.let { o[it] }

    /** Hermes v1.0.0 asks the owner with a list, `{"questions": [{"question": …}]}`; before that with one `question`. */
    private fun questions(tool: String, o: JsonObject): JsonArray? =
        if (tool != "clarify") null
        else (o["questions"] as? JsonArray)?.mapNotNull { q -> ((q as? JsonObject)?.get("question") as? JsonPrimitive)?.takeIf { !it.contentOrNull.isNullOrBlank() } }?.takeIf { it.isNotEmpty() }?.let { JsonArray(it) }

    /** READ-3: the same as the agent wrote it, whole; with no argument that says it, all of them. */
    internal fun whole(tool: String, arguments: String?): String {
        if (arguments.isNullOrBlank()) return ""
        val o = runCatching { HermesJson.parseToJsonElement(arguments).jsonObject }.getOrNull() ?: return arguments
        if (o.isEmpty()) return ""
        return when (val v = asked(tool, o)) {
            is JsonPrimitive -> v.contentOrNull.orEmpty()
            is JsonArray -> v.joinToString("\n") { (it as? JsonPrimitive)?.contentOrNull ?: it.toString() }
            else -> arguments
        }
    }

    private fun oneLine(s: String) = s.replace(Regex("\\s+"), " ").trim().let { if (it.length > 200) StepOutput.clip(it, 197) + "..." else it }

    /**
     * #221: a question Hermes wrote itself, about a card on its board (`locales/`, `[kanban] …`) or work in the background
     * (`gateway/run_notifications.py`, `INTERNAL_NOTIFICATION_FOOTER`). Its mark `internal_notification` can't tell: every message sent as a task has it.
     */
    private fun hermesOwn(text: String) = text.startsWith(BOARD) || text.trimEnd().substringAfterLast('\n').startsWith("$NOTICE — generated by the Hermes gateway")
    private const val BOARD = "[kanban] "
    private const val NOTICE = "[INTERNAL NOTIFICATION"
    private const val SYSTEM = "[System:"

    /**
     * KEEP-3: a user row nobody typed. `[System:` is kept by Hermes for its own notices (`hermes_cli/web_routers/sessions.py`); a kind
     * other than these is one of its timeline's (`auto_continue`, `model_switch`). A job's instructions stay if they can't be told from its words.
     */
    private fun byHermes(m: MessageDto, shown: String) = hermesOwn(m.text) && m.display_kind == "internal_notification" || m.text.trimStart().startsWith(SYSTEM) ||
        m.display_kind.orEmpty() !in setOf("", "internal_notification", "steer") || JobWords.instructions(shown)

    /** [text], sent as a message, would be read back here as something else than the owner's own words: a notice of Hermes's, a job's instructions, something attached.
     * Nor does it begin with one of Hermes's marks written another way ("[SYSTEM:", "[ Kanban ]"): not read so here, but by a model, perhaps. */
    internal fun notTheirWords(text: String): Boolean = squeezed(text).let { t -> marks.any { t.startsWith(it) } } || listOf(null, "internal_notification").any { kind ->
        turns(listOf(MessageDto(id = kotlinx.serialization.json.JsonPrimitive(1), role = "user", content = kotlinx.serialization.json.JsonPrimitive(text), display_kind = kind))).singleOrNull()
            .let { it == null || it.userText != text || it.fromHermes || it.machine || it.added || it.userImages > 0 || it.userFiles.isNotEmpty() }
    }

    private fun squeezed(s: String) = s.filterNot { it.isWhitespace() || Character.isSpaceChar(it) }.lowercase()
    private val marks = listOf(BOARD, NOTICE, SYSTEM, JobWords.BEGINS).map(::squeezed)

    private class Builder(val key: String, val userKey: String?, val userText: String?, val userImages: Int, val start: Double?, val userFiles: List<String> = emptyList(), val userPictures: List<String> = emptyList()) {
        val log = mutableListOf<LogItem>()
        val answer = StringBuilder()
        val pages = mutableListOf<Page>()
        var answerImages = 0
        var end: Double? = start
        var replied: Double? = null
        var endsWithAnswer = false
        var notice = ""
        var cut = false
        var startsTask = false
        var added = false
        var fromHermes = false
        var answered = false
        var machine = false
        var result = ""
        var lost = false
        var report: String? = null
        var plan: Plan? = null
        /** When the owner sent it. */
        var sent: Double? = null
        val sentOff = mutableListOf<String>()
        val changes = mutableListOf<FileChange>()
        fun build() = Turn(key, userKey, userText, userImages, userFiles, log.toList(), answer.toString(), answerImages, start, end, replied?.let { (it * 1000).toLong() }, sent?.let { (it * 1000).toLong() }, if (pages.isEmpty()) Pages.None else Pages(pages), endsWithAnswer, notice, startsTask,
            cut = cut, machine = machine, result = result, helperOut = sentOff.isNotEmpty(), helperIds = sentOff.toList(), lost = lost, report = report, plan = plan, changes = RecordedChanges.merge(changes), added = added, fromHermes = fromHermes, userPictures = userPictures)
    }
}
