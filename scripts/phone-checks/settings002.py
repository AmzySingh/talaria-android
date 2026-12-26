#!/usr/bin/env python3
"""The first agent's form, icons that say their name when held, a shared picture kept in Saved, and what
Run now asks.

An icon's name is in a window of its own that never takes the focus: uiautomator doesn't read it, so Android is asked for
that window, and the words are in the picture (s002-held.png) and in the JVM tests. Tags inside bottom sheets and dialogs can't
be seen by uiautomator: the share sheet and the question are read and tapped by their words.

Nothing here waits a fixed time: it waits for what comes.

Usage: settings002.py <fifo> <fake.log> <old-staging.apk> <new-staging.apk>   (the old one isn't used: this is a first start; WANT = the new version's name)
"""
import os
import re
import subprocess
import sys
import time

from drive import (ADB, FAKE_URL, app_crashes, adb, bounds, center, fill_agent, find, has, nodes, open_agents, open_saved, screenshot,
                   shell, tap, wait)

FIFO, LOG, OLD, NEW = sys.argv[1:5]
PKG = "app.talaria.staging"
OUT = os.environ.get("OUT", ".")
PICTURE = os.path.join(os.environ["FILES"], "photo.png")  # from make_files.py
JOB = "aaaaaaaaaaa1"
res = []


def check(name, ok, d=""):
    res.append(bool(ok))
    print(("PASS " if ok else "FAIL ") + name + (" - " + str(d)[:200] if d else ""), flush=True)


def until(what, timeout=20):
    end = time.monotonic() + timeout
    while True:
        r = what()
        if r or time.monotonic() > end: return r
        time.sleep(0.5)


def launch():
    def up():
        if has(text="Wait"): tap(text="Wait")
        return has(rid="firstRunStart") or has(rid="newChat")
    for _ in range(6):
        shell(f"am start -n {PKG}/app.talaria.MainActivity")
        if until(up, 12): return


def back_to_list():
    for _ in range(8):
        if has(rid="newChat"): return
        shell("input keyevent KEYCODE_BACK"); until(lambda: has(rid="newChat"), 3)
    raise TimeoutError("back to chat list")


def posts():
    """What could start something: writes to the agent."""
    return [l for l in open(LOG, errors="replace").read().splitlines() if " POST " in l or l.startswith("RUN ")]


def top(rid):
    n = find(rid=rid)
    return bounds(n)[1] if n is not None else None


def name_windows():
    """Compose's small windows over the app (an icon's name; an open menu is one too)."""
    return len(re.findall(r"Window #\d+ Window\{\S+ \S+ Pop-Up Window\}", shell("dumpsys window windows")))


adb("uninstall", PKG, check=False)
print(adb("install", "-r", NEW).strip().splitlines()[-1])
shell(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
v = shell(f"dumpsys package {PKG} | grep -m1 versionName").strip()
check("version", os.environ["WANT"] in v, v)
launch()

# ---- 1. the first agent ----
wait(rid="firstRunStart", timeout=40); screenshot(f"{OUT}/s002-first.png")
for _ in range(4):  # the first tap can come before the screen takes it
    tap(rid="firstRunStart")
    if until(lambda: has(rid="fieldUrl"), 10): break
order = [top(r) for r in ("fieldUrl", "fieldKey", "fieldName")]
check("address_key_name", None not in order and order == sorted(order), order)
check("only_what_is_needed", not has(text="COLOUR") and not has(rid="undoSendSwitch"))
check("where_is_closed", has(text="Where do I find these?") and not has(contains="API_SERVER_KEY"))
tap(text="Where do I find these?"); check("where_is_said", until(lambda: has(contains="API_SERVER_KEY") and has(contains="tailscale serve"))); screenshot(f"{OUT}/s002-where.png")
tap(text="Where do I find these?")
fill_agent("Local", FAKE_URL); check("key_not_shown", not has(contains="emulator-test-key"))
tap(rid="saveAgent"); wait(rid="newChat", timeout=30)
open_agents(); check("no_second_app_settings", not has(text="App settings"))
tap(contains="Local")
wait(rid="fieldUrl"); check("edit_has_the_colour", until(lambda: has(text="COLOUR")))
back_to_list()

# ---- 2. an icon, held ----
wait(rid="listMenu"); x, y = center(find(rid="listMenu")); was = name_windows()
hold = subprocess.Popen([ADB, "shell", f"input swipe {x} {y} {x} {y} 9000"])  # beside this script: what shows meanwhile is looked at
check("held_shows_a_name", until(lambda: name_windows() > was, 8)); screenshot(f"{OUT}/s002-held.png")
hold.wait(timeout=40)
check("the_name_goes", until(lambda: name_windows() == was, 15))
check("letting_go_is_no_press", has(rid="newChat") and not has(text="Saved"))
tap(rid="listMenu"); check("a_tap_still_opens_it", until(lambda: has(text="Saved")))
shell("input keyevent KEYCODE_BACK"); wait(text="Saved", gone=True)

# ---- 3. a shared picture, kept for later ----
n = len(posts())
adb("push", PICTURE, "/sdcard/Download/photo.png")
shell("content call --uri content://media --method scan_file --arg /sdcard/Download/photo.png")
found = until(lambda: re.findall(r"_id=(\d+), _display_name=photo\.png", shell("content query --uri content://media/external/file --projection _id:_display_name")))
u = f"content://media/external/file/{found[-1]}"
shell(f"am start -a android.intent.action.SEND -d {u} -t image/png --eu android.intent.extra.STREAM {u} --grant-read-uri-permission -n {PKG}/app.talaria.MainActivity")
check("sheet_names_it", until(lambda: has(text="Share with") and has(text="photo.png"), 30)); check("not_only_a_number", not has(text="1 file"))
wait(text="Save for later"); screenshot(f"{OUT}/s002-share.png")
tap(text="Save for later"); check("sheet_goes", until(lambda: not has(text="Share with"), 30))
back_to_list(); open_saved(); check("found_in_saved", until(lambda: any((x.get("resource-id") or "").startswith("collected-") for x in nodes()))); screenshot(f"{OUT}/s002-saved.png")
check("nothing_sent", len(posts()) == n, posts()[n:])
back_to_list()

# ---- 4. what Run now asks ----
open_agents(); tap(contains="Scheduled jobs on"); wait(rid=f"open-{JOB}", timeout=30)
tap(rid=f"open-{JOB}"); tap(rid=f"run-{JOB}")
check("asks_by_name", until(lambda: has(text="Run “Morning fleet check” now?")))
check("says_what_it_does", has(text="It starts on Local within a minute and does real work. Its schedule doesn't change.")); screenshot(f"{OUT}/s002-run.png")
tap(text="Cancel"); wait(text="Cancel", gone=True); check("cancel_asks_nothing", len(posts()) == n, posts()[n:])

check("no_crash", app_crashes() == 0)
print(f"{sum(res)}/{len(res)} passed")
