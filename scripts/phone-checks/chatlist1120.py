#!/usr/bin/env python3
"""The chat list as drawn. The menu in words, search across the top line, one chip for
each agent with its trouble in words, NOW above the rest with what each row says, the bar only when its rows are out of sight,
"New chat with Cloud", rows that hold still under a finger, what you missed, "1 failed" on Scheduled, and large text on a narrow screen.
Tags inside the menu and the sheets can't be seen by uiautomator: those are checked by their words only.

Usage: chatlist1120.py <fifo> <fake.log> <old-staging.apk> <new-staging.apk>   (FakeHermesMain on 8642, its second agent on 8643; WANT = the new version's name)
"""
import os
import re
import sys
import time

from drive import (app_crashes, adb, center, clear_field, find, has, nodes, screenshot, shell, tap, type_text, wait, add_first_agent, fill_agent, SECOND_FAKE_URL,
                   open_agents, open_app_settings, open_projects, open_saved, open_search, open_status)

FIFO, LOG, OLD, NEW = sys.argv[1:5]
PKG = "app.talaria.staging"
OUT = os.environ.get("OUT", ".")
DISK, ACL, FLEET = "Disk space on ci-1", "Tailscale ACL tidy-up", "Fleet security review"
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


def runs():
    return sum(l.startswith("RUN ") for l in lines())


def job_reads():
    return sum(1 for l in lines() if "REQ " in l and " GET /api/jobs " in l + " ")  # of both agents


def hide_keyboard():
    time.sleep(1)
    if "mInputShown=true" in shell("dumpsys input_method"):
        shell("input keyevent KEYCODE_ESCAPE"); time.sleep(1)
        if "mInputShown=true" in shell("dumpsys input_method"):  # Android 16 keeps it up on Escape: Back takes it away first
            shell("input keyevent KEYCODE_BACK"); time.sleep(1)


def to_list():
    for _ in range(6):
        if has(rid="newChat"):
            return
        shell("input keyevent KEYCODE_BACK"); time.sleep(1.5)
    launch()


def words():
    return [n.get("text") for n in nodes() if n.get("text")]


def seen(timeout=20, **what):
    try: wait(timeout=timeout, **what); return True
    except TimeoutError: return False


def y_of(text):
    n = find(contains=text)
    return center(n)[1] if n is not None else None


def in_order(*texts):
    ys = [y_of(t) for t in texts]
    return None not in ys and ys == sorted(ys), ys


def send_in(title, text):
    to_list(); tap(contains=title); wait(rid="composer", timeout=20)
    n = runs(); tap(rid="composer"); type_text(text); tap(rid="send")
    end = time.time() + 20
    while runs() == n and time.time() < end: time.sleep(0.3)
    hide_keyboard()


adb("uninstall", PKG, check=False)
adb("install", "-r", OLD)
shell(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
launch()
add_first_agent()
print(adb("install", "-r", NEW).strip().splitlines()[-1])
v = shell(f"dumpsys package {PKG} | grep -m1 versionName").strip()
check("updated", os.environ["WANT"] in v, v)
launch(); wait(rid="newChat", timeout=30); time.sleep(3)

# ---- one agent: a status chip, no filter ----
check("one_agent_one_chip", has(rid="status-Local") and not has(rid="filter-Local"), words())
check("no_now_when_quiet", not has(text="Now"))
cmd("cloudjobfail")  # a job of the second agent's whose last run failed
open_agents(); tap(rid="addAgent")
fill_agent("Cloud", SECOND_FAKE_URL)
tap(rid="saveAgent"); wait(rid="saveAgent", gone=True, timeout=30); to_list(); time.sleep(3)

# ---- 6. a scheduled job that failed: looked at when the list is pulled down, once in half an hour ----


def list_reads():
    return sum(1 for l in lines() if "REQ " in l and " GET /api/sessions" in l)


def pull():
    for n in range(3):  # a slow phone can lose the swipe: a pull is one the agents were asked by
        before = list_reads(); shell("input swipe 540 900 540 1700 400"); time.sleep(4)
        if list_reads() > before:
            return
        print(f"pull {n + 1} never reached the agents", flush=True)
    check("a_pull_reaches_the_agents", False)  # else what the pull must not do would pass without one


pull(); check("one_failed", seen(contains="1 failed"), words()); screenshot(f"{OUT}/e1120-failed.png")
check("said_to_screen_readers", has(contains="Scheduled"))
quiet = job_reads(); pull(); pull(); time.sleep(20)
check("no_second_look_within_half_an_hour", job_reads() == quiet, job_reads() - quiet)
tap(rid="openScheduled"); wait(contains="Cloud backup", timeout=20); time.sleep(2); to_list(); time.sleep(1)
check("opening_scheduled_clears_it", not has(contains="1 failed") and not has(contains="job failed"), words())

# ---- 1. the top ----
screenshot(f"{OUT}/e1120-quiet.png")
top = [find(text="Chats"), find(rid="openScheduled"), find(rid="openSearch"), find(rid="listMenu")]
xs = [center(n)[0] for n in top if n is not None]
check("one_top_line", len(xs) == 4 and xs == sorted(xs) and max(abs(center(n)[1] - center(top[0])[1]) for n in top) < 60, xs)
tap(rid="listMenu"); time.sleep(1); screenshot(f"{OUT}/e1120-menu.png")
check("menu_in_words", in_order("Projects", "Saved", "Agents", "App settings")[0], words())
shell("input keyevent KEYCODE_BACK"); time.sleep(1)
open_projects(); check("projects_open", seen(text="New project")); to_list()
open_saved(); check("saved_opens", seen(rid="captureNote")); hide_keyboard(); to_list()
open_app_settings(); check("app_settings_open", seen(rid="appLockSwitch") or has(contains="App lock")); to_list()
tap(rid="openSearch"); time.sleep(2); screenshot(f"{OUT}/e1120-search.png")
check("search_with_keyboard", has(rid="search") and "mInputShown=true" in shell("dumpsys input_method") and not has(rid="listMenu"))
type_text("disk"); time.sleep(1); check("search_finds", has(contains=DISK) and not has(contains=FLEET), words())
hide_keyboard(); shell("input keyevent KEYCODE_BACK"); time.sleep(1.5)
check("back_closes_search", has(rid="listMenu") and has(contains=FLEET) and not has(rid="search"))

# ---- 2 and 5. the chips ----
tap(rid="filter-Cloud"); time.sleep(2); screenshot(f"{OUT}/e1120-cloud.png")
check("agent_line", has(contains="Cloud is online") and has(rid="agentDetails"), words())
check("new_chat_with_cloud", has(text="New chat with Cloud"))
tap(rid="newChat"); wait(rid="composer", timeout=20); time.sleep(2); hide_keyboard()
check("opens_that_agent", has(contains="Cloud is ready"), words()); to_list()
open_status("Cloud"); check("details_open_the_sheet", seen(contains="Scheduled jobs")); shell("input keyevent KEYCODE_BACK"); time.sleep(1.5)
tap(text="All"); time.sleep(1)

# ---- 3 and 4. NOW ----
send_in(ACL, "tidy the rules"); cmd("tool tailscale status")
send_in(DISK, "clear the caches"); cmd("approval sudo rm -rf /var/cache/builds/old")
to_list(); time.sleep(3); screenshot(f"{OUT}/e1120-now.png")
check("now_is_there", has(text="Now"), words())
check("waiting_then_working", in_order("Now", DISK, ACL, FLEET)[0], in_order("Now", DISK, ACL, FLEET))
check("rows_say_what", has(contains="Needs your approval · ") and has(contains="Working · Running tailscale status"), words())
check("each_once", sum(DISK in w for w in words()) == 1)
check("no_bar_beside_them", not has(rid="needsYouList"))
tap(rid="filter-Cloud"); time.sleep(1.5); screenshot(f"{OUT}/e1120-bar.png")
check("bar_when_filtered_away", has(rid="needsYouList") and has(contains="1 needs you · 1 working"), words())
tap(text="All"); time.sleep(1.5); check("bar_gone_again", not has(rid="needsYouList"))

# A finger on the list while the approval is answered elsewhere and the task ends: nothing moves until it is up.
x, y = shell("wm size").strip().split()[-1].split("x"); x, y = int(x) // 2, int(int(y) * 0.72)  # below the rows' middle, on the list
# A finger that rests on a row opens its menu over the list, so it moves a little first: it is scrolling, not pressing.
shell(f"input motionevent DOWN {x} {y}; input motionevent MOVE {x} {y - 40}; input motionevent MOVE {x} {y - 80}"); time.sleep(1)
before = (y_of(DISK), y_of(ACL))
cmd("settle"); cmd("finish Freed 38 GB of old builds."); time.sleep(2)
held = (y_of(DISK), y_of(ACL)); shell(f"input motionevent UP {x} {y - 80}")
if has(text="Rename"): shell("input keyevent KEYCODE_BACK")  # it came down on a row: its long-press menu
check("nothing_moves_under_a_finger", None not in before and held == before, (before, held))
to_list(); time.sleep(3); screenshot(f"{OUT}/e1120-finished.png")
check("finished_says_its_first_line", seen(contains="Finished · Freed 38 GB of old builds."), words())
tap(contains=DISK); wait(rid="composer", timeout=20); time.sleep(2); hide_keyboard(); to_list(); time.sleep(2)
check("read_it_is_quiet_again", not has(contains="Finished · "), words())

# ---- 0.0.8: what ran out while nobody answered, also with the app closed ----
send_in(DISK, "clear the rest too"); to_list(); cmd("missed rm -rf build")
check("missed_approval_on_the_row", seen(contains="You missed an approval · The rest is done."), words())
send_in(FLEET, "which one first"); to_list(); time.sleep(2); shell(f"am force-stop {PKG}"); time.sleep(1); cmd("missedquestion"); launch(); wait(rid="newChat", timeout=30)
check("missed_question_after_a_restart", seen(contains="You missed a question · I left both as they were.", timeout=40), words())
check("both_still_there", has(contains="You missed an approval · ") and in_order("Now", FLEET, DISK, ACL)[0], words()); screenshot(f"{OUT}/e1120-missed.png")
n = runs(); tap(contains=DISK); check("a_tap_opens_its_card", seen(rid="missedCard") and runs() == n); hide_keyboard(); to_list(); time.sleep(2)
check("opened_it_is_gone", not has(contains="You missed an approval") and has(contains="You missed a question"), words())
tap(contains=FLEET); wait(rid="composer", timeout=20); time.sleep(2); hide_keyboard(); to_list(); time.sleep(2)

cmd("offline"); shell(f"am force-stop {PKG}"); launch(); wait(rid="newChat", timeout=30)
check("trouble_in_words", seen(contains="Local · offline", timeout=40), words()); screenshot(f"{OUT}/e1120-offline.png")
cmd("online"); time.sleep(3)

# ---- large text on a narrow screen ----
density = shell("wm density").strip().split()[-1]
try:
    width = int(shell("wm size").strip().split()[-1].split("x")[0])
    shell(f"wm density {width * 160 // 320}"); shell("settings put system font_scale 2.0"); time.sleep(4)
    launch(); to_list(); time.sleep(3); screenshot(f"{OUT}/e1120-320dp-2x.png")
    boxes = [tuple(map(int, re.findall(r"\d+", n.get("bounds")))) for n in (find(text="Chats"), find(rid="openScheduled"), find(rid="openSearch"), find(rid="listMenu"), find(rid="newChat")) if n is not None]
    check("all_there_at_320dp_2x", len(boxes) == 5 and all(0 <= b[0] < b[2] <= width for b in boxes), boxes)
finally:
    shell("settings put system font_scale 1.0"); shell(f"wm density {density}"); time.sleep(3)

check("no_crash", app_crashes() == 0)
print(f"{sum(res)}/{len(res)} passed")
