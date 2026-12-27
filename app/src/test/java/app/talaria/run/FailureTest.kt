package app.talaria.run

import app.talaria.api.ModelOptions
import app.talaria.api.ProviderOption
import app.talaria.chat.ModelCatalog
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/** The exact texts real Hermes 0.23.4 and 0.23.5 gave in a sealed throwaway. */
class FailureTest {
    @Test fun eachStagedFailureIsToldApart() {
        val staged = mapOf(
            "HTTP 429: The usage limit has been reached" to Why.Limit,
            "Hermes hit repeated errors and stopped this turn … Details: usage_limit_reached: The usage limit has been reached" to Why.Limit,
            "Billing or credits exhausted: HTTP 429: The usage limit has been reached" to Why.Limit,
            "HTTP 429: Rate limit reached for requests per min (RPM): Limit 3, Used 3. Please try again in 20s." to Why.PerMinute,
            "HTTP 402: Insufficient credits. Add more." to Why.Credit,
            "HTTP 429: You exceeded your current quota, please check your plan and billing details." to Why.Credit,
            "HTTP 401: Incorrect API key provided: sk-fake****." to Why.BadKey,
            "HTTP 401: Your authentication token has expired. Please try signing in again." to Why.SignIn,
            "HTTP 401: Your authentication token has been invalidated. Please try signing in again." to Why.SignIn,
            "Codex auth is missing access_token. Run `hermes login`" to Why.SignIn,
            "No Codex credentials stored. Run `hermes auth`" to Why.SignIn,
            "HTTP 403: Your plan does not include access to this model." to Why.Plan,
            """HTTP 400: {"detail": "The 'gpt-5.5' model is not supported when using Codex with a ChatGPT account."}""" to Why.Plan,
            "HTTP 404: The model `gpt-5.5` does not exist or you do not have access to it." to Why.Gone,
            "content_policy_blocked: HTTP 400: This request was flagged" to Why.Refused,
            "This conversation has grown too long for gpt-5.5." to Why.TooLong,
            "Context compression is temporarily paused after a recent failed attempt. Try later." to Why.TooLong,
            "HTTP 500: Internal error" to Why.Down, "HTTP 503: The engine is currently overloaded, please try again later" to Why.Down, "HTTP 529: Overloaded" to Why.Down,
            "Connection error." to Why.Down, "Hermes can't reach the model provider. You may be offline. Check your network." to Why.Down,
            "Invalid API response after 3 retries: response time 22.2s" to Why.Down,
            "custom didn't respond in time on any of 3 attempts" to Why.Down,
            "Response remained truncated after 4 continuation attempts" to Why.CutOff,
            "peer closed connection without sending complete message body (incomplete chunked read)" to Why.CutOff,
            "Gateway shutdown interrupted the run." to Why.Restarted,
            "Tool budget exhausted after 90 iterations" to Why.Unknown, "boom" to Why.Unknown, "" to Why.Unknown,
        )
        staged.forEach { (text, why) -> assertEquals(text, why, Failure.why(text)) }
        assertEquals(Why.Unknown, Failure.why(null))
        assertEquals(Why.Restarted, (RunReducer.failure("anything", "interrupted") as RunError.Failed).why)
    }

    @Test fun untrustedTextIsMadePlain() {
        for ((raw, banned) in listOf(
            "HTTP 400: see https://api.example.com/v1?key=abc or /home/someone/.hermes/logs/agent.log" to listOf("http", "example", "/home", "agent.log", "key=", "400"),
            "Error code: 401 - key sk-abcdef1234567890abcdef rejected by 100.101.102.103:8642" to listOf("sk-", "abcdef", "100.101", "8642"),
            "host box.tailnet-name.ts.net not found for someone@example.org" to listOf("ts.net", "tailnet", "@", "example"),
            "request req_0123456789abcdef0123 failed on C:\\Users\\me\\x" to listOf("req_0", "Users"),
            "**Bold** `code` <b>x</b> [link](http://a.b/c) \u202Eevil\u0007" to listOf("*", "`", "<", "[", "\u202E", "\u0007", "a.b"),
        )) { val p = Failure.plain(raw).orEmpty(); banned.forEach { assertTrue("'$it' in '$p'", it !in p) } }
        assertEquals("Tool budget exhausted after 90 iterations", Failure.plain("Tool budget exhausted after 90 iterations"))
        assertEquals("The disk is full.", Failure.plain("\n\n  The disk is full.  \nTraceback (most recent call last):"))
        assertTrue(Failure.plain("word ".repeat(500))!!.length <= 140)
        for (none in listOf(null, "", "  \n ", "0x00", "…", "{}")) assertNull(none, Failure.plain(none))
        Failure.plain("a/".repeat(5_000) + "x".repeat(100_000)) // never slow, never a crash
    }

    @Test fun aResetTimeIsInThePhonesTimezone() {
        Locale.setDefault(Locale.UK)
        val z = ZoneId.of("Asia/Bangkok"); val now = Instant.parse("2026-11-30T10:00:00Z").toEpochMilli() // 17:00 there
        fun m(s: String) = Failure.moment(Instant.parse(s).toEpochMilli(), now, z)
        assertEquals("today 21:47", m("2026-11-30T14:47:00Z")); assertEquals("tomorrow 00:30", m("2026-11-30T17:30:00Z"))
        assertEquals("Sat 5 Dec, 14:47", m("2026-12-05T07:47:00Z"))
    }

    private fun options(at: String?, slug: String = "openai-codex", name: String = "OpenAI Codex") = ModelOptions(provider = slug,
        providers = listOf(ProviderOption(slug = slug, name = name, limit = buildJsonObject { put("scope", "account"); at?.let { put("resets_at", it) } })))

    @Test fun onlyATimeTheProviderGaveIsShown() {
        val now = Instant.parse("2026-11-30T10:00:00Z").toEpochMilli()
        fun at(s: String?) = ModelCatalog.limit(options(s), null, now)!!.resetsAtMs
        assertEquals(Instant.parse("2026-12-05T07:47:00Z").toEpochMilli(), at("2026-12-05T07:47:00+00:00"))
        assertNull("made up by Hermes (fractions)", at("2026-11-30T11:00:00.860989+00:00"))
        assertNull("over", at("2026-11-30T09:59:00+00:00")); assertNull(at(null)); assertNull(at("soon"))
        assertEquals("ChatGPT", ModelCatalog.limit(options(null), null, now)!!.provider)
        assertEquals("Claude", ModelCatalog.limit(options(null, "anthropic", "Claude"), "anthropic", now)!!.provider)
        assertNull("another provider", ModelCatalog.limit(options(null), "openrouter", now))
        assertNull(ModelCatalog.limit(null, null, now)); assertNull(ModelCatalog.limit(ModelOptions(provider = "x", providers = listOf(ProviderOption("x"))), null, now))
    }

    /** The owner's bug (6 Dec): a bare 429 isn't "wait a minute"; limits by the week, day, hour or session are limits. */
    @Test fun onlyPerMinuteSaysWaitAMinute() {
        for (t in listOf("HTTP 429: Too many requests", "Error code: 429", "429", "Too Many Requests", "quota exceeded for this model"))
            assertEquals(t, Why.Throttled, Failure.why(t))
        for (t in listOf("HTTP 429: Rate limit reached for requests per min (RPM)", "rate_limit_exceeded", "Provider returned 429: rate limit exceeded", "too many requests per minute", "TPM limit hit"))
            assertEquals(t, Why.PerMinute, Failure.why(t))
        for (t in listOf("You've reached your weekly limit", "daily limit reached", "Hourly limit exceeded", "session limit reached, try later", "usage_limit_reached", "HTTP 429: weekly usage cap"))
            assertEquals(t, Why.Limit, Failure.why(t))
    }

    /** The owner's two real texts (Homelab's log, 6 Dec). */
    @Test fun theOwnersTexts() {
        val deepseek = "Codex provider quota exhausted (429); retry after 319581s. Credentials are still valid."
        val morning = "HTTP 429: The usage limit has been reached"
        assertEquals(Why.Limit, Failure.why(deepseek)); assertEquals(Why.Limit, Failure.why(morning))
        assertEquals(319581L, Failure.retryAfterS(deepseek)); assertEquals(null, Failure.retryAfterS(morning))
        assertEquals("openai-codex", Failure.route(deepseek)); assertEquals("ChatGPT", Failure.named(deepseek))
    }
    /** Hermes 0.23.5 tries its main route (Codex) first: a run that asked for another provider failed on Codex's limit. */
    @Test fun aRunThatAskedForAnotherProviderSaysSo() {
        val now = 1_000_000L
        val e = RunReducer.failure("Codex provider quota exhausted (429); retry after 319581s. Credentials are still valid.", "failed", now, "custom:ollama-cloud-manual") as RunError.Failed
        assertEquals(now + 319_581_000L, e.untilMs); assertEquals(true, e.otherModel)
        val same = RunReducer.failure("Codex provider quota exhausted (429); retry after 60s.", "failed", now, "openai-codex") as RunError.Failed
        assertEquals(false, same.otherModel)
    }

    /** Shown on every error card now: no key, token, address or host may get through (round 1). */
    @Test fun nothingSecretReachesTheCard() {
        val leaks = mapOf(
            "Auth failed: api_key=mysecretvaluehere" to "mysecret", "access_token=AbCdEfGhIjKlMnOpQr rejected" to "AbCdEf",
            "bad body {\"token\": \"abcdefghijklmn\"}" to "abcdefgh", "Bearer abc/def+ghi=jklmnop is invalid" to "jklmnop",
            "key xai-Ab12****Cd34 was refused" to "Ab12", "key gsk_Ab12****Cd34 was refused" to "Ab12", "nvapi-abcdefghijk rejected" to "abcdefghijk",
            "AIzaSyAbcdefghijklmnop refused" to "Abcdefgh", "can't reach [fd7a:115c:a1e0::1]:8642" to "fd7a", "can't reach homelab:11434 now" to "homelab",
            "can't reach localhost:8642" to "localhost", "can't reach api.example.me" to "example", "can't reach gpu.box.xyz" to "box",
            "Incorrect API key provided: abcd1234efgh" to "abcd1234", "Invalid token provided: abc123XYZ789" to "abc123", "Authorization: Basic dXNlcjpwYXNz" to "dXNlcjpw",
            "password was wrong: hunter2x" to "hunter2",
            // 1.8.26: the review's gaps
            "password is hunter2" to "hunter2", "db login failed: pwd=tiger123" to "tiger", "db user=admin pass=tiger host=db1" to "tiger",
            "token: abc12 refused" to "abc12", "could not log in: Basic dXNlcjpwYXNz" to "dXNlcjpw", "key\tAbCdEfGhIjKlMnOp rejected" to "AbCdEfGh",
            "session cookie=s3ss10n expired" to "s3ss10n", "passphrase: open sesame" to "sesame", "password is abc12" to "abc12", "password is !secret123" to "secret123", "upstream rejected header Authorization: Bearer abc12 for this request" to "abc12", "login failed: BASIC dXNlcjpwYXNz" to "dXNlcjpw",
            // 1.9.3: the whole clause goes, not only its first word
            "Login failed: password: yellow submarine" to "submarine", "password=correct horse battery staple" to "staple",
        )
        for ((text, secret) in leaks) { val p = Failure.plain(text); assertTrue("$text -> $p", p == null || secret !in p) }
        assertEquals("Login failed: …", Failure.plain("Login failed: password: yellow submarine"))
        assertEquals("Codex provider quota exhausted; retry after 319581s. Credentials are still valid.",
            Failure.plain("Codex provider quota exhausted (429); retry after 319581s. Credentials are still valid."))
    }
    /** Round 1: Hermes's own retry words aren't "per minute"; a day's or a month's limit is a limit; word edges hold. */
    @Test fun kindsAtTheEdges() {
        assertEquals(Why.Throttled, Failure.why("openai rate-limited every one of 3 attempts. Provider said: HTTP 429: Too many requests"))
        assertEquals(Why.Down, Failure.why("The provider looks overloaded or rate-limiting you"))
        for (t in listOf("Rate limit reached for tokens per day (TPD)", "RPD limit reached", "monthly limit reached")) assertEquals(t, Why.Limit, Failure.why(t))
        assertEquals(Why.Unknown, Failure.why("session capability missing"))
        assertEquals(Why.Unknown, Failure.why("a separate limiter failed"))
        assertEquals(Why.Unknown, Failure.why("helper_min failed"))
        assertEquals(Why.PerMinute, Failure.why("rate_limit_exceeded"))
    }

    /** Round 2: "codex" in a model's name isn't Codex's route; Gemini's per-day names are limits. */
    @Test fun routesAndDays() {
        assertEquals(null, Failure.route("gpt-5-codex: usage limit reached")); assertEquals("openai-codex", Failure.route("Codex provider quota exhausted (429)"))
        assertEquals(Why.Limit, Failure.why("Quota exceeded for metric: generativelanguage.googleapis.com/generate_content_free_tier_requests, limit: 50, GenerateRequestsPerDayPerProjectPerModel-FreeTier"))
    }
    /** Round 2: through the reducer, as a run really ends: the provider asked for and when it can be used again. */
    @Test fun throughTheReducer() {
        val s = RunUi(localId = "a", agentId = "agent-0", sessionId = "s", userText = "Hi", requestedModel = "deepseek-v3", requestedProvider = "custom:ollama-cloud-manual", startedAtMs = 0)
        val out = RunReducer.apply(s, 1, app.talaria.api.RunEvent.Terminal("failed", "", "Codex provider quota exhausted (429); retry after 319581s. Credentials are still valid.", null, null, null, null), now = 5_000L)
        val e = out.error as RunError.Failed
        assertEquals(Why.Limit, e.why); assertEquals(true, e.otherModel); assertEquals(5_000L + 319_581_000L, e.untilMs)
        // the same end again, later (replayed): the time stays
        val again = RunReducer.apply(out, 2, app.talaria.api.RunEvent.Terminal("failed", "", "Codex provider quota exhausted (429); retry after 319581s.", null, null, null, null), now = 900_000L)
        assertEquals(5_000L + 319_581_000L, (again.error as RunError.Failed).untilMs)
    }

    /** Read from the status long after it failed: "retry after" counts from the failure, not from when the phone read it. */
    @Test fun aLimitReadLaterCountsFromWhenTheTaskFailed() {
        val s = RunUi(localId = "a", agentId = "agent-0", sessionId = "s", userText = "Hi", startedAtMs = 0)
        fun until(at: Double?) = (RunReducer.applyStatus(s, app.talaria.api.RunStatus(status = "failed", error = "Codex provider quota exhausted (429); retry after 100s.", updated_at = at), 900_000).error as RunError.Failed).also { assertEquals(Why.Limit, it.why) }.untilMs
        assertEquals(600_000L, until(500.0))
        assertNull("the agent doesn't say when it failed: no time is made up", until(null))
        // The agent's clock is off: it can't have failed before it was sent, nor after it was read.
        fun off(at: Double) = (RunReducer.applyStatus(s.copy(startedAtMs = 200_000), app.talaria.api.RunStatus(status = "failed", error = "Codex provider quota exhausted (429); retry after 100s.", updated_at = at), 900_000).error as RunError.Failed).untilMs
        assertEquals(300_000L, off(100.0)); assertEquals(1_000_000L, off(2_000.0))
    }

    /** Final check: ordinary words after "key" or "token" stay (only a value after a colon or = is a secret). */
    @Test fun plainWordsAboutKeysStay() {
        assertEquals("API key not valid. Please pass a valid API key.", Failure.plain("API key not valid. Please pass a valid API key."))
        assertEquals("API key is missing.", Failure.plain("API key is missing."))
        assertEquals("Your authentication token is expired.", Failure.plain("Your authentication token is expired."))
        // 1.8.26: the new rules leave words alone
        assertEquals("Your password is incorrect.", Failure.plain("Your password is incorrect."))
        assertEquals("Basic authentication failed for this provider", Failure.plain("Basic authentication failed for this provider"))
        assertEquals("All tests pass successfully, but the key is missing", Failure.plain("All tests pass successfully, but the key is missing"))
        assertEquals("Basic subscription users can't use this model", Failure.plain("Basic subscription users can't use this model"))
        // review: what follows "is" or a colon stays when it is a word, not a key
        for (t in listOf("Your API key is disabled", "API key is inactive", "This key is deprecated, use a new one", "key is blocked for this org",
            "Token is malformed", "Invalid key: model must be a string", "auth: required for this route", "No credentials: please sign in",
            "Your API key is disabled.", "This token is short-lived", "Basic plan users can't use this model",
            "Basic HTTP authentication failed", "API key is INVALID", "All checks pass: lint and tests. Done"))
            assertEquals(t, Failure.plain(t))
    }

    /** #181: concurrent context compression classifies as Compressing (not TooLong), while failed/unable compression stays TooLong. */
    @Test fun concurrentCompressionIsNotTooLong() {
        for (concurrent in listOf(
            "Context compression is already running for this session. Please retry in a moment — your next message will be processed once the concurrent compression finishes.",
            "Context compression is in progress for this session.",
            "Context compression already running",
            "Compression running — please retry",
            "Deferred due to concurrent compression",
        )) {
            assertEquals(concurrent, Why.Compressing, Failure.why(concurrent))
        }
        for (tooLong in listOf(
            "context compression failed",
            "Context compression failed; concurrent compression was running",
            "unable to compress context",
            "failed to compress context",
            "context length exceeded",
            "Context compression is temporarily paused after a recent failed attempt. Try later.",
            "This conversation has grown too long for gpt-5.5.",
        )) {
            assertEquals(tooLong, Why.TooLong, Failure.why(tooLong))
        }
        for (nonCompression in listOf(
            "decompression running",
            "gzip decompression in progress",
        )) {
            assertEquals(nonCompression, Why.Unknown, Failure.why(nonCompression))
        }
    }
}
