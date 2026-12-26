#!/usr/bin/env python3
"""Long approvals: one that doesn't fit says how much more there is and offers "Read it all and decide" and Deny, never an Allow; on the
full screen Allow works once the command's end has been on screen, Deny at once. Then: the time left, what waits behind it, a request that
was missed (card, "Ask me again", Dismiss that stays), and one card after a restart.

What was sent is read from the fake agent's log.

Usage: approve1122.py <fifo> <fake.log> <old-staging.apk> <new-staging.apk>   (FakeHermesMain on 8642; WANT = the new version's name)
"""
import os
import re
import sys
import time

from drive import add_first_agent, adb, app_crashes, center, find, has, screenshot, shell, tap, type_text, wait

FIFO, LOG, OLD, NEW = sys.argv[1:5]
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


def lines():
    return open(LOG).read().splitlines()


def answers():
    """What the agent was sent for its approvals, in order ("once", "deny", "session", "always")."""
    return [l.rsplit(" CHOICE ", 1)[1].strip() for l in lines() if l.startswith("REQ ") and " CHOICE " in l]


def runs():
    return sum(l.startswith("RUN ") for l in lines())


def seen(timeout=15, **k):
    try:
        wait(timeout=timeout, **k); return True
    except TimeoutError:
        return False


def hide_keyboard():
    time.sleep(1)
    if "mInputShown=true" in shell("dumpsys input_method"):
        shell("input keyevent KEYCODE_ESCAPE"); end = time.time() + 5
        while "mInputShown=true" in shell("dumpsys input_method") and time.time() < end: time.sleep(0.5)  # on a slow phone it goes slowly, and a Back too soon leaves the chat
        if "mInputShown=true" in shell("dumpsys input_method"):  # Android 16 keeps it up on Escape: Back takes it away first
            shell("input keyevent KEYCODE_BACK"); time.sleep(1)


def ask(text):
    n = runs(); tap(rid="composer"); type_text(text); tap(rid="send")
    end = time.time() + 20
    while runs() == n and time.time() < end: time.sleep(0.3)
    hide_keyboard()


def approval(line):
    cmd(line); wait(rid="approvalCard", timeout=30); time.sleep(2)


def step(rid, then):
    """One tap, and the step it opens; its buttons work after 0.6 s."""
    tap(rid=rid); ok = seen(rid=then); time.sleep(1); return ok


def logged(words):
    """Whether the task's log says [words]. It is folded away under its one line: opened to read, then closed again
    (while it works in the chat, once it is done in a sheet)."""
    tap(rid="logHeader"); ok = seen(contains=words, timeout=10)
    if has(contains="Close sheet"): shell("input keyevent KEYCODE_BACK")
    else: tap(rid="logHeader")
    time.sleep(1); return ok


def scroll():
    w, h = map(int, re.findall(r"(\d+)x(\d+)", shell("wm size"))[-1])
    if "mCurrentRotation=ROTATION_90" in shell("dumpsys window displays"): w, h = h, w
    x = int(w * (0.7 if w > h else 0.5))  # sideways the list is on the left
    shell(f"input swipe {x} {int(h * 0.5)} {x} {int(h * 0.3)} 400"); time.sleep(1)


def reach(rid):
    """Scrolls until [rid] is on screen; a scroll must never answer."""
    for _ in range(8):
        if has(rid=rid): return True
        scroll()
    return False


LONG = "cd /srv/app && " + " && ".join(f"sudo systemctl restart worker{n}.service" for n in range(1, 41))


def box():
    n = find(rid="composer")
    return (n.get("text") or "") if n is not None else ""


def state(rid):
    """Whether that button works: it is off until the command's end has been on screen."""
    n = find(rid=rid)
    return n is not None and n.get("enabled") == "true"


def posts():
    return sum(1 for l in lines() if l.startswith("REQ ") and " POST " in l)


def to_the_end():
    for _ in range(25):
        if not has(rid="deskMore"): return True
        tap(rid="deskMore"); time.sleep(1)
    return False


adb("uninstall", PKG, check=False)
adb("install", "-r", OLD)
shell(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
launch()
add_first_agent()
print(adb("install", "-r", NEW).strip().splitlines()[-1])
shell(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
v = shell(f"dumpsys package {PKG} | grep -m1 versionName").strip()
check("updated", os.environ["WANT"] in v, v)
launch(); wait(rid="newChat", timeout=30)
tap(rid="newChat"); wait(rid="composer", timeout=20)
ask("restart all the workers")
if has(contains="send you notifications"): tap(text="Allow"); time.sleep(1)

# ---- 1. a long command on the card: the strip, with no Allow in it ----
approval("approval " + LONG); screenshot(f"{OUT}/a1122-strip.png")
check("strip_on_a_cut_card", has(rid="cutStrip") and has(text="Read it all and decide") and has(rid="stripDeny"))
check("says_how_many_lines", any(re.fullmatch(r"\d+ more lines", n.get("text") or "") for n in [find(rid="cutLines")] if n is not None))
check("says_who_and_why", has(contains="wants to run this") and has(contains="Asked because:"))
check("time_left_and_then", has(contains="min left, then it's denied"))
n = len(answers()); tap(rid="stripDeny")
check("deny_from_the_strip", seen(rid="approvalCard", gone=True, timeout=20) and answers()[n:] == ["deny"], answers()[n:])

# ---- 2. the full screen: Allow waits for the end, wider ones too; Deny doesn't ----
approval("approval " + LONG); n = len(answers()); tap(rid="stripRead"); wait(rid="approvalDesk", timeout=10); time.sleep(1)
screenshot(f"{OUT}/a1122-desk-unread.png")
check("allow_waits", has(rid="deskMore") and not state("choice-once") and state("choice-deny"))
tap(rid="choice-once"); time.sleep(2); check("a_tap_allows_nothing", answers()[n:] == [], answers()[n:])
step("stopAsking", "widerSays"); check("wider_ones_wait_too", not state("choice-session") and not state("choice-always") and state("choice-deny"))
step("stepBack", "stopAsking")
check("reaches_the_end", to_the_end()); time.sleep(1); screenshot(f"{OUT}/a1122-desk-read.png")
check("allow_works_at_the_end", state("choice-once"))
tap(rid="choice-once"); time.sleep(3); check("allowed_once", answers()[n:] == ["once"] and not has(rid="approvalDesk"), answers()[n:])

# ---- 3. a short one: no strip, as before; and what waits behind it ----
cmd("tool ls"); cmd("toolok"); approval("approval rm -rf build"); check("no_strip_when_it_fits", not has(rid="cutStrip") and state("choice-once"))
cmd("tool ls"); cmd("toolok"); cmd("approvalfor 50 rm -rf cache"); time.sleep(2)
check("one_more_after_this", has(contains="1 more after this") and has(contains="Next one: ")); screenshot(f"{OUT}/a1122-more.png")
tap(rid="choice-deny"); time.sleep(3)
if has(rid="approvalCard"): tap(rid="choice-deny"); time.sleep(3)

# ---- 4. missed: the agent says so on the step; the card fills the box and nothing else; Dismiss stays ----
cmd("missed rm -rf build"); ok = seen(rid="missedCard", timeout=40); time.sleep(1); screenshot(f"{OUT}/a1122-missed.png")
check("missed_card", ok and has(contains="You missed this request. It wasn't run.") and has(contains="rm -rf build"))
p = posts(); tap(rid="askAgain"); time.sleep(2); hide_keyboard()
check("ask_again_fills_the_box_only", "timed out while I was away" in box() and posts() == p, repr(box()))
tap(rid="dismissMissed"); time.sleep(2); check("dismissed", not has(rid="missedCard"))
shell(f"am force-stop {PKG}"); time.sleep(2); launch(); time.sleep(3)
if not has(rid="composer"): tap(contains="restart all the workers"); wait(rid="composer", timeout=20)
time.sleep(4); hide_keyboard(); check("stays_dismissed", not has(rid="missedCard"))

# ---- 5. a restart: one card; Continue fills the box ----
shell("input keyevent KEYCODE_BACK"); wait(rid="newChat", timeout=20); tap(rid="newChat"); wait(rid="composer", timeout=20)
ask("move the photos"); cmd("tool ls"); cmd("toolok"); cmd("tool mv a b"); cmd("unknown")
ok = seen(rid="restartNotice", timeout=40); time.sleep(1); screenshot(f"{OUT}/a1122-restart.png")
check("one_restart_card", ok and has(contains="restarted, and this task stopped") and has(contains="It had finished 1 step.") and not has(rid="errorCard") and not has(contains="Thinking"))
r = runs(); tap(rid="continue"); ok = seen(rid="restartNotice", gone=True, timeout=25); time.sleep(1); hide_keyboard()
check("continue_fills_the_box_only", ok and "Please continue from where you stopped" in box() and runs() == r, repr(box()))
check("no_second_card", not has(rid="errorCard")); screenshot(f"{OUT}/a1122-after-restart.png")

# ---- 6. sideways and twice the font size: the strip's two buttons are there ----
was = shell("settings get system font_scale").strip()
auto, rot = shell("settings get system accelerometer_rotation").strip(), shell("settings get system user_rotation").strip()


def strip(name):
    launch(); time.sleep(1)
    if not has(rid="composer"): tap(contains="move the photos"); wait(rid="composer", timeout=20)
    hide_keyboard(); approval("approval " + LONG); n = len(answers()); screenshot(f"{OUT}/a1122-{name}.png")
    check(f"{name}_strip", has(rid="stripRead") and has(rid="stripDeny"))
    if name == "sideways":  # the full screen there scrolls as one: the same strip, with the way to the end
        tap(rid="stripRead"); wait(rid="approvalDesk", timeout=20); time.sleep(1); screenshot(f"{OUT}/a1122-{name}-desk.png")
        check("sideways_desk_strip", has(rid="stripEnd") and has(rid="stripDeny") and answers()[n:] == [])
    tap(rid="stripDeny"); time.sleep(3); check(f"{name}_denied", answers()[n:] == ["deny"], answers()[n:])


tap(rid="composer"); tap(rid="send"); time.sleep(4)  # the words Continue put there: a task to ask in
try:
    shell("settings put system font_scale 2.0"); time.sleep(3); strip("bigfont")
    shell("settings put system font_scale 1.0"); time.sleep(3)
    if int(shell("getprop ro.build.version.sdk")) >= 36:
        # Turning the screen kills Android 16 itself on this emulator (mapper.ranchu "hasReadColorBufferDma"), and it can't start again
        # while that stays set. A screen that is wide from the start gives the app the same room.
        shell("wm size 2400x1080")
    else:
        shell("settings put system accelerometer_rotation 0"); shell("settings put system user_rotation 1")
    time.sleep(3); strip("sideways")
finally:  # the phone's settings go back even if a step fails
    shell("wm size reset")
    shell(f"settings put system font_scale {was if re.fullmatch(r'[0-9.]+', was) else '1.0'}")
    shell(f"settings put system user_rotation {rot if rot.isdigit() else 0}")
    shell(f"settings put system accelerometer_rotation {auto if auto.isdigit() else 1}")

cmd("finish All tidy."); time.sleep(3)
check("no_crash", app_crashes() == 0)
print(f"{sum(res)}/{len(res)} passed")
