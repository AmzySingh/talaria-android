package app.talaria.chat

import app.talaria.history.StepOutput
import app.talaria.run.LogItem

/**
 * #117 (7) "Find in steps": the lines of one reply's step results that hold words chosen in it (a task steered mid-way is split over its replies). Only exact text
 * (case aside) in what the phone already has; nothing is fetched. A match is "matching results", never proof of a claim.
 */
object Evidence {
    /** One step's result as the phone has it; [whole] is false when only part of it is here (cut short, or only a preview). */
    data class Source(val step: LogItem.Tool, val text: String, val whole: Boolean)

    /** A matching line ([number] counts from 1) with up to [AROUND] lines either side; [at] is where the words start in [text]. */
    data class Hit(val step: LogItem.Tool, val number: Int, val before: List<String>, val text: String, val at: Int, val after: List<String>)

    /**
     * What was found for [words]: at most [MAX_HITS] of [total] lines, in step order; [partial] of [steps] results aren't whole here.
     * [oneLine] is false for words over several lines (a selection joins its paragraphs with a line break): no line can hold them, so they aren't looked for.
     */
    data class Found(val words: String, val hits: List<Hit>, val total: Int, val partial: Int, val steps: Int, val oneLine: Boolean = true, val missing: Int = 0)

    const val MAX_HITS = 20
    const val AROUND = 1
    /** A line longer than this shows only the part around the words (or its start, for a line around them). */
    const val LINE_MAX = 240

    /**
     * A step's result as [ChatModel.stepOutput] gives it ([cutFrom]: only the phone's shortened copy). It is whole only when
     * all of it is here: not the phone's shortened copy, not the log's preview of a longer one whose full row isn't loaded,
     * and not the live stream's previews ([previews]: the turn's steps came only from the stream). Only what Show all can show
     * is looked through (its first [StepOutput.MAX_SHOWN] characters): beyond that it is cut short too. A history call with no
     * result row ([LogItem.Tool.noResult]) has none of it here: never whole, though its length is 0 (second review).
     */
    fun source(step: LogItem.Tool, text: String, cutFrom: Int?, previews: Boolean): Source {
        val shown = StepOutput.clip(text, StepOutput.MAX_SHOWN)
        return Source(step, shown, !step.noResult && !previews && cutFrom == null && shown.length == text.length && text.length >= step.fullLength)
    }

    fun find(words: String, sources: List<Source>): Found {
        val w = words.trim()
        val oneLine = '\n' !in w && '\r' !in w
        val hits = mutableListOf<Hit>()
        var total = 0
        if (w.isNotEmpty() && oneLine) for (s in sources) {
            val lines = s.text.lines()
            lines.forEachIndexed { i, line ->
                val at = line.indexOf(w, ignoreCase = true)
                if (at < 0) return@forEachIndexed
                total++
                if (hits.size < MAX_HITS) {
                    val (text, shownAt) = around(line, at, w.length)
                    hits += Hit(s.step, i + 1, lines.subList((i - AROUND).coerceAtLeast(0), i).map(::start), text, shownAt,
                        lines.subList(i + 1, (i + 1 + AROUND).coerceAtMost(lines.size)).map(::start))
                }
            }
        }
        val missing = sources.count { it.step.noResult }
        return Found(w, hits, total, sources.count { !it.whole } - missing, sources.size, oneLine, missing)
    }

    /**
     * A long line's part around the words, with … where it was cut; and where the words start in it. Words longer than
     * [LINE_MAX] are shown whole, from where they start (round 1: the part started after them, and drawing it crashed).
     */
    private fun around(line: String, at: Int, length: Int): Pair<String, Int> {
        if (line.length <= LINE_MAX) return line to at
        val keep = ((LINE_MAX - length) / 2).coerceAtLeast(0)
        val from = (at - keep).coerceIn(0, (line.length - LINE_MAX).coerceAtLeast(0)).coerceAtMost(at)
        val to = (from + maxOf(LINE_MAX, at - from + length)).coerceAtMost(line.length)
        val lead = if (from > 0) "…" else ""
        return lead + line.substring(from, to) + (if (to < line.length) "…" else "") to at - from + lead.length
    }

    private fun start(line: String) = if (line.length <= LINE_MAX) line else app.talaria.history.StepOutput.clip(line, LINE_MAX) + "…"

    /** What the panel says above the lines: nothing found, the first N of more, and that some results aren't (all) here. */
    fun notes(f: Found): List<String> = buildList {
        if (!f.oneLine) { add("Choose words from one line to look for them."); return@buildList }
        if (f.total == 0) add("No matching lines in this reply's steps.")
        else if (f.total > f.hits.size) add("Showing the first ${f.hits.size} of ${f.total} matching lines.")
        if (f.partial > 0) add(
            when {
                f.steps == 1 -> "The result of this reply's step is"
                f.partial == f.steps -> "The results of all ${f.steps} of this reply's steps are"
                f.partial == 1 -> "The result of 1 of this reply's ${f.steps} steps is"
                else -> "The results of ${f.partial} of this reply's ${f.steps} steps are"
            } + " cut short on this phone, so a matching line may be missing.",
        )
        if (f.missing > 0) add(
            when {
                f.steps == 1 -> "The result of this reply's step isn't"
                f.missing == f.steps -> "The results of all ${f.steps} of this reply's steps aren't"
                f.missing == 1 -> "The result of 1 of this reply's ${f.steps} steps isn't"
                else -> "The results of ${f.missing} of this reply's ${f.steps} steps aren't"
            } + " on this phone (the history has no result for it), so a matching line may be missing.",
        )
    }
}
