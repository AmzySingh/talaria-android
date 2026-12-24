package app.talaria.chat

/** #53: a long shell command as the owner reads it on an approval card. Only for showing: what is copied or run is the original. */
object CommandLines {
    /**
     * The command split after each top-level `&&`, `||`, `;` and `|`, one piece per line. Null when there is nothing to
     * split, or when splitting could mislead: a quote left open, a here-doc, `$( )`, `${ }`, backticks, `|&`, a `#` (it may
     * start a comment) or a line break of its own.
     */
    fun split(cmd: String): List<String>? {
        // What it can't be sure to read (a here-doc, $( ), ${ }, backticks, |&, >|, brackets, [[ ]], $'', a comment, a line break): as it is.
        if ('\n' in cmd || "<<" in cmd || '`' in cmd || "$(" in cmd || "\${" in cmd || "|&" in cmd || '#' in cmd ||
            ">|" in cmd || '(' in cmd || ')' in cmd || "[[" in cmd || "$'" in cmd) return null
        val out = mutableListOf<String>()
        var start = 0; var i = 0; var quote: Char? = null
        while (i < cmd.length) {
            val c = cmd[i]
            if (quote != null) {
                if (c == '\\' && quote == '"') { i += 2; continue }
                if (c == quote) quote = null
                i++; continue
            }
            when {
                c == '\\' -> { i += 2; continue }
                c == '\'' || c == '"' -> quote = c
                cmd.startsWith("&&", i) || cmd.startsWith("||", i) -> { out += cmd.substring(start, i + 2).trim(); i += 2; start = i; continue }
                c == ';' || c == '|' -> { out += cmd.substring(start, i + 1).trim(); start = i + 1 }
            }
            i++
        }
        if (quote != null) return null
        cmd.substring(start).trim().takeIf { it.isNotEmpty() }?.let { out += it }
        return out.takeIf { it.size > 1 && it.none { p -> p in setOf("&&", "||", ";", "|") } } // a piece that is only an operator: something odd, as it is
    }

    private val token = Regex("[^\\s;&|]+|[;&|]+")
    private val words = setOf("sudo", "rm", "-rf", "-fr", "reboot", "shutdown", ">", ">>", "dd", "chmod", "killall", "-delete")
    private val runners = setOf("sudo", "env", "nohup", "time", "xargs", "exec", "-exec", "do", "then")
    private val ofDocker = setOf("rm", "prune", "stop", "down")
    private val ofSystemctl = setOf("restart", "stop", "disable", "mask")
    private val looksAhead = setOf("rm", "chown", "kill", "docker", "podman", "docker-compose", "systemctl", "git")
    private val hardKill = setOf("-9", "-KILL", "-SIGKILL")
    private val hardPush = setOf("--force", "-f", "--force-with-lease")
    private val intoShell = Regex("""\|&?\s*((sudo|env)\s+)?([\w./]*/)?(ba|z|da|k)?sh(?![\w./-])""")
    private val shellFirst = Regex("""^\s*((sudo|env)\s+)?([\w./]*/)?(ba|z|da|k)?sh(?![\w./-])""")
    /** A `>` with something against it, not an arrow (->, =>), `2>&1` or a way to nowhere. */
    private val stuckInto = Regex("""(?<![-=<>])>>?(?![>&=]|\s|/dev/null|$)""")
    /** Commands that only say or look for what is in quotes after them. */
    private val saysOnly = Regex("""^\s*(echo|printf|grep|git\s+commit)\s""")
    private val withR = Regex("-[a-zA-Z]*[rR][a-zA-Z]*")
    private val withBigR = Regex("-[a-zA-Z]*R[a-zA-Z]*")
    private val quoted = Regex("\"[^\"]*\"|'[^']*'")

    /** Where [line] has words that change or remove things for good, or let more through (#192, DEC-6): shown in bold. */
    fun risky(line: String): List<IntRange> = risky(listOf(line)).first()

    /**
     * The same for a command shown as [lines] ([split]): a `|` at the end of one can lead into a shell on the next. In doubt a word
     * is bold; only what `echo`, `grep` or `git commit` has in quotes isn't, and only in a command that hands nothing on.
     */
    fun risky(lines: List<String>): List<List<IntRange>> {
        val handsOn = lines.any { l -> l.any { it == '|' || it == '>' || it == '`' || it == '\n' } || "$(" in l }
        return lines.mapIndexed { n, line ->
            val out = (words(line) + stuckInto.findAll(line).map { it.range } + intoShell.findAll(line).map { it.range }).toMutableList()
            if (n > 0 && lines[n - 1].endsWith("|") && !lines[n - 1].endsWith("||")) shellFirst.find(line)?.let { out += it.range }
            if (line.endsWith("|") && !line.endsWith("||") && lines.getOrNull(n + 1)?.let(shellFirst::containsMatchIn) == true) out += line.lastIndex..line.lastIndex
            val said = if (handsOn || !saysOnly.containsMatchIn(line)) emptyList() else quoted.findAll(line).map { it.range }.toList()
            out.filter { r -> said.none { r.first in it && r.last in it } }.distinct().sortedBy { it.first }
        }
    }

    private class Word(val at: IntRange, val core: String, val first: Boolean, /** Which simple command of the line it is in. */ val part: Int)

    /** The words of [line] without the quotes and brackets against them. */
    private fun read(line: String): List<Word> {
        val out = mutableListOf<Word>(); var part = 0; var end = 0; var starts = true
        for (t in token.findAll(line)) {
            if ('\n' in line.substring(end, t.range.first)) { part++; starts = true }
            end = t.range.last + 1
            if (t.value[0] in ";&|") { part++; starts = true; continue }
            val lead = t.value.takeWhile { it in "\"'({`$\u200E" }.length
            val core = t.value.drop(lead).trimEnd('"', '\'', ')', '}', '`', '\u200E')
            if (core.isEmpty()) continue
            val from = t.range.first + lead
            out += Word(from until from + core.length, core, starts || lead > 0, part)
            starts = core in runners || (starts && '=' in core)
        }
        return out
    }

    private fun words(line: String): List<IntRange> {
        val all = read(line); val out = mutableListOf<IntRange>()
        val done = HashSet<Pair<Int, String>>() // the first of a kind has looked at all that follows it already: a thousand "rm" isn't a million looks
        for ((n, w) in all.withIndex()) {
            val name = if (w.first) w.core.substringAfterLast('/') else w.core // /bin/rm runs rm; /backup/rm as an argument is a name
            val rest by lazy(LazyThreadSafetyMode.NONE) { all.subList(n + 1, all.size).takeWhile { it.part == w.part } }
            if (w.core in words || name in words || w.core.lowercase() in setOf("drop", "truncate") || (name == "mkfs" || name.startsWith("mkfs."))) out += w.at
            if (name in looksAhead && done.add(w.part to name)) when (name) {
                "rm" -> rest.filter { it.core == "--recursive" || withR.matches(it.core) }.forEach { out += it.at }
                "chown" -> rest.filter { it.core == "--recursive" || withBigR.matches(it.core) }.takeIf { it.isNotEmpty() }?.let { f -> out += w.at; f.forEach { out += it.at } }
                "kill" -> rest.filter { it.core in hardKill }.takeIf { it.isNotEmpty() }?.let { f -> out += w.at; f.forEach { out += it.at } }
                "docker", "podman", "docker-compose" -> rest.firstOrNull { it.core in ofDocker }?.let { out += it.at }
                "systemctl" -> if (rest.firstOrNull()?.core == "stop") out += w.at.first..rest[0].at.last else rest.firstOrNull { it.core in ofSystemctl }?.let { out += it.at }
                "git" -> if (rest.any { it.core == "push" }) rest.filter { it.core in hardPush }.takeIf { it.isNotEmpty() }?.let { f -> out += rest.first { it.core == "push" }.at; f.forEach { out += it.at } }
            }
        }
        return out
    }
}
