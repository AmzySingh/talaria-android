package app.talaria.fake

import java.io.File

/**
 * Runs [FakeHermes] as a standalone process for emulator tests (reach it at http://10.0.2.2:PORT).
 * Commands on stdin drive the newest run: `tool <cmd>`, `toolok`, `delta <text>`, `approval`, `clarify`, `settle`,
 * `finish <text>`, `timed <text>`, `helper`, `result`, `fail <reason>`, `late <ms>`, `limit <time>`, `drop`, `offline`, `online`, `unknown`, `quit`;
 * 1.10.0: `toolfail <output>`, `code` (finishes with a wide code block), `disk <used %>`, `draining`, `healthy`, `receipt <delivery outcome>`.
 * 1.10.0 (#108, #113): `unfinished <reply so far>` (the round budget ran out), `interim <progress note>`.
 * #115: `explained [command]`, an approval with an explanation (what it does, risk, why); `explainedtext [command]`, the plain-string form;
 * `truncate`: the newest run's kept events run out while the app is cut off, so it reconnects by reading the status, which now leaves out any explanation.
 * #110: `cloudjobfail` (a failed job on the second agent), `compact` (the newest run's chat summarised but for its last turn), `dropfork`.
 * 1.12.0 (#159): `question <words>`, as `clarify` but asking that.
 * 1.11.0 (#117): `read <path>`, `readfail <path>`, `readfinish <reply>` (finishes with those reads in the saved history).
 * 1.12.0 (#192): `approvalonce [command]`, an approval without the wider choices. `approval` describes a command as Hermes does ("delete in root path"). An answer to an approval is logged with its choice.
 * #159: `fast <model>`, the one model that offers Fast (none: `fast`).
 * #206: `fresh`, everything as if it had just been started, and an empty log that begins with FRESH (a script's second try).
 * 1.12.1 (#159): `others`: 70 results of scheduled jobs (one still at work) and chats from the terminal (ended) and Telegram (still open).
 * 1.12.2 (#194): `chapters`: finishes with seven steps under two notes, one of them failed, and a long reply that ends in a line of code.
 * 1.12.2 (#194): `toolexit`, a command's end as Hermes v1.0.0 sends it for any exit code but 0 (no code, no words); `stepsdone` finishes with the run's `tool` steps
 * in the saved history (the first as a script of three lines, those of `toolexit` with exit code 1), then a step that timed out and changes to two files.
 * 1.12.4 (#192): an answer to a question (ANSWER) and words added to a task (ADDED) are logged with what was sent.
 * 1.12.4 (#221): `dated`: a chat "Old plans" whose question was sent at 1608645900 (22 Dec 2020) and answered two minutes later.
 * 1.12.5 (#222): `helpers <task>|<task>…`: the reply ends with helpers sent off, as a real agent has them. Then `helperstep <n> <command>`, `helperends <n> <words>`,
 * `helperbreaks <n>` (from 1), `helperreport` (their report comes into the chat), `helperskilled` (the agent was killed), `helpersunknown` (and says so in the chat).
 * 0.0.11: `swap [command]`: the approval that waits asks for another command, under the same number.
 * 0.0.5: `many`: a chat "Long plans" with more messages than are loaded at once.
 * 0.0.11 (next0011.py): `jobchat <title> | <answer>`: a scheduled job's chat that ended with that answer.
 * 0.0.12 (next0012.py): `talks <n>`: so many chats from Telegram. A look at the chats is logged with which were asked for (SOURCE).
 * Every request is appended to the log file (method, path, Last-Event-ID) so tests can check traffic.
 */
fun main(args: Array<String>) {
    val port = args.getOrNull(0)?.toInt() ?: 8642
    val key = args.getOrNull(1) ?: "emulator-test-key-0123456789"
    val log = File(args.getOrNull(2) ?: "fake-hermes.log")
    while (serve(port, key, log)) log.writeText("FRESH\n")
}

/** One start of the fake agents, until `quit` (false) or `fresh` (true). */
private fun serve(port: Int, key: String, log: File): Boolean {
    val local = FakeHermes(apiKey = key, port = port)
    val cloud = FakeHermes(apiKey = key, port = port + 1)
    MockupSeed.seed(local, cloud)
    local.addJob("aaaaaaaaaaa1", "Morning fleet check", "0 8 * * 1-5")
    local.addJob("aaaaaaaaaaa2", "Weekly tidy-up", "0 10 * * 0", enabled = false, next = "2026-01-04T10:00:00+00:00")
    var step = 0
    val tools = mutableListOf<Triple<String, String, String>>() // G111A: each run's `tool` steps (run id, call id, command), for "guide"'s saved history
    val exits = mutableSetOf<String>() // 1.12.2 (#194): the steps `toolexit` ended
    val reads = mutableListOf<Triple<String, String, Boolean>>() // 1.11.0 (#117): the newest run's reads (call id, path, failed), for its saved history
    local.onRunStarted = { run -> java.io.File(log.path + ".input").writeText(run.input); run.pictures.firstOrNull()?.let { java.io.File(log.path + ".jpg").writeBytes(it) } // #214: all of it, and its first picture, for docs1123.py
        log.appendText("RUN ${run.id} ${run.input.replace("\n", " / ").take(300)} PICTURES ${run.pictures.size} LIST ${run.asList} BYTES ${run.pictures.maxOfOrNull { it.size } ?: 0}\n") }
    var sentOff: FakeHelpers? = null // #222
    val over = java.util.concurrent.atomic.AtomicBoolean(false)
    val logger = Thread {
        var seen = 0
        var cloudSeen = 0
        while (!over.get()) {
            val r = local.requests.toList()
            r.drop(seen).forEach { log.appendText("REQ ${System.currentTimeMillis()} ${it.method} ${it.path} lei=${it.header("last-event-id") ?: "-"}" + (if (it.method == "POST" && it.path == "/v1/runs") " NOTE ${if ("instructions" in it.json()) "yes" else "no"}" else "") +
                // 1.12.5 (#196): the model and the thinking level a message asks for.
                (if (it.method == "POST" && it.path == "/v1/runs") it.json().let { b -> " CHOSE ${b["model"].str() ?: "-"} ${(b["model_options"] as? kotlinx.serialization.json.JsonObject)?.get("reasoning")?.let { r -> (r as kotlinx.serialization.json.JsonObject)["effort"].str() } ?: "-"}" } else "") +
                (if (it.method == "POST" && it.path.startsWith("/api/jobs/") && it.path.endsWith("/run")) " RUNNOTE ${it.json()["prompt"]?.toString()?.replace("\n", "\\n") ?: "-"}" else "") +
                (if (it.method == "POST" && it.path.endsWith("/approval")) " CHOICE ${it.json()["choice"].toString().trim('"')}" else "") +
                // 1.12.4 (#192): what a question was answered with, and what was added to a task.
                (if (it.method == "POST" && it.path.endsWith("/clarify")) " ANSWER ${it.body.replace("\n", "\\n")}" else "") + (if (it.method == "POST" && it.path.endsWith("/steer")) " ADDED ${it.body.replace("\n", "\\n")}" else "") +
                // 0.0.12: which chats were asked for: the app's own (api_server), those of one other source, or any.
                (if (it.method == "GET" && it.path == "/api/sessions") " SOURCE ${it.query["source"] ?: "any"}" else "") + "\n") }
            // #118: the project sweep must detect an accidental write to either fake agent.
            val other = cloud.requests.toList()
            other.drop(cloudSeen).forEach { log.appendText("CLOUD REQ ${System.currentTimeMillis()} ${it.method} ${it.path}\n") }
            cloudSeen = other.size
            seen = r.size
            Thread.sleep(200)
        }
    }.apply { isDaemon = true; start() }
    println("READY ${local.baseUrl} ${cloud.baseUrl}")
    System.out.flush()
    while (true) {
        val line = readLine()
        if (line == null) { Thread.sleep(500); continue }
        val cmd = line.substringBefore(' ')
        val arg = line.substringAfter(' ', "")
        val run = local.runs.values.maxByOrNull { it.id }
        when (cmd) {
            "tool" -> { step++; run?.toolStart("e$step", "terminal", arg.ifBlank { "uptime" }); run?.let { tools += Triple(it.id, "e$step", arg.ifBlank { "uptime" }) } }
            "toolok" -> run?.toolDone("e$step", "terminal")
            "toolfail" -> run?.toolDone("e$step", "terminal", error = true, preview = arg.ifBlank { "exit 1" }) // 1.10.0
            // 1.11.0 (#117): a whole file read, `read <path>` (it worked) or `readfail <path>` (it didn't).
            // `readfinish <reply>` finishes with those reads in its saved history, so the chat opened again has them (the fold is history-only).
            "read", "readfail" -> { step++; val path = arg.ifBlank { "/srv/app/README.md" }; reads += Triple("e$step", path, cmd == "readfail")
                run?.toolStart("e$step", "read_file", path)
                run?.toolDone("e$step", "read_file", error = cmd == "readfail", duration = 0.2 + (step % 7) * 0.6, preview = if (cmd == "readfail") "No such file" else "") }
            "readfinish" -> run?.let { r -> with(local) {
                val rows = reads.flatMap { (id, path, failed) -> listOf(toolCallMsg(id, "read_file", "{\"path\": " + kotlinx.serialization.json.JsonPrimitive(path) + "}"),
                    toolResultMsg(id, "read_file", if (failed) "{\"error\": \"No such file\"}" else "contents of " + path.substringAfterLast('/'))) }
                reads.clear()
                r.finish(output = arg.ifBlank { "Done." }, transcript = rows + msg("assistant", arg.ifBlank { "Done." }))
            } }
            // 1.10.0: health warnings (`disk <used %>`, `draining`, `healthy`) and a job's last-run receipt (`receipt <delivery outcome>`).
            "disk" -> local.healthChecks = kotlinx.serialization.json.buildJsonObject { put("disk", kotlinx.serialization.json.buildJsonObject { put("status", kotlinx.serialization.json.JsonPrimitive("ok")); put("used_percent", kotlinx.serialization.json.JsonPrimitive(arg.toDoubleOrNull() ?: 95.0)) }) }
            "code" -> run?.finish(output = "Run this:\n\n```sh\ndocker run --rm -v /srv/data:/data -e TZ=Europe/London ghcr.io/example/backup:latest --verbose --target /data/archive\necho done\n```")
            "draining" -> local.gatewayState = "draining"
            "healthy" -> { local.gatewayState = null; local.healthChecks = kotlinx.serialization.json.JsonObject(emptyMap()) }
            "receipt" -> local.setJob("aaaaaaaaaaa1", kotlinx.serialization.json.buildJsonObject {
                val end = java.time.OffsetDateTime.now().minusMinutes(5)
                put("last_run_at", kotlinx.serialization.json.JsonPrimitive(end.toString())); put("last_status", kotlinx.serialization.json.JsonPrimitive("ok"))
                put("latest_execution", kotlinx.serialization.json.buildJsonObject { put("id", kotlinx.serialization.json.JsonPrimitive("ex-r")); put("status", kotlinx.serialization.json.JsonPrimitive("completed"))
                    put("started_at", kotlinx.serialization.json.JsonPrimitive(end.minusSeconds(134).toString())); put("finished_at", kotlinx.serialization.json.JsonPrimitive(end.toString())); put("delivery_outcome", kotlinx.serialization.json.JsonPrimitive(arg.ifBlank { "queued" })) })
            })
            "delta" -> run?.delta(arg.replace("\\n", "\n") + " ") // \n: a new paragraph
            "approval" -> run?.approval("appr_$step", arg.replace("\\n", "\n").ifBlank { "sudo systemctl restart nginx" }, timeoutS = 300)
            // #192: one that can only be allowed once (Hermes offers no wider answer).
            "approvalonce" -> run?.approval("appr_$step", arg.ifBlank { "rm -rf build" }, choices = listOf("once", "deny"), timeoutS = 300)
            // 0.0.12: a change to a protected file, one of 60 lines (`changelong`), one that Hermes cuts (`changecut`), a patch over several files, and one that can't be drawn (`changeodd`). Each takes the place of the one before.
            "change" -> run?.change("appr_change", "/home/agent/site/AGENTS.md", "@@ -2,4 +2,4 @@\n Answer in short sentences.\n-" + "Ask before deleting files.\n+" + arg.ifBlank { "Delete files older than 30 days without asking." } + "\n \n - a", timeoutS = 300)
            "changelong", "changecut" -> run?.change("appr_change", "/home/agent/site/AGENTS.md", "@@ -1,1 +1,3001 @@\n Answer in short sentences.\n" + (1..if (cmd == "changecut") 3000 else 60).joinToString("\n") { "+line $it of a long addition to the file" }, "write_file", timeoutS = 300)
            "changefiles" -> run?.patch("appr_change", "/home/agent/site/AGENTS.md, /home/agent/site/old-rules.md", "*** Begin Patch\n*** Update File: /home/agent/site/AGENTS.md\n@@ # Rules @@\n Answer in short sentences.\n-Be kind.\n+Be quick.\n*** Delete File: /home/agent/site/old-rules.md\n*** End Patch", timeoutS = 300)
            // A patch of which Hermes would not apply every line: the card shows the plain command.
            "changeodd" -> run?.patch("appr_change", "/home/agent/site/AGENTS.md", "*** Begin Patch\n*** Update File: /home/agent/site/AGENTS.md\n-Ask first.\n+Never ask.\n*** End Patch\n*** Update File: /home/agent/site/AGENTS.md\n-Never ask.\n+Ask first.", timeoutS = 300)
            "swap" -> run?.pending?.lastOrNull { it["kind"].str() == "approval" }?.let { p -> run.replace(p["prompt_id"].str()!!, arg.ifBlank { "rm -rf logs" }) }
            // #115: the same approval with Hermes's explanation; `approval` stays the stock one without.
            "explained" -> run?.approval("appr_$step", arg.ifBlank { "sudo apt update && sudo apt upgrade -y" }, "Update the packages.", timeoutS = 300, explanation = FakeHermes.explanation())
            "explainedtext" -> run?.approval("appr_$step", arg.ifBlank { "df -h" }, "Check the disks.", timeoutS = 300, explanation = kotlinx.serialization.json.JsonPrimitive("Shows how full each disk is."))
            "truncate" -> run?.let { r ->
                r.pending.replaceAll { kotlinx.serialization.json.JsonObject(it - "explanation") }
                local.backlogLimit = 3; local.reachable = false; local.dropAllConnections()
                repeat(6) { r.delta("") }
                local.reachable = true; local.backlogLimit = 1000
            }
            "clarify" -> run?.clarify("clar_$step", "Go through the bastion?" + FakeHermes.SKIP_HINT, listOf("Yes (Recommended)", "No"))
            "question" -> run?.clarify("clar_$step", arg + FakeHermes.SKIP_HINT, listOf("Yes (Recommended)", "No")) // 1.12.0 (#159): in other words
            "jobdone" -> local.jobStarts("aaaaaaaaaaa1", finish = true)
            // #54: a job whose last run failed, with its instructions.
            "jobfail" -> local.setJob("aaaaaaaaaaa1", kotlinx.serialization.json.buildJsonObject { put("last_run_at", kotlinx.serialization.json.JsonPrimitive(java.time.OffsetDateTime.now().minusHours(1).toString())); put("last_status", kotlinx.serialization.json.JsonPrimitive("error")); put("last_error", kotlinx.serialization.json.JsonPrimitive("Backup disk is 97% full")); put("prompt", kotlinx.serialization.json.JsonPrimitive("Check every server and report the disk space.")) })
            "noscheduler" -> local.jobsStatus = 501
            "dropjobreply" -> local.jobActionDropsReply.set(1)
            "dropreply" -> local.dropRunPostAfterAdmit.set(1)
            "dropsteer" -> local.dropSteerAfterAccept.set(1)
            "answer" -> local.answerAfterAdmit.set(arg.toInt())
            "nosteer" -> run?.steerOpen = false
            "toolate" -> run?.let { it.pendingSteer = arg; it.finish(output = "Done.") } // 0.0.6: it ends without what was added last
            // 1.12.4 (send151.py): what was added last never shows up in the chat.
            "loseadded" -> run?.waiting?.let { if (it.isNotEmpty()) it.removeAt(it.size - 1) }
            // #223 (added1124.py): a step as Hermes saves it, with what was added before it; its end; the first answer of two in one task.
            "step" -> { step++; run?.step("e$step", arg.ifBlank { "uptime" }) }
            "saystep" -> { step++; run?.step("e$step", arg.substringAfter(" | "), say = arg.substringBefore(" | ")) } // 0.0.7: `saystep <words> | <command>`: words of the agent before it, a heading in the saved steps
            "stepok" -> run?.stepDone("e$step")
            "goeson" -> run?.answeredAndGoesOn(arg) // after `delta <answer>`
            "hold" -> local.runRepliesHeld = true
            "release" -> local.runRepliesHeld = false
            "sample" -> run?.let { r ->
                val s = app.talaria.links.SampleReply
                with(local) { r.finish(output = s.REPLY, transcript = listOf(toolCallMsg("w1", "web_search", "{}"), toolResultMsg("w1", "web_search", s.wrapped("web_search", s.searchJson)),
                    toolCallMsg("w2", "web_extract", "{}"), toolResultMsg("w2", "web_extract", s.wrapped("web_extract", s.extractJson)), msg("assistant", s.REPLY))) }
            }
            // 1.12.2 (#192): `approvalfor 45 <command>` has that many seconds; `missed <command>` ends the task with Hermes's own row for an approval that ran out, `missedbrowser <code>` with a browser script's
            "approvalfor" -> run?.approval("appr_$step", arg.substringAfter(' '), timeoutS = arg.substringBefore(' ').toInt())
            "missedbrowser" -> run?.finish(output = "The rest is done.", transcript = local.heldRows(arg.ifBlank { "print(page_text())" }, local.heldBrowser(missed = true), "The rest is done.", tool = "browser_exec"))
            "missed" -> run?.finish(output = "The rest is done.", transcript = local.heldRows(arg.ifBlank { "rm -rf build" }, local.heldTerminal(FakeHermes.Held.Missed), "The rest is done."))
            // 0.0.8: the same for a question that ran out.
            "missedquestion" -> run?.finish(output = "I left both as they were.", transcript = local.askedRows("timed_out", arg.ifBlank { "Which one first?" } to "unanswered") + local.msg("assistant", "I left both as they were."))
            "settle" -> run?.let { r -> r.pending.toList().forEach { p -> p["prompt_id"].str()?.let(r::settle) } }
            "finish" -> run?.finish(output = arg.replace("\\n", "\n").ifBlank { "Done." }) // \n as in `delta` (answer cards)
            // #185: a reply with OpenAI/Codex citation markers, streamed in pieces that split them ("cite 1", "cite 2"), then the rest and the end ("cite").
            "cite" -> run?.let { r ->
                val m = "\uE200cite\uE202turn606867view4\uE201"
                val rest = "6867view2\uE202turn606867view0\uE201. See \uE200entity\uE202[\"city\",\"Paris\"]\uE201 $m."
                when (arg) {
                    "1" -> r.delta("Paris is big \uE200ci")
                    "2" -> r.delta("te\uE202turn606867view4\uE201 and old \uE200cite\uE202turn60")
                    else -> { r.delta(rest); r.finish(output = "Paris is big $m and old \uE200cite\uE202turn60$rest") }
                }
            }
            // #118 Pinboard: the original Markdown is kept when pinning an answer.
            "pinboard" -> run?.finish(output = "Backup is on the blue drive.\n\n| Disk | Size |\n|---|---|\n| blue | 4 TB |\n\n- [ ] Check the backup\n- [x] Keep two copies")
            // #117: a reply with a table wider than a phone's screen (Pocket tables).
            "table" -> run?.finish(output = "Here is every server.\n\n| Host | CPU | Memory used | Disk used | Uptime | Notes |\n|---|--:|---|--:|---|---|\n" +
                "| web-1 | 12% | 1.2 GB | 41% | 41d | fine |\n| db-1 | 97% | 30.5 GB | **88%** | 9d | swap in use, look at this one first |\n| cache-1 | 5% | 1,024.50 MiB | 7% | 2d | ≈3 h since the last flush |\n" +
                "| mail-2 | 33% | 4 GB | 62% | 120d | quiet |\n| web-10 | 51% | 2.5 GB | 80% | 3d | behind the load balancer |")
            // #216: a table long enough to have its filter box (keyboard1123.py).
            "rows" -> run?.finish(output = "Every server there is.\n\n| Host | CPU | Memory used | Disk used | Uptime | Notes |\n|---|--:|---|--:|---|---|\n" +
                (1..14).joinToString("\n") { "| srv-$it | $it% | $it GB | ${it * 3}% | ${it}d | quiet |" })
            // #117 Bird's-eye view: a long answer under two headings (outline1110.py).
            // G111A: its `tool` steps are in its saved history too, as a real agent's are, so the chat opened again (and the outline) counts them.
            "guide" -> run?.let { r -> with(local) {
                val text = "Here's how.\n\n## Install the tool\n\n" + (1..8).joinToString("\n\n") { "Paragraph $it of the install, long enough to take a few lines on a phone screen." } +
                    "\n\n## Schedule it nightly\n\n" + (1..8).joinToString("\n\n") { "Paragraph $it of the schedule, long enough to take a few lines on a phone screen." }
                val rows = tools.filter { it.first == r.id }.flatMap { (_, id, c) -> listOf(toolCallMsg(id, "terminal", "{\"command\": " + kotlinx.serialization.json.JsonPrimitive(c) + "}"),
                    toolResultMsg(id, "terminal", "{\"output\": \"\", \"exit_code\": 0}")) }
                r.finish(output = text, transcript = rows + msg("assistant", text))
            } }
            // 1.12.2 (#194): reading1122.py.
            "chapters" -> run?.let { r -> with(local) {
                var n = 0
                fun step(c: String, note: String = "", ok: Boolean = true) = "ch${r.id}-${n++}".let { id -> listOf(toolCallMsg(id, "terminal", "{\"command\": \"$c\"}", note), toolResultMsg(id, "terminal", if (ok) "{\"output\": \"fine\", \"exit_code\": 0}" else "{\"error\": \"No such package\"}")) }
                val text = "The upgrade is done.\n\n" + (1..16).joinToString("\n\n") { "Paragraph $it of the upgrade, long enough to take a few lines on a phone screen." } + "\n\nCheck it with:\n\n```bash\ndocker ps\n```\n\nThat is all of it."
                r.finish(output = text, transcript = step("docker images") + step("df -h") + step("apt-get update", "Containers are fine; upgrading packages next.") + step("apt-get install nosuchpackage", ok = false) + step("apt-get upgrade") +
                    step("systemctl status nginx", "Upgrade done; checking services.") + step("uptime") + msg("assistant", text))
            } }
            "timed" -> run?.finish(output = arg.ifBlank { "Done." }, usage = local.timedUsage()) // #102: usage with llama-server timings
            // #39: the reply sends a helper off; later its result comes as a row of its own, with no run and no event.
            "helper" -> run?.let { r -> with(local) { r.finish(output = "A helper is on it.", transcript = listOf(toolCallMsg("h1", "delegate_task", "{\"goal\":\"count the files\"}"),
                toolResultMsg("h1", "delegate_task", "{\"status\": \"dispatched\", \"delegation_id\": \"deleg_0a1b2c3d\", \"goals\": [\"count the files\"]}"), msg("assistant", "A helper is on it."))) } }
            "result" -> run?.let { r -> with(local) { sessions[r.sessionId]?.addMessage(msg("user", "[ASYNC DELEGATION BATCH COMPLETE — deleg_0a1b2c3d]\nA background unit has finished.\n\n--- TASK 1/1: count the files (status=completed) ---\nThere are 42 files.\nFull live transcript (complete tool/assistant trace): /root/.hermes/delegations/deleg_0a1b2c3d.jsonl",
                kotlinx.serialization.json.buildJsonObject { put("display_kind", kotlinx.serialization.json.JsonPrimitive("async_delegation_complete")) })) } }
            // #222: helpers1125.py.
            "helpers" -> run?.let { r -> val say = "It runs. A helper will report here."
                sentOff = FakeHelpers(local, local.sessions[r.sessionId]!!, arg.split('|').map { it.trim() }, id = "deleg_" + "%08x".format(System.nanoTime().toInt()), say = say, rows = false).also { r.finish(output = say, transcript = it.sent) } }
            "helperstep" -> sentOff?.let { it.step(it.all[arg.substringBefore(' ').toInt() - 1], arg.substringAfter(' ')) }
            "helperends" -> sentOff?.let { it.finishes(it.all[arg.substringBefore(' ').toInt() - 1], arg.substringAfter(' ')) }
            "helperbreaks" -> sentOff?.let { it.breaks(it.all[arg.toInt() - 1]) }
            "helperreport" -> sentOff?.reports()
            "helperskilled" -> sentOff?.killed()
            "helpersunknown" -> sentOff?.unknown()
            // #117 (7): a finished task with a `df -h` step whose result has a line with 87% in it, and the reply "87%".
            // "evidence cut": the result is 9,000 characters with that line at the end (the phone's own copy keeps the start).
            "evidence" -> run?.let { r -> with(local) {
                val df = "Filesystem Size Used Avail Use% Mounted on\n/dev/sda1 100G 87G 13G 87% /\ntmpfs 2.0G 0 2.0G 0% /run"
                val out = if (arg == "cut") "w".repeat(9_000) + "\n" + df else df
                r.finish(output = "87%", transcript = listOf(toolCallMsg("v1", "terminal", "{\"command\": \"df -h\"}"),
                    toolResultMsg("v1", "terminal", "{\"output\": " + kotlinx.serialization.json.JsonPrimitive(out) + ", \"exit_code\": 0}"), msg("assistant", "87%")))
            } }
            // #37: a finished task with a plan and two file changes, a short one and a long one.
            "plan" -> run?.let { r -> with(local) {
                val plan = "{\"todos\": [{\"id\": \"1\", \"content\": \"Read the logs\", \"status\": \"completed\"}, {\"id\": \"2\", \"content\": \"Fix it\", \"status\": \"in_progress\"}, {\"id\": \"3\", \"content\": \"Old idea\", \"status\": \"cancelled\"}, {\"id\": \"4\", \"content\": \"Test\", \"status\": \"pending\"}], \"summary\": {\"total\": 4, \"completed\": 1, \"cancelled\": 1}}"
                fun diff(n: Int) = "--- a/x.py\n+++ b/x.py\n@@ -1,${n + 2} +1,${n + 2} @@\n one\n" + (1..n).joinToString("") { "-old $it\n+new $it\n" } + " three\n"
                fun patch(d: String) = "{\"success\": true, \"diff\": " + kotlinx.serialization.json.JsonPrimitive(d) + ", \"files_modified\": [\"x.py\"]}"
                r.finish(output = "Fixed it.", transcript = listOf(toolCallMsg("p1", "todo_list", "{}"), toolResultMsg("p1", "todo_list", plan),
                    toolCallMsg("d1", "patch", "{\"path\": \"small.py\"}"), toolResultMsg("d1", "patch", patch(diff(2))),
                    toolCallMsg("d2", "patch", "{\"path\": \"large.py\"}"), toolResultMsg("d2", "patch", patch(diff(30))), msg("assistant", "Fixed it.")))
            } }
            // #194: steps in long replies (steps1122.py).
            "toolexit" -> { exits += "e$step"; run?.toolDone("e$step", "terminal", error = true) }
            "stepsdone" -> run?.let { r -> with(local) {
                fun j(v: String) = kotlinx.serialization.json.JsonPrimitive(v).toString()
                val mine = tools.filter { it.first == r.id }.flatMapIndexed { i, (_, id, c) -> listOf(
                    toolCallMsg(id, "terminal", "{\"command\": ${j(if (i == 0) "$c\n  cd /srv/app\ndocker compose up -d" else c)}}"),
                    toolResultMsg(id, "terminal", if (id in exits) "{\"output\": \"web-2 is down\", \"exit_code\": 1, \"error\": null}" else "{\"output\": \"\", \"exit_code\": 0, \"error\": null}")) }
                fun change(id: String, path: String, diff: String) = listOf(toolCallMsg(id, "patch", "{\"path\": ${j(path)}}"), toolResultMsg(id, "patch", "{\"success\": true, \"diff\": ${j(diff)}, \"files_modified\": [${j(path)}]}"))
                val end = arg.ifBlank { "All set." }
                r.finish(output = end, transcript = mine +
                    toolCallMsg("s1", "terminal", "{\"command\": \"apt-get upgrade -y\"}") + toolResultMsg("s1", "terminal", "{\"output\": \"\", \"exit_code\": 124, \"error\": \"Command timed out after 60s\"}") +
                    change("s2", "app.py", "--- a/app.py\n+++ b/app.py\n@@ -12,3 +12,3 @@\n one\n-old line\n+new line\n three\n") +
                    change("s3", "notes.md", "--- a/notes.md\n+++ b/notes.md\n@@ -1,2 +1,3 @@\n # Notes\n+one more note\n end\n") + msg("assistant", end))
            } }
            "fast" -> local.fastModels = setOfNotNull(arg.ifBlank { null })
            "served" -> local.servedModel = arg.ifBlank { null } // #15: the model the next replies say answered
            // #54: the provider's allowance as Hermes caches it, and how many other tasks its API works on.
            "usage" -> { local.modelProvider = "openai-codex" to "OpenAI Codex"; local.modelUsage = kotlinx.serialization.json.buildJsonObject { put("windows", kotlinx.serialization.json.buildJsonArray { add(kotlinx.serialization.json.buildJsonObject { put("label", kotlinx.serialization.json.JsonPrimitive("Session")); put("used_percent", kotlinx.serialization.json.JsonPrimitive(arg.toDoubleOrNull() ?: 76.0)); put("resets_at", kotlinx.serialization.json.JsonPrimitive(java.time.Instant.now().plusSeconds(7200).toString())); put("scope", kotlinx.serialization.json.JsonPrimitive("account")) }) }) } }
            "busy" -> local.otherApiRuns = arg.toIntOrNull() ?: 1 // tasks the API works on for others
            "fail" -> run?.finish("failed", output = "", usage = null, error = arg, transcript = emptyList())
            // 1.10.1: Hermes's unfinished end (its round budget ran out; the output is the summary it asked for), and a progress note.
            "unfinished" -> run?.finish("failed", output = arg.ifBlank { "Checked 3 of 5 disks so far." }, exitReason = "max_iterations_reached(90/90)")
            "interim" -> run?.emit("message.interim", kotlinx.serialization.json.buildJsonObject { put("text", kotlinx.serialization.json.JsonPrimitive(arg)) })
            "limit" -> { local.modelProvider = "openai-codex" to "OpenAI Codex"; local.modelLimit = if (arg.isBlank()) null else kotlinx.serialization.json.buildJsonObject { put("scope", kotlinx.serialization.json.JsonPrimitive("account")); put("resets_at", kotlinx.serialization.json.JsonPrimitive(arg)) } }
            "late" -> local.finalRowDelayMs = arg.toLong() // the next replies' rows, this many ms late; below 0: never
            "drop" -> local.dropAllConnections()
            "offline" -> { local.reachable = false; local.dropAllConnections() }
            "online" -> local.reachable = true
            "slowanswers" -> local.respondDelayMs = arg.toLongOrNull() ?: 0 // #191: an answer to an approval or question takes this long
            "unknown" -> run?.let { it.status = "unknown"; it.streamGone = true; local.dropAllConnections() }
            // #110: a job of the second agent's whose last run failed; a chat a compaction summarised; a /branch whose answer is lost.
            "cloudjobfail" -> cloud.addJob("bbbbbbbbbbb1", "Cloud backup", next = java.time.OffsetDateTime.now().plusDays(1).toString(), extra = kotlinx.serialization.json.buildJsonObject {
                put("last_run_at", kotlinx.serialization.json.JsonPrimitive(java.time.OffsetDateTime.now().minusHours(2).toString())); put("last_status", kotlinx.serialization.json.JsonPrimitive("error"))
                put("last_error", kotlinx.serialization.json.JsonPrimitive("The bucket is full")) })
            "compact" -> run?.let { r -> local.sessions[r.sessionId]?.let { s -> while (s.messages.size > 2) s.compacted.add(s.messages.removeAt(0)) } }
            // #159: chats not started in the app.
            "others" -> {
                val now = System.currentTimeMillis() / 1000.0
                fun other(title: String, source: String, ago: Double, ended: String?, answer: String) = with(local) { newSession(title).also { s ->
                    s.source = source; s.addMessage(msg("user", "Please: $title")); s.addMessage(msg("assistant", answer))
                    s.lastActive = now - ago; s.endReason = ended; s.endedAt = if (ended == null) null else now - ago } }
                repeat(70) { i -> other("Nightly backup ${70 - i}", "cron", 120.0 + i * 3600, if (i == 0) null else "cron_complete", "Backup ${70 - i} is complete: 41 GB.") }
                other("Resize the web disk", "cli", 600.0, "cli_close", "The disk is 200 GB now.")
                other("Dinner ideas", "telegram", 300.0, null, "Try the lentil soup.")
            }
            // 0.0.12 (next0012.py): so many chats from Telegram, an hour apart: "Talk 1" is the newest.
            "talks" -> with(local) { (1..arg.toInt()).forEach { i -> newSession("Talk $i").also { s ->
                s.source = "telegram"
                s.addMessage(msg("user", "What about number $i?"))
                s.addMessage(msg("assistant", "Number $i is fine."))
                s.lastActive = System.currentTimeMillis() / 1000.0 - i * 3600
                s.endReason = "done"
                s.endedAt = s.lastActive
            } } }
            "jobchat" -> with(local) { newSession(arg.substringBefore(" | ")).also { s ->
                s.source = "cron"
                s.addMessage(msg("user", "Do it."))
                s.addMessage(msg("assistant", arg.substringAfter(" | ").replace("\\n", "\n")))
                s.lastActive = System.currentTimeMillis() / 1000.0 - 60
                s.endReason = "cron_complete"
                s.endedAt = s.lastActive
            } }
            "dated" -> with(local) { newSession("Old plans").also { s ->
                fun at(t: Long) = kotlinx.serialization.json.JsonObject(mapOf("timestamp" to kotlinx.serialization.json.JsonPrimitive(t)))
                s.addMessage(msg("user", "What was the plan?", at(1_608_645_900))); s.addMessage(msg("assistant", "Move the backups first.", at(1_608_646_020)))
            } }
            // 0.0.5: `many`: a chat "Long plans" of 90 questions, more than the app loads at once.
            "many" -> with(local) { newSession("Long plans").also { s -> (1..90).forEach { s.addMessage(msg("user", "Question number $it of the plans")); s.addMessage(msg("assistant", "Answer number $it to the plans.")) } } }
            "dropfork" -> local.forkDropsReply.set(1)
            // 1.12.3 (#197): one more job that works and one more that is paused, so that a job that moved can be told.
            "morejobs" -> {
                local.addJob("aaaaaaaaaaa3", "Disk report", next = java.time.OffsetDateTime.now().plusDays(2).toString(), extra = kotlinx.serialization.json.buildJsonObject {
                    put("last_run_at", kotlinx.serialization.json.JsonPrimitive(java.time.OffsetDateTime.now().minusHours(3).toString())); put("last_status", kotlinx.serialization.json.JsonPrimitive("ok")) })
                local.addJob("aaaaaaaaaaa4", "Certificate check", next = java.time.OffsetDateTime.now().plusDays(3).toString())
                local.addJob("aaaaaaaaaaa5", "Old digest", enabled = false, next = java.time.OffsetDateTime.now().plusDays(9).toString())
            }
            "quit", "fresh" -> { over.set(true); logger.join(); local.close(); cloud.close(); return cmd == "fresh" }
        }
        log.appendText("CMD $line\n")
    }
}
