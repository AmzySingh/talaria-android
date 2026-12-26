#!/usr/bin/env python3
"""Settings → Notifications has a switch per kind (defaults as before), the update keeps the person's own
Android channel settings, Replies off posts no "done" while a failure is still said, and an agent turned off posts nothing.

Usage: notify132.py <fifo> <fake.log> <old-staging.apk> <new-staging.apk>   (FakeHermesMain on 8642, its second agent on 8643;
WANT = the new version's name)
"""
import os
import re
import sys
import time

from drive import app_crashes, adb, center, find, has, nodes, screenshot, shell, tap, type_text, wait, add_first_agent, fill_agent, clear_field, open_agents, open_app_settings, SECOND_FAKE_URL

PKG = "app.talaria.staging"
OUT = os.environ.get("OUT", ".")
res = []


def check(name, ok, d=""):
    res.append(bool(ok))
    print(("PASS " if ok else "FAIL ") + name + (" - " + str(d)[:200] if d else ""), flush=True)


def cmd(s):
    with open(FIFO, "w") as f:
        f.write(s + "\n")
    time.sleep(0.8)


def launch():
    for _ in range(12):
        shell(f"am start -n {PKG}/app.talaria.MainActivity")
        time.sleep(5)
        if has(text="Wait"):
            tap(text="Wait"); time.sleep(3)
        if has(rid="firstRunStart") or has(rid="newChat") or has(rid="composer"):
            return


def runs():
    return sum(l.startswith("RUN ") for l in open(LOG).read().splitlines())


def hide_keyboard():
    keyboard = lambda: "mInputShown=true" in shell("dumpsys input_method")
    end = time.time() + 2
    while not keyboard():
        if time.time() > end: return
        time.sleep(0.3)
    shell("input keyevent KEYCODE_BACK"); end = time.time() + 8  # not Escape: Android 16 keeps it up on that
    while keyboard() and time.time() < end: time.sleep(0.3)


def to_list():
    for _ in range(6):
        if has(rid="newChat"):
            return
        shell("input keyevent KEYCODE_BACK"); time.sleep(1.5)
    launch()


def reach(**what):
    # A previous check may have scrolled past this control. Search below, above, then below again.
    for swipe in ("500 1500 500 900", "500 900 500 1500", "500 1500 500 900"):
        for _ in range(8):
            if has(**what):
                return
            shell(f"input swipe {swipe} 300"); time.sleep(0.8)
    if not has(**what):
        raise LookupError(f"Couldn't find setting after scrolling in both directions: {what}")


def settings():
    to_list(); open_app_settings()


def switch_on(rid):
    reach(rid=rid); n = find(rid=rid)
    if n is None or n.get("checked") not in ("true", "false"):
        raise LookupError(f"Missing switch or checked state: {rid}")
    return n.get("checked") == "true"


def flip(rid):
    reach(rid=rid); tap(rid=rid); time.sleep(1)


def agent_switches():
    """The per-agent switches on screen, top to bottom (agents in the order they were added)."""
    found = [n for n in nodes() if (n.get("resource-id") or "").startswith("notify-agent-")]
    return sorted(found, key=lambda n: center(n)[1])


def new_chat_send(text):
    to_list(); tap(rid="newChat"); wait(rid="composer", timeout=20)
    n = runs(); tap(rid="composer"); type_text(text); tap(rid="send")
    end = time.time() + 20
    while runs() == n and time.time() < end: time.sleep(0.3)
    hide_keyboard()


def ongoing(block):
    """The notice of a running task. Android 16 writes a notice's flags in words, earlier ones as a number (2: ongoing)."""
    n = re.search(r"^\s*flags=0x([0-9a-fA-F]+)\s*$", block, re.M)
    return int(n.group(1), 16) & 2 != 0 if n else re.search(r"^\s*flags=\S*ONGOING_EVENT", block, re.M) is not None


def titles():
    """The app's notices' titles, as Android has them. Not the quiet one that stays while a task runs: it isn't an agent's,
    and it has the same title as an approval's while the task waits for an answer."""
    out = shell("dumpsys notification --noredact")
    found = []
    for block in out.split("NotificationRecord(")[1:]:
        package = re.search(r"\bpkg=(\S+)", block.split("\n", 1)[0])
        if package and package.group(1) == PKG and not ongoing(block):
            title = re.search(r"android\.title=(?:String|SpannableString) \((.*)\)\s*$", block, re.M)
            if title:
                found.append(title.group(1))
    return found


def away_then(command, text):
    """Leave the app (Home), run the fake's command, and say whether a notice with [text] in its title came within 10 s."""
    shell("input keyevent KEYCODE_HOME"); time.sleep(2)
    cmd(command)
    end = time.time() + 10
    while time.time() < end:
        if any(text in t for t in titles()):
            return True
        time.sleep(0.5)
    print("no such notice; in front:", re.findall(r"mCurrentFocus=.*", shell("dumpsys window"))[:1], "all of ours:", all_ours(), flush=True)
    return False


def all_ours():
    """Every notice of the app with its flags line, for a miss."""
    blocks = [b for b in shell("dumpsys notification --noredact").split("NotificationRecord(")[1:] if f"pkg={PKG} " in b.split("\n", 1)[0] + " "]
    return [(re.findall(r"^\s*(flags=.*)$", b, re.M)[:1], re.findall(r"android\.title=\w+ \((.*)\)\s*$", b, re.M)[:1]) for b in blocks]


def channel_importance(cid):
    # Android lists channels under AppSettings (or PackagePreferences), not under notification records.
    package = None
    for line in shell("dumpsys notification --noredact").splitlines():
        header = re.match(r"\s*(?:AppSettings|PackagePreferences):\s*(\S+)", line)
        if header:
            package = header.group(1)
        elif line.strip() and not line[0].isspace():
            package = None
        if package == PKG:
            for channel in re.findall(r"NotificationChannel\{[^}]*\}", line):
                if re.search(rf"(?:^|[,{{]\s*)mId='{re.escape(cid)}'[,}}]", channel):
                    importance = re.search(r"\bmImportance=(\d+)\b", channel)
                    return importance.group(1) if importance else None
    return None


def channel_kept(before, after):
    # An unchanged default or two missing channels cannot prove preservation of a user choice.
    return before is not None and before != "3" and after == before



def main():
    global FIFO, LOG
    FIFO, LOG, OLD, NEW = sys.argv[1:5]
    adb("uninstall", PKG, check=False)
    adb("install", "-r", OLD)
    shell(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
    launch()
    add_first_agent()
    # The person's own choice in Android's settings before the update: "Finished tasks" made quieter.
    shell(f"am start -a android.settings.CHANNEL_NOTIFICATION_SETTINGS --es android.provider.extra.APP_PACKAGE {PKG} --es android.provider.extra.CHANNEL_ID done")
    wait(text="Silent", timeout=20)
    tap(text="Silent")
    time.sleep(1.5)
    before = channel_importance("done")
    if before != "2":
        raise RuntimeError(f"Channel customization not established (wanted importance 2, got {before}); update preservation is untested on this image")
    print(adb("install", "-r", NEW).strip().splitlines()[-1])
    v = shell(f"dumpsys package {PKG} | grep -m1 versionName").strip()
    check("updated", os.environ["WANT"] in v, v)
    launch(); wait(rid="newChat", timeout=30)

    # 1. The update keeps the person's channel settings (the channels are never made again).
    after = channel_importance("done")
    check("channel_kept", channel_kept(before, after), f"{before} -> {after}")

    # 2. The switches, with the defaults: as before.
    settings(); screenshot(f"{OUT}/n132-settings.png")
    check("defaults", switch_on("notify-asks") and switch_on("notify-replies") and not switch_on("notify-helpers") and not switch_on("notify-quiet"))
    reach(text="STORAGE"); check("one_agent_no_agent_switch", not agent_switches() and not has(contains="From Local"))

    # 3. Replies off: a finished task posts nothing; a failed one is still said.
    flip("notify-replies"); check("replies_off", not switch_on("notify-replies"))
    new_chat_send("check the backups")
    check("no_done_notice", not away_then("finish All backups are fine.", "Done · "), titles())
    launch(); new_chat_send("check the disks")
    check("failure_still_said", away_then("fail The disk is full.", "Couldn't finish · "), titles())
    launch(); settings(); flip("notify-replies"); check("replies_on_again", switch_on("notify-replies"))

    # 4. A second agent; Local turned off: an approval from Local posts nothing.
    to_list(); open_agents(); tap(rid="addAgent")
    fill_agent("Cloud", SECOND_FAKE_URL); tap(rid="saveAgent"); wait(rid="saveAgent", gone=True, timeout=30)
    settings(); reach(contains="From Cloud"); screenshot(f"{OUT}/n132-agents.png")
    check("agent_switches", has(contains="From Local") and has(contains="From Cloud"))
    sw = agent_switches(); check("two_agent_switches_on", len(sw) == 2 and all(n.get("checked") == "true" for n in sw), len(sw))
    if sw:
        x, y = center(sw[0]); shell(f"input tap {x} {y}"); time.sleep(1)  # Local's: the first agent
    check("local_off", bool(agent_switches()) and agent_switches()[0].get("checked") == "false")
    new_chat_send("restart the web server")
    check("muted_agent_no_approval_notice", not away_then("approval", "Needs your approval · "), titles())
    launch(); wait(rid="approvalCard", timeout=30); check("the_approval_was_there", True)  # else no notice says nothing
    cmd("finish Left it.")

    check("no_crash", app_crashes() == 0)
    print(f"{sum(res)}/{len(res)} passed")


if __name__ == "__main__":
    main()
