#!/usr/bin/env python3
"""0.0.12 on the emulator: a file change in colour before it is allowed, and the six small movements.

Only what a phone shows and a unit test can't: a change that waited through the update, its colours in the screen's own pixels, a finger
that rests on Allow while another change takes its place, the network and the app gone in between; and each movement's end, with
Android's animations on and off, and slowed down with the phone locked or left in the middle of one.
What was sent is read from the fake agent's log, and what still waits is asked of the fake agent itself.

Usage: next0012b.py <fifo> <fake.log> <old.apk> <new.apk>   (FakeHermesMain on 8642, its second agent on 8643; WANT = the new version's name)
"""
import json
import os
import re
import struct
import subprocess
import sys
import time
import urllib.request

import cover0010 as cover
import notices1123 as nt
import quick1120 as q
from drive import (ADB, FAKE_PORT, SECOND_FAKE_URL, adb, add_first_agent, app_crashes, bounds, center, clear_field, fill_agent, find, has, nodes,
                   open_agents, open_app_settings, screen_text, screenshot, shell, tap, type_text, wait, wait_network)
from quick1120 import OUT, PIN, PKG, away, check, hide_keyboard, launch, notices, to_list

q.FIFO, q.LOG, OLD, NEW = sys.argv[1:5]
SCALE = "settings put global animator_duration_scale"


def until(ok, within=30):
    end = time.time() + within
    while time.time() < end:
        if ok(): return True
        time.sleep(0.5)
    return bool(ok())


def seen(timeout=20, **what):
    try: wait(timeout=timeout, **what); return True
    except TimeoutError: return False


def lines(start, part=""):
    return [l for l in open(q.LOG).read().splitlines() if l.startswith(start) and part in l]


def cmd(s):
    n = len(lines("CMD "))
    with open(q.FIFO, "w") as f: f.write(s + "\n")
    if not until(lambda: len(lines("CMD ")) > n): raise TimeoutError(f"the fake agent didn't take: {s}")


def ask(words):
    """A new chat with a task that works; the chat stays open."""
    to_list(); tap(rid="newChat"); wait(rid="composer", timeout=20); n = q.runs()
    tap(rid="composer"); type_text(words); hide_keyboard(); tap(rid="send")
    if not until(lambda: q.runs() > n): raise TimeoutError("the task never started")


def answers():
    return [l.rsplit(" ", 1)[-1] for l in lines("REQ ", "/approval ")]


def waits():
    """The commands the newest task waits with, by the agent's own word."""
    run = lines("RUN ")[-1].split()[1]
    r = urllib.request.Request(f"http://127.0.0.1:{FAKE_PORT}/v1/runs/{run}", headers={"Authorization": "Bearer emulator-test-key-0123456789"})
    with urllib.request.urlopen(r, timeout=10) as a: return [p.get("command", "") for p in json.load(a)["pending_controls"]]


def words_of(rid):
    n = find(rid=rid)
    return (n.get("text") or n.get("content-desc") or "") if n is not None else None


def works(rid):
    n = find(rid=rid)
    return n is not None and n.get("enabled") == "true"


# ---- the change ----

def tints():
    """What the lines stand on, beside the bare box: (a green one, a red one), from the screen's own pixels along the box's right edge."""
    raw = subprocess.run([ADB, "exec-out", "screencap"], capture_output=True).stdout
    w, h = struct.unpack("<II", raw[:8]); px = raw[len(raw) - w * h * 4:]
    _, top, right, low = bounds(find(rid="change"))
    at = [tuple(px[(y * w + right - 14) * 4:(y * w + right - 14) * 4 + 3]) for y in range(top + 10, low - 10)]
    bare = at[0][1] - at[0][0]
    return any(g - r - bare > 6 for r, g, _ in at), any(r - g + bare > 6 for r, g, _ in at)


def to_the_end():
    for _ in range(25):
        if not has(rid="deskMore"): return True
        tap(rid="deskMore"); time.sleep(1)
    return False


def rest_on_allow(meanwhile=lambda: None):
    """A finger that comes down on Allow and stays there for some seconds before it lifts."""
    x, y = center(find(rid="choice-once"))
    finger = subprocess.Popen([ADB, "shell", f"input motionevent DOWN {x} {y}; sleep 5; input motionevent UP {x} {y}"])
    time.sleep(1.5); meanwhile(); finger.wait(); time.sleep(3)


def through_the_update():
    ask("tidy the rules"); away(); cmd("change")
    until(notices); was = notices()
    check("old_version_says_it", len(was) == 1 and "AGENTS.md" in was[0][1], was)
    launch(); wait(rid="approvalCard", timeout=30)
    check("old_version_shows_it", seen(rid="change", timeout=40), screen_text())  # 0.0.11 still had the command here
    away(); print(adb("install", "-r", NEW).strip().splitlines()[-1])
    v = shell(f"dumpsys package {PKG} | grep -m1 versionName").strip()
    check("updated", os.environ["WANT"] in v, v)
    launch()
    if not has(rid="composer"): tap(contains="tidy the rules")
    check("the_same_request_in_colour", seen(rid="change", timeout=40), screen_text())
    return was


def small():
    time.sleep(1.5); hide_keyboard()
    check("says_what_it_wants", has(contains="Local wants to change a file") and not has(contains="wants to run"), screen_text())
    check("which_file_and_how_much", words_of("changeFile") == "AGENTS.md" and words_of("changeFolder") == "in /home/agent/site" and has(rid="changeCounts"),
          (words_of("changeFile"), words_of("changeFolder"), words_of("changeCounts")))
    check("green_and_red", tints() == (True, True), tints()); screenshot(f"{OUT}/n0012b-change.png")
    shell("cmd uimode night yes"); time.sleep(4)
    check("green_and_red_at_night", seen(rid="change") and tints() == (True, True)); screenshot(f"{OUT}/n0012b-change-night.png")
    shell("cmd uimode night no"); time.sleep(4)
    check("the_command_is_folded_away", not has(rid="command")); tap(rid="changeAsText")
    check("and_can_be_read", seen(rid="command") and seen(rid="copyCommand"), screen_text()); screenshot(f"{OUT}/n0012b-as-text.png")
    tap(rid="changeAsText"); check("and_folded_again", seen(rid="command", gone=True, timeout=8)); time.sleep(1)
    n = len(answers()); tap(rid="choice-once")
    check("a_short_one_is_allowed", until(lambda: answers()[n:] == ["once"]) and seen(rid="approvalCard", gone=True), answers()[n:])


def long_one(name):
    """On the card and on the full screen no Allow works before the end was seen."""
    wait(rid="cutStrip", timeout=40)
    more = lambda: re.fullmatch(r"\d+ more lines", words_of("cutLines") or "")
    check(f"{name}_card_is_cut", until(more, 10) and not works("choice-once"), words_of("cutLines"))
    tap(rid="stripRead"); wait(rid="approvalDesk"); time.sleep(1.5); n = len(answers())
    check(f"{name}_allow_waits_for_the_end", has(contains="More of the change below") and has(rid="choice-once") and not works("choice-once") and works("choice-deny"))
    tap(rid="choice-once"); time.sleep(2); check(f"{name}_a_tap_sends_nothing", answers()[n:] == [], answers()[n:])
    check(f"{name}_end_reached", to_the_end()); time.sleep(1.2); check(f"{name}_allow_works_there", until(lambda: works("choice-once"), 5))


def swapped():
    cmd("changelong"); long_one("long"); screenshot(f"{OUT}/n0012b-end.png"); n = len(answers())
    rest_on_allow(lambda: cmd("change Keep every file for ten years."))
    check("nothing_sent_for_the_old_one", answers()[n:] == [] and len(waits()) == 1 and "ten years" in waits()[0], (answers()[n:], waits()))
    text = lambda: " ".join(x.get("text") or "" for x in nodes() if x.get("resource-id") == "changeLines")
    check("the_new_one_is_shown", until(lambda: "ten years" in text()) and "line 60" not in text(), text()); screenshot(f"{OUT}/n0012b-swapped.png")
    if has(rid="cutStrip"): tap(rid="stripRead"); time.sleep(1.5)
    to_the_end(); tap(rid="choice-once")
    check("and_can_be_allowed", until(lambda: answers()[n:] == ["once"]), answers()[n:])


def interrupted():
    cmd("changelong"); long_one("again"); n = len(answers())
    shell("cmd connectivity airplane-mode enable"); time.sleep(6); shell("cmd connectivity airplane-mode disable"); wait_network(); time.sleep(4)
    check("still_at_the_end_after_the_network", has(rid="approvalDesk") and has(rid="changeEnd") and until(lambda: works("choice-once"), 20), screen_text())
    shell(f"am force-stop {PKG}"); launch()
    if not has(rid="composer"): tap(contains="tidy the rules")
    wait(rid="change", timeout=40); hide_keyboard()
    long_one("closed"); check("nothing_sent_so_far", answers()[n:] == [], answers()[n:])
    rest_on_allow()  # the same finger as above, and nothing in between
    check("a_resting_finger_allows_it", answers()[n:] == ["once"], answers()[n:])


def cut_and_several():
    cmd("changecut"); wait(rid="change", timeout=40); time.sleep(2); screenshot(f"{OUT}/n0012b-cut.png")
    check("says_the_middle_is_missing", (words_of("changeCut") or "").startswith("The middle of this change is missing") and not has(rid="changeCounts"), screen_text())
    n = len(answers()); tap(rid="stripDeny"); check("denied_at_once", until(lambda: answers()[n:] == ["deny"]), answers()[n:])
    cmd("changefiles"); wait(rid="changeSeveral", timeout=40); time.sleep(1.5); screenshot(f"{OUT}/n0012b-files.png")
    check("several_files", has(contains="wants to change files") and words_of("changeFile") == "AGENTS.md, old-rules.md" and not has(rid="changeCounts"),
          (words_of("changeFile"), screen_text()))
    if has(rid="stripRead"): tap(rid="stripRead"); time.sleep(1.5); to_the_end()
    check("a_deleted_file_is_said", has(contains="Delete File: /home/agent/site/old-rules.md"), screen_text())
    n = len(answers()); tap(rid="choice-deny"); check("several_denied", until(lambda: answers()[n:] == ["deny"]), answers()[n:])
    cmd("finish Tidy."); wait(rid="copyAnswer", timeout=30)


def its_notice(was):
    ask("tidy them again"); away(); cmd("change"); until(notices); now = notices()
    check("the_notice_is_as_it_was", len(now) == 1 and now[0][1:] == was[0][1:] and now[0][0].split(" · ")[0] == was[0][0].split(" · ")[0]
          and now[0][2] == ["Deny", "Review"], (was, now))
    cmd("settle"); cmd("finish Tidy."); launch(); to_list()


# ---- the movements ----

def pasted():
    """What is on the clipboard, by putting it into the message box."""
    until(lambda: "ClipboardOverlay" not in shell("dumpsys window windows"), 30)  # Android's own card about it lies over the box
    tap(rid="composer"); time.sleep(1.5); shell("input keyevent KEYCODE_PASTE"); time.sleep(1.5)
    got = words_of("composer"); clear_field(); hide_keyboard(); return got


def unread():
    return sum(n.get("content-desc") == "Unread" for n in nodes())


def movements(how, title):
    """Everything that moves, once: what is there when it is over is the same with Android's animations on and off."""
    to_list(); tap(rid="filter-Cloud")
    check(f"{how}_the_other_agent_alone", seen(text="Rotate API keys plan") and until(lambda: not has(text="Disk space on ci-1"), 10), screen_text())
    tap(rid="filter-Local"); check(f"{how}_and_this_one", seen(text="Disk space on ci-1") and until(lambda: not has(text="Rotate API keys plan"), 10), screen_text())
    ask(title); check(f"{how}_sent", seen(rid="sentAt"), screen_text())
    cmd("step df -h"); wait(rid="logHeader"); tap(rid="logHeader"); time.sleep(1.5); had = has(rid="stepTick")
    cmd("stepok"); check(f"{how}_ticked", not had and seen(rid="stepTick"), had); screenshot(f"{OUT}/n0012b-{how}-tick.png")
    to_list(); n = unread(); cmd("finish All **watered**.")
    check(f"{how}_unread", seen(contains="Finished") and until(lambda: unread() == n + 1, 10), (n, unread())); screenshot(f"{OUT}/n0012b-{how}-list.png")
    tap(text=title); wait(rid="copyAnswer", timeout=20); hide_keyboard(); tap(rid="answerMore"); time.sleep(1.5)
    if not has(text="Save answer"): shell("input swipe 520 1600 520 900 400"); time.sleep(1)
    tap(text="Save answer")
    check(f"{how}_saved", seen(rid="toastAction", timeout=8) and has(contains="Saved") and has(contains="Add details"), screen_text()); screenshot(f"{OUT}/n0012b-{how}-saved.png")
    until(lambda: not has(rid="toastAction"), 20)
    tap(rid="copyAnswer"); got = pasted(); check(f"{how}_copied", got == "All **watered**.", repr(got))
    to_list(); check(f"{how}_read", unread() == n, (n, unread())); tap(text="All")


def ours():
    """What is Talaria's on the screen, or about the thing that moved. Not Android's own card with what was copied: that isn't the app's."""
    return [n.get("text") or n.get("resource-id") for n in nodes() if (n.get("package") or "").startswith("app.talaria") or "Copied" in (n.get("text") or "")]


def cut_short():
    """Five times slower, and the phone locked, or the app left, in the middle of one."""
    shell(f"locksettings set-pin {PIN}")
    try:
        check("app_lock_on", nt.app_lock(True)); tap(rid="lockAfter-0"); time.sleep(1)
        to_list(); tap(text="water the plants"); wait(rid="copyAnswer", timeout=20); hide_keyboard()
        x, y = center(find(rid="copyAnswer"))
        shell(f"input tap {x} {y}; sleep 0.3; input keyevent KEYCODE_SLEEP; sleep 1; input keyevent KEYCODE_WAKEUP"); time.sleep(1.5)
        screenshot(f"{OUT}/n0012b-locked.png")
        check("nothing_over_the_lock_screen", q.locked() and ours() == [], ours())
        # The phone's PIN once: a slow phone still says "locked" for some seconds, and a second one would answer the app's own question.
        shell("input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard"); time.sleep(2); shell(f"input text {PIN}; input keyevent KEYCODE_ENTER")
        check("nor_over_the_app_lock", until(lambda: not q.locked()) and seen(contains="Unlock Talaria") and not has(contains="Copied")
              and not has(text="water the plants"), screen_text()); cover.unlocked()
        wait(rid="copyAnswer", timeout=20); x, y = center(find(rid="copyAnswer"))
        shell(f"input tap {x} {y}; sleep 0.3; input keyevent KEYCODE_HOME"); time.sleep(1.5); screenshot(f"{OUT}/n0012b-home.png")
        check("nothing_on_the_home_screen", ours() == [], ours()); cover.unlocked()
        wait(rid="copyAnswer", timeout=20); x, y = center(find(rid="copyAnswer")); shell(f"input tap {x} {y}")
        got, wing = cover.card("moving", cover.button)
        # As in cover0010: what a slow phone shows before the cover's first drawing is printed, and from the wing on nothing may be there.
        for i in range(3):
            if wing: break
            print("BEFORE the wing", got, flush=True); time.sleep(1); im = cover.outside(f"moving-{i + 2}")
            got, wing = max(cover.content(im, part) for part in (cover.TOP, cover.LOW)), bool(cover.wing(im))
        # Android's own line for the swipe can still be at the card's foot: 0.2 %. The smallest thing of the app's, "Copied", would be 3 %.
        check("nothing_on_the_recent_apps_card", got < .3 and wing, (got, wing)); cover.unlocked()
        ask("one more rule"); away(); cmd("change"); until(notices); now = notices()
        check("behind_the_lock_the_notice_names_nothing", len(now) >= 1 and not any("AGENTS" in t or "change" in t.lower() for n in now for t in n[:2]), now)
        cmd("settle"); cmd("finish Done.")
        check("app_lock_off", nt.app_lock(False))
    finally:
        shell(f"locksettings clear --old {PIN}")


adb("uninstall", PKG, check=False)
adb("install", "-r", OLD)
shell(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
launch(); add_first_agent()
before = through_the_update()
small()
swapped()
interrupted()
cut_and_several()
its_notice(before)
open_agents(); tap(rid="addAgent"); fill_agent("Cloud", SECOND_FAKE_URL); tap(rid="saveAgent"); time.sleep(3)
try:
    movements("moving", "water the plants")
    shell(f"{SCALE} 0"); shell(f"am force-stop {PKG}"); launch()
    movements("still", "feed the fish")
    shell(f"{SCALE} 5"); shell(f"am force-stop {PKG}"); launch()
    cut_short()
finally:
    shell(f"{SCALE} 1")
check("no_crash", app_crashes() == 0)
print(f"{sum(q.res)}/{len(q.res)} passed")
