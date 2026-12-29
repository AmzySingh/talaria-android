package app.talaria.run

/** How long the app waits for what, all in one place: tests set their own. */
data class Timing(
    /** #57: how long undo send waits. */
    val undoMs: Long = 5_000,
    val sendBackoffMs: List<Long> = listOf(1_000, 2_000, 4_000),
    val reconnectBackoffMs: List<Long> = listOf(1_000, 2_000, 4_000, 8_000, 15_000),
    val pollMs: Long = 3_000,
    val unknownPollMs: Long = 15_000,
    val unreachableAfterMs: Long = 120_000,
    val caughtUpShowMs: Long = 1_500,
    val caughtUpSettleMs: Long = 400,
    /** How long "is restarting" (503) is waited out before the send is reported as not sent (§7.11). */
    val restartWaitMs: Long = 5 * 60_000,
    /** #204: how long the agent gets for each small answer that a message waits for (its chat's model, its list of models). */
    val askMs: Long = 10_000,
    /** Off screen and failing this long: stop trying until the app is opened (no all-night service). */
    val backgroundGiveUpMs: Long = 15 * 60_000,
    /** A stream that stayed open this long was alive though the task said nothing: longer than its read timeout, so keepalives came. */
    val steadyMs: Long = 60_000,
    /** More than this between two failed tries off screen (the longest pause and a connection timing out are less): the phone slept. */
    val asleepMs: Long = 2 * 60_000,
    /** The reply isn't in the history yet: ask again after these. Few and growing, never a loop. */
    val answerGapsMs: List<Long> = listOf(300, 900, 2_500, 7_000),
    /** The same for a stopped or failed task, which often has no reply at all. */
    val endedGapsMs: List<Long> = listOf(600),
    /** A run the agent has just spoken of isn't there yet: asked again after these. */
    val confirmGapsMs: List<Long> = listOf(500, 1_000, 2_000, 4_000),
    /** #223: at least this between two looks at whether the agent has read what was added. */
    val lookGapMs: Long = 2_000,
    /** #181: automatic retry pauses when Hermes defers a run for concurrent context compression (~150 s across 6 retries). */
    val compressRetryMs: List<Long> = listOf(10_000L, 15_000L, 20_000L, 30_000L, 30_000L, 45_000L),
)
