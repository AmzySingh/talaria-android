#!/usr/bin/env python3
"""0.0.12 on the emulator: chats from Telegram, the terminal and so on stand in the chat list.

Only what a phone shows and a unit test can't: the saved list through a real update, a real finger that scrolls, holds and swipes, Back to
the very same place, a phone without a network after the app was closed, and what is asked for while the app lock is on.

Usage: next0012.py <fifo> <fake.log> <old.apk> <new.apk>   (FakeHermesMain on 8642; WANT = the new version's name)
"""
import os
import re
import sys
import time

import notices1123 as nt
import quick1120 as q
from drive import (_from_menu, adb, add_first_agent, app_crashes, bounds, center, dump, find, has, nodes, screen_text, screenshot, shell, tap,
                   wait, wait_network)
from quick1120 import OUT, PIN, PKG, check, hide_keyboard, launch, to_list

q.FIFO, q.LOG, OLD, NEW = sys.argv[1:5]
MINE, TOP, DINNER, DISK = "Disk space on ci-1", "Fleet security review", "Dinner ideas", "Resize the web disk"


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


def back():
    shell("input keyevent KEYCODE_BACK"); time.sleep(1.5)


def looks(others=False):
    """How often the agent was asked for its chats; [others]: for any that aren't the app's own."""
    return len([l for l in lines("REQ ", " GET /api/sessions lei") if not others or not l.endswith(" SOURCE api_server")])


def place(title):
    """Where the row with exactly that title stands."""
    n = find(text=title)
    return bounds(n) if n is not None else None


def still(title):
    """The same, once it stands still."""
    was = None
    for _ in range(12):
        now = place(title)
        if now is not None and now == was: return now
        was = now; time.sleep(0.7)
    return was


def under(title):
    """The words under that title: the first text below it."""
    root = dump(); n = find(text=title, root=root)
    if n is None: return None
    left, _, _, low = bounds(n)
    below = [m for m in nodes(root) if m.get("text") and bounds(m)[1] >= low - 4 and abs(bounds(m)[0] - left) < 8]
    return min(below, key=lambda m: bounds(m)[1]).get("text") if below else None


def to_the_top():
    for _ in range(12):
        was = [n.get("text") for n in nodes() if n.get("text")]
        shell("input swipe 540 900 540 1700 150"); time.sleep(0.8)
        if [n.get("text") for n in nodes() if n.get("text")] == was: return


def pull():
    shell("input swipe 540 700 540 1700 400")


def hold(title):
    x, y = center(wait(text=title, timeout=20))
    shell(f"input swipe {x} {y} {x} {y} 900"); return seen(text="Continue in Talaria", timeout=10)  # (a sheet's tags can't be seen, only its words)


def read_and_back(name, title):
    was = still(title)
    tap(text=title)
    check(f"{name}_opens_to_read", seen(rid="otherChat") and not has(rid="composer"), screen_text()[:8])
    back()
    check(f"{name}_back_at_the_same_height", seen(rid="chatList") and still(title) == was, (was, place(title)))


def update():
    """The agent can't be reached at first: what stands there then is what the release before left on the phone."""
    cmd("others"); cmd("talks 45")
    shell(f"am force-stop {PKG}"); cmd("offline")
    print(adb("install", "-r", NEW).strip().splitlines()[-1])
    v = shell(f"dumpsys package {PKG} | grep -m1 versionName").strip()
    check("updated", os.environ["WANT"] in v, v)
    launch()
    check("own_list_at_once", seen(text=MINE) and not has(contains="Telegram · "), screen_text())
    cmd("online"); pull()
    check("the_others_join", seen(text=DINNER, timeout=60) and has(text=TOP), screen_text())  # (enough of them to push the others down)
    screenshot(f"{OUT}/n0012-list.png")


def in_the_list():
    to_the_top()
    check("where_it_is_from", (under(DINNER) or "").startswith("Telegram · ") and (under(DISK) or "").startswith("Terminal · "),
          (under(DINNER), under(DISK)))
    check("newest_first", place(DINNER)[1] < place(DISK)[1], (place(DINNER), place(DISK)))
    check("no_job_results", not has(contains="Nightly backup"), screen_text())
    read_and_back("at_the_top", DINNER)
    found = None
    for _ in range(12):
        shell("input swipe 540 1600 540 800 400"); time.sleep(0.8)
        rows = [n for n in nodes() if re.fullmatch(r"Talk (2\d|3\d)", n.get("text") or "") and 700 < bounds(n)[1] < 1700]
        if rows: found = rows[0].get("text"); break
    check("some_screens_down", found is not None, screen_text())
    if found: time.sleep(3); read_and_back("further_down", found)
    to_the_top()


def held():
    ok = hold(DINNER)
    check("held_it_says_where_from", ok and has(text="This chat is from Telegram. You can read it here. To write in it, continue in a copy."), screen_text())
    now = screen_text()
    check("and_offers_only_that", "Continue in Talaria" in now and not {"Archive", "Delete", "Pin", "Rename", "Mark as read", "Mark as unread"} & set(now), now)
    screenshot(f"{OUT}/n0012-held.png"); back()
    x1, y1, x2, y2 = place(DINNER)
    shell(f"input swipe 900 {(y1 + y2) // 2} 300 {(y1 + y2) // 2} 300"); time.sleep(1.5)
    check("a_swipe_does_nothing", not has(rid="swipeArchive") and not has(rid="otherChat") and has(text=DINNER), screen_text())


def copied():
    hold(DINNER); tap(text="Continue in Talaria")
    forks = lambda: len(lines("REQ ", "/fork "))
    check("asked_first", seen(text="Copy and end it") and forks() == 0, screen_text())
    tap(text="Copy and end it")
    check("the_copy_opens", seen(rid="composer", timeout=40) and until(lambda: forks() == 1, 5), (screen_text()[:8], forks()))
    hide_keyboard(); to_list()
    check("the_copy_stands_for_both", seen(text=DINNER + " #2") and until(lambda: not has(text=DINNER), 20), screen_text())
    screenshot(f"{OUT}/n0012-copied.png")
    _from_menu("Other Hermes chats")
    check("the_menu_still_has_the_original", seen(rid="otherList") and seen(text=DINNER), screen_text())
    to_list()


def without_a_network():
    shell("cmd connectivity airplane-mode enable")
    try:
        shell(f"am force-stop {PKG}"); time.sleep(2); launch()
        check("still_there_without_a_network", seen(text=DISK) and has(text=DINNER + " #2") and not has(text=DINNER), screen_text())
        check("still_says_where_from", (under(DISK) or "").startswith("Terminal · "), under(DISK))
        screenshot(f"{OUT}/n0012-offline.png")
    finally:
        shell("cmd connectivity airplane-mode disable")
    wait_network(); launch()


def behind_the_lock():
    shell(f"locksettings set-pin {PIN}")
    try:
        check("app_lock_on", nt.app_lock(True)); to_list(); time.sleep(5)
        shell(f"am force-stop {PKG}"); time.sleep(2); n, all_ = looks(others=True), looks()
        shell(f"am start -n {PKG}/app.talaria.MainActivity"); time.sleep(12)
        now = screen_text()
        check("locked_shows_none", has(contains="Unlock Talaria") or has(contains="PIN") or has(rid="unlock"), now)
        check("locked_names_none", not any(t in (w or "") for t in (DINNER, DISK, "Talk ", "Telegram") for w in now), now)
        check("locked_asks_for_none", looks(others=True) == n, lines("REQ ", " GET /api/sessions lei")[-3:])
        print(f"own chats asked for behind the lock: {looks() - all_ - (looks(others=True) - n)}", flush=True)
        shell(f"input text {PIN}"); shell("input keyevent KEYCODE_ENTER")
        check("unlocked_they_are_there", seen(text=DISK, timeout=40), screen_text())
        check("and_asked_for_now", until(lambda: looks(others=True) > n), looks(others=True) - n)
        check("app_lock_off", nt.app_lock(False))
    finally:
        shell(f"locksettings clear --old {PIN}")
    to_list()


adb("uninstall", PKG, check=False)
adb("install", "-r", OLD)
shell(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
launch(); add_first_agent(); wait(text=MINE, timeout=30)
update()
in_the_list()
held()
copied()
without_a_network()
behind_the_lock()
check("no_crash", app_crashes() == 0)
print(f"{sum(q.res)}/{len(q.res)} passed")
