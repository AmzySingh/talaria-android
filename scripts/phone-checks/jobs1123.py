#!/usr/bin/env python3
"""The two-line list of scheduled jobs, "Get more from Talaria", and what the widget and the tasks
tile say and open.

Jobs: the failed one first and said in words, the paused ones in a closed group, everything else under a row's tap (which asks
the agent nothing), a paused job where it was, large text on a narrow screen. Get more: Android's own questions put the tiles
and the widget in place (no widget picker needed). Then a tap on them: one thing opens its chat, several with a task the sheet
of tasks with "Ready to read", several only to read the list; with the app lock on they say "Talaria" and the lock comes first.
Tags inside bottom sheets can't be seen by uiautomator: the tasks sheet is read and tapped by its words only.

Nothing here waits a fixed time: it waits for what comes, on a slow phone too.

Usage: jobs1123.py <fifo> <fake.log> <old-staging.apk> <new-staging.apk>   (FakeHermesMain on 8642; WANT = the new version's name)
"""
import os
import re
import sys
import time

from drive import (app_crashes, adb, add_first_agent, bounds, center, find, has, in_sight, nodes, open_agents, open_app_settings, screenshot,
                   shell, tap, type_text, wait)
from quick1120 import ASIDE, stop_the_clock

FIFO, LOG, OLD, NEW = sys.argv[1:5]
PKG = "app.talaria.staging"
TASKS, NOTE = f"{PKG}/app.talaria.home.TasksTile", f"{PKG}/app.talaria.home.CaptureTile"
WIDGET = f"{PKG}:id/widgetRoot"
OUT = os.environ.get("OUT", ".")
PIN = "1111"
FLEET, TIDY, DISK, DIGEST = "aaaaaaaaaaa1", "aaaaaaaaaaa2", "aaaaaaaaaaa3", "aaaaaaaaaaa5"  # failed; paused; worked, with another on under it; paused, under TIDY
res = []


def check(name, ok, d=""):
    res.append(bool(ok))
    print(("PASS " if ok else "FAIL ") + name + (" - " + str(d)[:200] if d else ""), flush=True)


def until(what, timeout=20):
    """What [what] gives, once it gives something: never a fixed time (a slow phone)."""
    end = time.monotonic() + timeout
    while True:
        r = what()
        if r or time.monotonic() > end: return r
        time.sleep(0.5)


def look(root=None):
    """The screen as one value: to tell that it changed."""
    return [(n.get("resource-id"), n.get("text"), n.get("bounds")) for n in nodes(root)]


def cmd(s):
    """Told to the fake agent, and done by it: it writes that down."""
    n = len(lines("CMD "))
    with open(FIFO, "w") as f:
        f.write(s + "\n")
    until(lambda: len(lines("CMD ")) > n)


def locked():
    return has(rid="unlock") or has(contains="Unlock Talaria") or has(contains="Talaria is locked")


def launch():
    def up():
        if has(text="Wait"): tap(text="Wait")  # Android's "isn't responding", on a slow phone
        return has(rid="firstRunStart") or has(rid="newChat") or has(rid="composer") or locked()
    for _ in range(6):
        shell(f"am start -n {PKG}/app.talaria.MainActivity")
        if until(up, 12): return


def unlock():
    for _ in range(3):
        if has(contains="Unlock Talaria") or has(contains="PIN"):
            type_text(PIN); shell("input keyevent KEYCODE_ENTER"); until(lambda: not locked(), 8)
        if not locked(): return
        if has(rid="unlock"): tap(rid="unlock"); until(lambda: has(contains="Unlock Talaria") or has(contains="PIN") or not locked(), 8)


def on_top():
    return PKG in shell("dumpsys activity activities | grep -m1 topResumedActivity || true")


def back():
    was = look(); shell("input keyevent KEYCODE_BACK"); until(lambda: look() != was, 5)


def home():
    shell("input keyevent KEYCODE_HOME"); until(lambda: not on_top() and nodes()[0].get("package") != PKG, 10)


def to_list():
    if not on_top(): launch()
    for _ in range(8):
        if has(rid="newChat"): return
        back()
    launch(); wait(rid="newChat")


def hide_keyboard():
    if until(lambda: "mInputShown=true" in shell("dumpsys input_method"), 2): back()


def lines(start, part=""):
    return [l for l in open(LOG).read().splitlines() if l.startswith(start) and part in l]


def job_posts():
    return lines("REQ ", " POST /api/jobs/")


def top(rid):
    n = find(rid=rid)
    return bounds(n)[1] if n is not None else None


def in_place(job, button, then):
    """Tap [button] of [job], wait for [then] in its place: (the row's top before, after). Before is taken with the button in sight."""
    b = f"{button}-{job}"
    in_sight(lambda: find(rid=b), wait(rid=b), b)
    was = top(f"open-{job}"); tap(rid=b)
    wait(rid=f"{then}-{job}", timeout=20)
    return was, top(f"open-{job}")


def words(rid):
    n = find(rid=rid)
    return (n.get("text") or "") if n is not None else ""


def slide(up=False):
    """The list or the page, a little: a short, slow move, so that nothing flies past."""
    w, h = map(int, shell("wm size").strip().split()[-1].split("x"))
    a, b = int(h * 0.70), int(h * 0.45)
    shell(f"input swipe {w // 2} {b if up else a} {w // 2} {a if up else b} 500")  # what reads the screen next waits until it stands still


def down_to(rid, tries=12):
    for _ in range(tries):
        if has(rid=rid): return True
        slide()
    return has(rid=rid)


def ask(text):
    """A new chat with a task that works, then back to the list."""
    to_list(); tap(rid="newChat"); wait(rid="composer", timeout=20)
    n = len(lines("RUN ")); tap(rid="composer"); type_text(text); tap(rid="send")
    until(lambda: len(lines("RUN ")) > n); hide_keyboard(); to_list()


def widget_says():
    n = find(rid=WIDGET)
    return (n.get("content-desc") or "") if n is not None else ""


def to_widget():
    """The home screen's page with the widget: Android may have put it on the second one, and Home goes back to the first."""
    home()
    if until(lambda: has(rid=WIDGET), 5): return
    w, h = map(int, shell("wm size").strip().split()[-1].split("x"))
    shell(f"input swipe {int(w * 0.85)} {h // 2} {int(w * 0.15)} {h // 2} 300")
    wait(rid=WIDGET)


def widget_shows(*parts):
    """The home screen's widget, once it says all of [parts]."""
    to_widget(); until(lambda: all(p in widget_says() for p in parts), 15)
    return widget_says()


def tap_widget():
    to_widget(); x, y = center(wait(rid=WIDGET)); shell(f"input tap {x} {y}"); until(on_top, 15)


def tap_tile(t):
    """As a person does: the shade opened, its pages turned until the tile shows, a finger on it. Android's own `click-tile` does
    nothing for a tile on another page whose service it has let go (one added by asking stands last)."""
    name = "Quick note" if t == NOTE else "Talaria"
    w, h = map(int, shell("wm size").strip().split()[-1].split("x"))
    pages = []
    def seen():
        all_ = [n for n in nodes() if "systemui" in (n.get("package") or "") and bounds(n)[3] < h * 0.8 and "notification" not in (n.get("resource-id") or "")]
        n = next((n for n in all_ if n.get("text") == name and "tile_label" in (n.get("resource-id") or "tile_label") and bounds(n)[1] < h * 0.6), None)
        # Android 16 draws a small tile as its picture alone: the name is what it is read out as.
        n = n if n is not None else next((n for n in all_ if re.match(rf"{name}(,|$)", n.get("content-desc") or "")), None)
        if n is None: pages.append(" / ".join(f"{(m.get('text') or m.get('content-desc'))[:24]} {bounds(m)} {(m.get('resource-id') or '').split('/')[-1]}" for m in all_ if m.get("text") or m.get("content-desc")))
        return n
    stop_the_clock(); shell("cmd statusbar expand-settings"); n = until(seen, 4)  # a notice that counts the seconds never stands still, and can't be read
    for _ in range(4):
        if n is not None: break
        shell(f"input swipe {int(w * 0.88)} {int(h * 0.375)} {int(w * 0.14)} {int(h * 0.375)} 250"); n = until(seen, 3)
    if n is None: print(f"{name}: not found in the shade, asked of Android instead; its pages:\n  " + "\n  ".join(dict.fromkeys(pages)), flush=True); shell(f"cmd statusbar click-tile {t}")
    else: x, y = center(n); shell(f"input tap {x} {y}")
    check("tile_in_sight: " + name, n is not None)
    # Until the shade has gone: with the app in front all along, "on top" says nothing yet.
    until(lambda: on_top() and not any("systemui" in (m.get("package") or "") and "qs" in (m.get("resource-id") or "") for m in nodes()), 15)


def tile_says(state=False):
    """What Quick Settings has for the tasks tile, from Android itself (its label and the line under it)."""
    out = shell("dumpsys activity service com.android.systemui/.SystemUIService QSTileHost") or ""
    # Each tile's state names the tile it is of: the first state after the name can be another tile's.
    m = next((x for x in re.finditer(r"State\[(.*)\]", out) if f"spec=custom({TASKS})" in x.group(1)), None)
    if not m: return ""
    if state: return (re.search(r"(?:^|,)\s*state=(\d)", m.group(1)) or ["", ""])[1]
    return " | ".join(v for k in ("label", "secondaryLabel") for v in re.findall(rf"(?:^|,)\s*{k}=(.*?)(?=,\s*\w+=|$)", m.group(1)) if v != "null")


def in_chat(*says):
    return until(lambda: has(rid="composer") and all(has(contains=s) for s in says), 25)


adb("uninstall", PKG, check=False)
adb("install", "-r", OLD)
shell(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
launch()
add_first_agent()
print(adb("install", "-r", NEW).strip().splitlines()[-1])
v = shell(f"dumpsys package {PKG} | grep -m1 versionName").strip()
check("updated", os.environ["WANT"] in v, v)
launch(); wait(rid="newChat", timeout=30)

# ---- 1. the jobs in two lines ----
cmd("jobfail"); cmd("morejobs")
open_agents(); tap(contains="Scheduled jobs on"); wait(rid=f"open-{FLEET}", timeout=20); wait(rid="jobsChecked")
screenshot(f"{OUT}/j1123-list.png")
check("summary", has(contains="1 failed") and has(contains="2 on") and has(contains="2 paused") and has(contains="checked "), words("jobsCounts"))
check("failed_said_in_words", words(f"state-{FLEET}").startswith("Failed "), words(f"state-{FLEET}"))
check("ask_why_without_opening", has(rid=f"ask-{FLEET}") and not has(rid=f"details-{FLEET}"))
check("paused_ones_closed", has(text="Paused (2)") and not has(rid=f"open-{TIDY}"))
tap(rid=f"open-{FLEET}"); wait(rid=f"details-{FLEET}")
check("everything_under_the_row", all(has(rid=f"{b}-{FLEET}") for b in ("run", "pause", "edit", "delete", "next", "instructions", "error")))
check("a_tap_asks_nothing", not job_posts(), job_posts())
screenshot(f"{OUT}/j1123-open.png")

# Paused, it stays where it was, with Resume where Pause was; and one of the paused group resumed stays there. Not with the
# failed one: that is first whatever is done to it. Sorted anew, the first would go into the closed group and the other out of it.
tap(rid=f"open-{FLEET}"); wait(rid=f"details-{FLEET}", gone=True)
down_to(f"open-{DISK}"); tap(rid=f"open-{DISK}")
was, now = in_place(DISK, "pause", "resume")
check("paused_in_its_place", was is not None and now == was and len(job_posts()) == 1, (was, now, job_posts()))
was, now = in_place(DISK, "resume", "pause")
check("resumed_in_its_place", was is not None and now == was and len(job_posts()) == 2, (was, now))
tap(rid=f"open-{DISK}"); wait(rid=f"details-{DISK}", gone=True)
down_to("pausedGroup"); tap(rid="pausedGroup"); down_to(f"open-{DIGEST}"); tap(rid=f"open-{DIGEST}")
was, now = in_place(DIGEST, "resume", "pause")
check("resumed_stays_in_the_group", was is not None and now == was and len(job_posts()) == 3 and (top("pausedGroup") or 0) < now, (was, now, top("pausedGroup")))
in_place(DIGEST, "pause", "resume"); tap(rid=f"open-{DIGEST}"); wait(rid=f"details-{DIGEST}", gone=True)
for _ in range(10):
    if has(rid=f"open-{FLEET}"): break
    slide(up=True)
tap(rid=f"open-{FLEET}"); wait(rid=f"details-{FLEET}")
n = len(lines("REQ ", " DELETE "))
tap(rid=f"delete-{FLEET}"); wait(contains="Delete this job?"); tap(text="Cancel"); wait(contains="Delete this job?", gone=True)
check("delete_asks", len(lines("REQ ", " DELETE ")) == n and has(rid=f"open-{FLEET}"))

# Twice the text on a narrow screen: the name and how it is doing can both be read.
try:
    w = int(shell("wm size").strip().split()[-1].split("x")[0])
    was = look(); shell("settings put system font_scale 2.0"); shell(f"wm density {w * 160 // 320}")
    until(lambda: on_top() and look() != was and (has(rid="jobList") or has(rid="newChat")), 30)
    if not has(rid="jobList"):
        to_list(); tap(rid="openScheduled"); wait(rid="jobList", timeout=20)
    for _ in range(10):  # opened, it is longer than the screen: back up to its name
        if has(rid=f"name-{FLEET}") and has(rid=f"state-{FLEET}"): break
        slide(up=True)
    else: down_to(f"state-{FLEET}")
    a, b = find(rid=f"name-{FLEET}"), find(rid=f"state-{FLEET}")
    check("readable_in_large_text", a is not None and b is not None and bounds(b)[1] >= bounds(a)[3] - 2 and bounds(b)[2] <= w, (a is not None and a.get("bounds"), b is not None and b.get("bounds")))
    screenshot(f"{OUT}/j1123-large.png")
finally:
    adb("shell", "settings put system font_scale 1.0", check=False); adb("shell", "wm density reset", check=False)
until(lambda: on_top() and (has(rid="jobList") or has(rid="newChat")), 30)

# ---- 2. Get more from Talaria ----
def said(tag):
    return words(f"{tag}-said")


def answer(*labels):
    """Android's own question, by any of its words; then until it has gone."""
    def asked():
        all_ = nodes()
        return next(((t, n) for t in labels for n in all_ if (n.get("text") or "").strip().lower() == t.lower()), None)
    q = until(asked, 30)
    if q is None: return None
    x, y = center(q[1]); shell(f"input tap {x} {y}"); until(lambda: asked() is None, 10)
    return q[0]


shell(f"cmd statusbar remove-tile {TASKS}"); shell(f"cmd statusbar remove-tile {NOTE}")
pin_set = False
try:
    to_list(); open_app_settings(); down_to("getMore"); tap(rid="getMore"); wait(rid="getMorePage")
    screenshot(f"{OUT}/j1123-more.png")
    tap(rid="addTile-Tasks")
    check("android_asks_for_the_tile", answer("Do not add tile", "Don't add tile"))
    check("refused_said", until(lambda: said("addTile-Tasks").startswith("Not added.")), said("addTile-Tasks"))
    tap(rid="addTile-Tasks"); answer("Add tile")
    check("tile_added", until(lambda: said("addTile-Tasks") == "Added to your quick settings."), said("addTile-Tasks"))
    check("tile_drawn_at_once", until(lambda: tile_says(state=True) in ("1", "2"), 10), "state " + tile_says(state=True))  # 0: "Unavailable"
    tap(rid="addTile-Tasks")
    check("already_there_said", until(lambda: said("addTile-Tasks") == "It’s in your quick settings already."), said("addTile-Tasks"))
    tap(rid="addTile-Note"); screenshot(f"{OUT}/j1123-note-tile.png"); check("called_quick_note", until(lambda: has(contains="Quick note"))); answer("Add tile")
    check("note_tile_added", until(lambda: said("addTile-Note") == "Added to your quick settings."), said("addTile-Note"))
    tap(rid="addWidget")
    check("home_screen_asks", answer("Add to home screen", "Add automatically", "Add"))
    if not on_top(): launch()
    check("widget_added", until(lambda: said("addWidget") == "It’s on your home screen."), said("addWidget"))
    down_to("nothing", tries=3); check("tips", has(contains="Swipe a chat left") and has(contains="Hold a chat to rename")); screenshot(f"{OUT}/j1123-more-end.png")
    back(); check("back_to_settings", has(rid="appLockSwitch") or has(rid="getMore"))

    # ---- 3. what they say, and what a tap opens ----
    said_now = widget_shows("Nothing new"); check("nothing_new", said_now == "Talaria. Nothing new", said_now)
    ask("alpha task please"); cmd("approval sudo systemctl restart nginx")
    open_app_settings()  # another screen was the last one
    said_now = widget_shows("1 needs you"); screenshot(f"{OUT}/j1123-needs.png")
    check("widget_says_needs_you", said_now == "Talaria. 1 needs you", said_now)
    check("tile_says_the_same", until(lambda: tile_says() == "Talaria | 1 needs you", 15), tile_says())
    tap_widget(); check("one_thing_its_chat", in_chat() and until(lambda: has(rid="approvalCard")))
    tap(rid="choice-once"); wait(rid="approvalCard", gone=True); to_list(); home(); cmd("finish Alpha is done.")
    said_now = widget_shows("1 to read"); check("one_to_read", said_now == "Talaria. 1 to read", said_now)

    # One to read and one that waits: the sheet of tasks, with what is to read under them.
    launch(); ask("bravo task please"); cmd("approval sudo reboot")
    said_now = widget_shows("1 needs you", "1 to read"); check("most_urgent_first", said_now == "Talaria. 1 needs you. 1 to read", said_now)
    check("tile_headline_only", until(lambda: tile_says() == "Talaria | 1 needs you", 15), tile_says())
    tap_tile(TASKS); check("several_the_tasks", until(lambda: has(contains="Needs your approval") and has(contains="Ready to read")))
    screenshot(f"{OUT}/j1123-sheet.png")
    ready = find(text="Ready to read"); rows = [n for n in nodes() if (n.get("text") or "") and bounds(n)[1] > bounds(ready)[1]] if ready is not None else []
    if rows:
        x, y = center(rows[0]); shell(f"input tap {x} {y}")
    check("ready_one_opens", bool(rows) and in_chat("Alpha is done."), [n.get("text") for n in rows][:3])

    # Read now, so only the other is left; it ends, and one more: only things to read, so the list.
    to_list(); home(); tap_widget(); check("only_the_other_left", until(lambda: has(rid="approvalCard"))); tap(rid="choice-once"); wait(rid="approvalCard", gone=True)
    to_list(); home(); cmd("finish Bravo is done."); widget_shows("1 to read")
    launch(); ask("charlie task please"); open_app_settings(); home(); cmd("finish Charlie is done.")
    said_now = widget_shows("2 to read"); check("two_to_read", said_now == "Talaria. 2 to read", said_now)
    tap_widget(); check("only_to_read_the_list", until(lambda: has(rid="newChat") and not has(rid="composer") and not has(contains="Ready to read")))
    tap_tile(NOTE); check("note_tile_opens_notes", until(lambda: has(rid="captureNote")), "" if has(rid="captureNote") else look()); hide_keyboard(); to_list()

    # ---- 4. with the app lock on: only "Talaria", and the lock comes first ----
    shell(f"locksettings set-pin {PIN}"); pin_set = True
    open_app_settings(); tap(rid="appLockSwitch"); wait(rid="lockAfter-0"); tap(rid="lockAfter-0"); wait(contains="At once also asks")
    to_widget(); until(lambda: widget_says() == "Talaria", 15)
    check("locked_says_nothing", widget_says() == "Talaria" and until(lambda: tile_says() == "Talaria", 15), (widget_says(), tile_says()))
    tap_widget(); check("lock_first", until(locked) and not has(rid="newChat") and not has(contains="is done"))
    unlock(); check("then_where_it_goes", until(lambda: has(rid="newChat") and not has(rid="appLockSwitch")))
finally:
    def switch():
        n = find(rid="appLockSwitch")
        return n.get("checked") if n is not None else None

    def asks():
        return has(contains="Confirm it's you") or has(contains="PIN")
    try:
        if pin_set:
            launch(); unlock(); to_list(); open_app_settings()
            if switch() == "true":
                tap(rid="appLockSwitch"); until(lambda: asks() or switch() == "false")
                if asks(): type_text(PIN); shell("input keyevent KEYCODE_ENTER")
            check("lock_off_again", until(lambda: switch() == "false"))
    except Exception as e:  # what went wrong first is said below; the phone is put back all the same
        check("lock_off_again", False, e)
    finally:
        # Whatever happened: the next script mustn't meet a locked phone, or these tiles.
        if pin_set: adb("shell", f"locksettings clear --old {PIN}", check=False)
        for t in (TASKS, NOTE): adb("shell", f"cmd statusbar remove-tile {t}", check=False)
        for key in dict.fromkeys(ASIDE): adb("shell", f"cmd notification unsnooze '{key}'", check=False)

check("no_crash", app_crashes() == 0)
print(f"{sum(res)}/{len(res)} passed")
