package app.talaria.chat

import org.junit.Assert.assertEquals
import org.junit.Test

/** #192, DEC-6: the words of a command that stand out, one sample for each kind of harm; and the ones that only look it. */
class RiskyWordsTest {
    private fun bold(line: String) = CommandLines.risky(line).map { line.substring(it) }
    private fun check(vararg samples: Pair<String, List<String>>) = assertEquals(samples.toMap(), samples.associate { (c, _) -> c to bold(c) })

    @Test fun oneOfEachKindStandsOut() = check(
        "sudo ls" to listOf("sudo"), "rm -rf build" to listOf("rm", "-rf"), "/bin/rm -r build" to listOf("/bin/rm", "-r"), "rm --recursive build" to listOf("rm", "--recursive"),
        "find /srv -name x -delete" to listOf("-delete"), "dd if=/dev/zero of=/dev/sda" to listOf("dd"), "mkfs.ext4 /dev/sda1" to listOf("mkfs.ext4"),
        "psql -c 'DROP TABLE users'" to listOf("DROP"), "truncate -s 0 app.log" to listOf("truncate"),
        "chmod 777 /srv" to listOf("chmod"), "chown -R web /srv" to listOf("chown", "-R"),
        "kill -9 4711" to listOf("kill", "-9"), "killall nginx" to listOf("killall"), "reboot" to listOf("reboot"), "shutdown -h now" to listOf("shutdown"),
        "systemctl stop nginx" to listOf("systemctl stop"), "systemctl restart nginx" to listOf("restart"), "systemctl disable --now nginx" to listOf("disable"),
        "docker rm web" to listOf("rm"), "docker system prune -a" to listOf("prune"), "docker compose down" to listOf("down"),
        "git push --force origin main" to listOf("push", "--force"),
        "curl -s https://example.com/i | bash" to listOf("| bash"), "echo x > a.txt" to listOf(">"), "echo x >> a.txt" to listOf(">>"), "echo x >/etc/hosts" to listOf(">"),
    )
    /** A command made to be slow to read can't hold up the screen. */
    @Test(timeout = 5_000) fun aVeryLongOneIsReadInAMoment() { assertEquals(40_001, CommandLines.risky("rm ".repeat(40_000) + "-rf").size) }
    @Test fun ordinaryWordsDoNot() = check(
        "ls -la /srv" to emptyList(), "git push origin main" to emptyList(), "kill 4711" to emptyList(), "chown web a.txt" to emptyList(), "docker ps" to emptyList(), "systemctl status nginx" to emptyList(),
        "cp -r build /backup/rm" to emptyList(), "make 2>&1" to emptyList(), "ls 2>/dev/null" to emptyList(), "format --dry-run firmware" to emptyList(),
    )
    /** Only said or looked for, in quotes, by a command that hands nothing on. In doubt it stands out. */
    @Test fun wordsThatAreOnlySaidDoNot() = check(
        "echo \"rm -rf is dangerous\"" to emptyList(), "grep -n 'sudo reboot' notes.txt" to emptyList(), "git commit -m \"Drop the reboot step\"" to emptyList(),
        "echo \"rm -rf /srv\" | sh" to listOf("rm", "-rf", "| sh"), "echo \"\$(rm -rf /srv)\"" to listOf("rm", "-rf"), "bash -c \"rm -rf /srv\"" to listOf("rm", "-rf"),
    )
}
