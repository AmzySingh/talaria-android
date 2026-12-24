package app.talaria.fake

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The mock-up's sample chats, on two fakes. */
object MockupSeed {
    private fun now() = System.currentTimeMillis() / 1000.0

    fun seed(local: FakeHermes, cloud: FakeHermes): FakeHermes.Session {
        val day = 86400.0
        val todayStart = java.time.LocalDate.now().atStartOfDay(java.time.ZoneId.systemDefault()).toEpochSecond().toDouble()
        val fleet = with(local) {
            newSession("Fleet security review").also { s ->
                s.pinned = true
                s.model = "anthropic/claude-opus-5-5"
                fleetTranscript(this, s)
                s.lastActive = minOf(todayStart + 9 * 3600 + 42 * 60, now() - 3600)
            }
        }
        with(cloud) {
            newSession("Rotate API keys plan").apply {
                addMessage(msg("user", "Plan how to rotate our API keys without downtime."))
                addMessage(msg("assistant", "Here is a 4-step plan that avoids downtime: issue new keys alongside the old ones, roll them out service by service, watch for errors for a day, then revoke the old keys."))
                lastActive = minOf(todayStart + 8 * 3600 + 15 * 60, now() - 7200)
            }
            newSession("Draft reply to supplier").apply {
                addMessage(msg("user", "Draft a polite reply to the supplier quote."))
                addMessage(msg("assistant", "Thanks for the quote. Before we confirm, could you clarify the delivery dates and whether support is included in the price?"))
                lastActive = todayStart - 2 * day
            }
        }
        with(local) {
            newSession("Disk space on ci-1").apply {
                addMessage(msg("user", "Why is ci-1 running out of disk?"))
                addMessage(msg("assistant", "/var is 91% full, mostly old build caches under /var/cache/builds. Clearing caches older than 14 days frees about 38 GB."))
                lastActive = minOf(todayStart + 7 * 3600 + 3 * 60, now() - 10800)
            }
            newSession("Tailscale ACL tidy-up").apply {
                addMessage(msg("user", "Tidy up our Tailscale access rules."))
                addMessage(msg("assistant", "Suggested rules: phone to agents on 8443 only, and keep SSH limited to your admin devices."))
                lastActive = todayStart - day
            }
        }
        return fleet
    }

    fun fleetTranscript(f: FakeHermes, s: FakeHermes.Session) = with(f) {
        val t0 = now() - 3600
        s.addMessage(msg("user", "Assess my fleet: check each VM you can reach for security issues, sorted by severity, and tell me which ones you can’t reach."))
        s.addMessage(toolCallMsg("s1", "skill_view", """{"name":"fleet-security-audit"}"""))
        s.addMessage(toolResultMsg("s1", "skill_view", "Loaded the fleet security checklist."))
        s.addMessage(toolCallMsg("s2", "read_file", """{"path":"~/fleet/inventory.yaml"}"""))
        s.addMessage(toolResultMsg("s2", "read_file", "6 hosts: web-1, web-2, db-1, db-2, ci-1, bastion"))
        s.addMessage(toolCallMsg("s3", "terminal", """{"command":"ssh web-1 'sudo ss -tlnp'"}""", content = "Checking listening ports first, then pending updates."))
        s.addMessage(toolResultMsg("s3", "terminal", "LISTEN 0.0.0.0:22   sshd\nLISTEN 0.0.0.0:443  nginx"))
        s.addMessage(toolCallMsg("s4", "terminal", """{"command":"ssh web-1 'sudo apt list --upgradable'"}"""))
        s.addMessage(toolResultMsg("s4", "terminal", "23 packages can be upgraded, 4 from the security pocket\nopenssl/jammy-security 3.0.2-0ubuntu1.18"))
        s.addMessage(toolCallMsg("a1", "delegate_task", """{"goal":"check OpenSSL advisories for web-1"}"""))
        s.addMessage(toolResultMsg("a1", "delegate_task", "Two advisories apply. Both are fixed by the pending openssl update."))
        s.addMessage(toolCallMsg("s5", "terminal", """{"command":"ssh db-1 'sudo ss -tlnp'"}"""))
        s.addMessage(toolResultMsg("s5", "terminal", "LISTEN 0.0.0.0:5432  postgres\nLISTEN 0.0.0.0:22    sshd"))
        s.addMessage(toolCallMsg("s6", "terminal", """{"command":"ssh -J bastion db-2 'sudo ss -tlnp'"}"""))
        s.addMessage(toolResultMsg("s6", "terminal", "LISTEN 127.0.0.1:5432  postgres"))
        s.addMessage(toolCallMsg("s7", "terminal", """{"command":"ssh -J bastion ci-1 'uptime'"}"""))
        s.addMessage(toolResultMsg("s7", "terminal", """{"output":"ssh: connect to host ci-1 port 22: Connection timed out","error":"exit 255"}"""))
        s.addMessage(msg("assistant", FLEET_ANSWER))
        // Spread timestamps over 2m 14s like the mock-up's finished run.
        val rows = s.messages.toList()
        s.messages.clear()
        rows.forEachIndexed { i, m ->
            s.messages += buildJsonObject { m.forEach { (k, v) -> if (k != "timestamp") put(k, v) }; put("timestamp", t0 + i * (134.0 / (rows.size - 1))) }
        }
    }

    const val FLEET_ANSWER = """I checked 5 of the 6 hosts. ci-1 didn’t respond, details below.

### Critical: db-1: Postgres is open to every network
Port 5432 listens on all addresses. Bind it to the private address, or block it at the firewall:

```
listen_addresses = '10.0.0.12'
```

### High: web-1: 4 security updates waiting
They include the OpenSSL fixes my helper flagged. Install them in your next maintenance window.

### Medium: ci-1: couldn’t connect
It timed out through the bastion. Check it’s switched on and on the network.

### Low: web-2 and db-2: nothing urgent"""
}
