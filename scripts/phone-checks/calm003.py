#!/usr/bin/env python3
"""The calmer new chat and chat list.

The welcome with its one button "Carry on ..." (opens that chat, sends nothing; says when that chat waits for you), the agent choice on
one line (only a status other than Online is shown), the filters, Scheduled as a clock alone (and "1 failed" in words), rows whose mark
alone says the agent, and all of it at 320 dp with text at 200%. Sideways (list and chat side by side, no "Carry on") on Android 14 only.

Usage: calm003.py <fifo> <fake.log> <old-staging.apk> <new-staging.apk>   (FakeHermesMain on 8642; WANT = the new version's name)
"""
import atexit
import os
import re
import sys
import time

from drive import SECOND_FAKE_URL, adb, add_first_agent, app_crashes, bounds, center, fill_agent, find, has, nodes, open_agents, screenshot, shell, tap, type_text, wait

FIFO, LOG, OLD, NEW = sys.argv[1:5]
PKG = "app.talaria.staging"
OUT = os.environ.get("OUT", ".")
DISK = "Disk space on ci-1"
WELCOME = "What shall we work on?"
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


def until(cond, within=20):
    end = time.time() + within
    while time.time() < end:
        if cond(): return True
        time.sleep(0.4)
    return bool(cond())


def keyboard():
    return "mInputShown=true" in shell("dumpsys input_method")


def hide_keyboard():
    time.sleep(1)
    if keyboard():
        shell("input keyevent KEYCODE_ESCAPE"); time.sleep(1)
        if keyboard():  # Android 16 keeps it up on Escape: Back takes it away first
            shell("input keyevent KEYCODE_BACK"); until(lambda: not keyboard(), 8)


def to_list():
    for _ in range(6):
        if has(rid="newChat"): return
        shell("input keyevent KEYCODE_BACK"); time.sleep(1.5)
    launch()


def words():
    return [n.get("text") for n in nodes() if n.get("text")]


def said():
    return [n.get("content-desc") for n in nodes() if n.get("content-desc")]


def dp(px):
    return px * 160 / int(re.findall(r"density: (\d+)", shell("wm density"))[-1])  # the override comes last


def tagged(prefix):
    return [n for n in nodes() if (n.get("resource-id") or "").startswith(prefix)]


def choice(name):
    """The agent's button above the box, by the name on it."""
    return next((n for n in tagged("choose-") if any((d.get("text") or "") == name for d in n.iter("node"))), None)


def pick(name):
    """Tapped once it stands still: a new word on a button moves the row, and for 0.8 s after that a tap chooses nobody."""
    was, since, end = None, time.time(), time.time() + 40
    while time.time() < end:
        n = choice(name); at = bounds(n) if n is not None else None
        if at is None or at != was: was, since = at, time.time()
        elif time.time() - since >= 1.5 and not any("Checking…" in s for s in said() + words()): break
        time.sleep(0.4)
    else: raise SystemExit(f"{name}'s button never stood still: {was}")
    x, y = (was[0] + was[2]) // 2, (was[1] + was[3]) // 2; shell(f"input tap {x} {y}")


def new_chat(keyboard_stays=False):
    """The welcome is waited for with the keyboard away: on a phone on its side the keyboard may leave it no room at all."""
    to_list(); tap(rid="newChat"); wait(rid="composer", timeout=20)
    if not keyboard_stays: hide_keyboard()
    wait(rid="emptyState", timeout=20)


def clear_of_the_box(label):
    """The welcome ends where the agent choice begins, and that where the box does."""
    top, pick_, box = (find(rid=r) for r in ("emptyState", "agentChoice", "composer"))
    b = [bounds(n) if n is not None else None for n in (top, pick_, box)]
    check(f"{label}_nothing_covered", None not in b and b[0][3] <= b[1][1] + 2 and b[1][3] <= b[2][1] + 2, b)


def back_to_normal():
    shell("settings put system font_scale 1.0"); shell("wm density reset")


atexit.register(back_to_normal)  # also when it stops halfway: the next script starts at normal size
adb("uninstall", PKG, check=False)
adb("install", "-r", OLD)
shell(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
launch()
add_first_agent()
print(adb("install", "-r", NEW).strip().splitlines()[-1])
v = shell(f"dumpsys package {PKG} | grep -m1 versionName").strip()
check("updated", os.environ["WANT"] in v, v)
launch(); wait(rid="newChat", timeout=30)
cmd("cloudjobfail")
open_agents(); tap(rid="addAgent"); fill_agent("Cloud", SECOND_FAKE_URL)
tap(rid="saveAgent"); wait(rid="saveAgent", gone=True, timeout=30); to_list()

# ---- the list ----
wait(rid="filter-Cloud", timeout=20); wait(contains=DISK, timeout=20)
check("sections_as_written", not any(w in ("NOW", "PINNED", "TODAY", "EARLIER") for w in words()) and any(w in ("Pinned", "Today", "Earlier") for w in words()), words())
check("rows_show_no_agent", not any(w.startswith(("Local · ", "Cloud · ")) for w in words()), words())
check("rows_say_it_to_a_screen_reader", "Local" in said(), said())
clock = find(rid="openScheduled"); b = bounds(clock) if clock is not None else (0, 0, 0, 0)
check("scheduled_a_finger_wide", dp(b[2] - b[0]) >= 47 and dp(b[3] - b[1]) >= 47, b)
check("scheduled_says_its_name", "Scheduled" in said(), said())
for r in ("filter-Local", "filter-Cloud"):
    n = find(rid=r); b = bounds(n); check(f"{r}_a_finger_high", dp(b[3] - b[1]) >= 47, b)
screenshot(f"{OUT}/c003-list.png")
tap(rid="filter-Cloud"); check("a_filter_filters", until(lambda: has(contains="Cloud is online") and has(text="New chat with Cloud")), words()); screenshot(f"{OUT}/c003-filter.png")
tap(text="All"); until(lambda: has(contains=DISK))
if not has(contains="1 failed"):  # looked at when the list is pulled down
    shell("input swipe 540 900 540 1700 400")
if until(lambda: has(contains="1 failed"), 20):
    check("a_failed_job_keeps_its_words", True); screenshot(f"{OUT}/c003-failed.png")
    tap(rid="openScheduled"); check("it_opens_scheduled", until(lambda: has(rid="jobList"))); to_list()
    check("then_the_clock_alone", until(lambda: not has(contains="1 failed")) and has(rid="openScheduled"), words())
else: check("a_failed_job_keeps_its_words", False, words())

# ---- the welcome ----
new_chat(keyboard_stays=True); check("keyboard_is_up", until(keyboard)); clear_of_the_box("keyboard"); screenshot(f"{OUT}/c003-new-keyboard.png")
hide_keyboard(); check("welcome", has(text=WELCOME) and until(lambda: has(contains=" is ready")), words())
check("one_carry_on", until(lambda: len(tagged("recent-")) == 1) and has(text="Carry on"), words())
check("no_online_on_the_choice", until(lambda: "Online" not in words() and "Checking…" not in words()), words()); clear_of_the_box("welcome")
check("but_it_is_said", any(s.endswith(", Online") for s in said()), said()); screenshot(f"{OUT}/c003-new.png")
pick("Local"); check("the_other_agent", until(lambda: has(contains="Local is ready")), words())
n = runs(); until(lambda: tagged("recent-")); name = [d.get("text") for d in tagged("recent-")[0].iter("node") if d.get("text")][1]
x, y = center(tagged("recent-")[0]); shell(f"input tap {x} {y}")
check("carry_on_opens_it", until(lambda: has(rid="conversation") and not has(rid="emptyState")) and any(name in w for w in words()), (name, words()))
check("and_sends_nothing", runs() == n, runs() - n)

# ---- its chat waits for an answer ----
hide_keyboard(); tap(rid="composer"); type_text("clear the caches"); tap(rid="send"); until(lambda: runs() == n + 1); hide_keyboard()
cmd("approval sudo rm -rf /var/cache/builds/old"); until(lambda: has(contains="wants to run this")); new_chat(); pick("Local")
check("it_says_it_waits", until(lambda: any("Needs your approval" in (d.get("text") or "") for t in tagged("recent-") for d in t.iter("node"))), words()); screenshot(f"{OUT}/c003-waits.png")
cmd("settle"); cmd("finish Done."); to_list()

# ---- an agent that can't be reached: said on its button and under the welcome ----
cmd("offline"); shell(f"am force-stop {PKG}"); launch(); wait(contains="offline", timeout=60); new_chat(); pick("Local")
check("trouble_on_the_choice", until(lambda: has(text="Unreachable")), words())
check("trouble_under_the_welcome", until(lambda: has(contains="Can't reach Local.") and has(text="Try again")) and not has(contains="Local is ready"), words()); screenshot(f"{OUT}/c003-offline.png")
cmd("online"); tap(text="Try again"); check("and_ready_again", until(lambda: has(contains="Local is ready"), 40), words())

# ---- 320 dp wide, text at 200% ----
w = int(re.search(r"(\d+)x(\d+)", shell("wm size")).group(1))
shell("settings put system font_scale 2.0"); shell(f"wm density {w * 160 // 320}"); time.sleep(3)
launch(); to_list(); time.sleep(2); screenshot(f"{OUT}/c003-list-large.png")
new_chat(); clear_of_the_box("large"); screenshot(f"{OUT}/c003-new-large.png")
tap(text="Carry on"); check("large_carry_on_works", until(lambda: not has(rid="emptyState")))
back_to_normal(); time.sleep(3); launch(); to_list()

# ---- sideways ----
if int(shell("getprop ro.build.version.sdk")) >= 36: print("sideways not looked at: Android 16 can't be turned here (drive.py)")
else:
    auto, rot = shell("settings get system accelerometer_rotation").strip(), shell("settings get system user_rotation").strip()
    try:
        shell("settings put system accelerometer_rotation 0"); shell("settings put system user_rotation 1"); time.sleep(3)
        launch(); new_chat(); clear_of_the_box("sideways"); screenshot(f"{OUT}/c003-sideways.png")
        # 914 dp wide: the list stands beside the chat, with the latest chat in it, so there is no "Carry on" (from 840 dp).
        check("sideways_the_list_beside", has(rid="newChat") and has(rid="composer"), words())
        check("sideways_welcome_and_choice", has(text=WELCOME) and choice("Local") is not None and choice("Cloud") is not None, words())
        check("sideways_no_carry_on", not has(text="Carry on") and not tagged("recent-"), words())
    finally:  # the phone's rotation goes back even if a step fails
        shell(f"settings put system user_rotation {rot if rot.isdigit() else 0}")
        shell(f"settings put system accelerometer_rotation {auto if auto.isdigit() else 1}"); time.sleep(3)

check("no_crash", app_crashes() == 0)
print(f"{sum(res)}/{len(res)} passed")
