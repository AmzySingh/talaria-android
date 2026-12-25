#!/usr/bin/env python3
"""Approvals, on the emulator: Deny and "Write it myself", readable commands, needs you.

Usage: approvals183.py <fifo> <fake.log> <old-staging.apk> <new-staging.apk>   (FakeHermesMain on 8642; WANT = the new version's name)
"""
import os
import sys
import time

from drive import app_crashes, adb, clear_field, find, has, nodes, screenshot, shell, tap, type_text, wait, add_first_agent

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


def reqs(part):
    return sum(1 for l in open(LOG).read().splitlines() if l.startswith("REQ ") and part in l)


def runs():
    return sum(l.startswith("RUN ") for l in open(LOG).read().splitlines())


def hide_keyboard():
    time.sleep(1)
    if "mInputShown=true" in shell("dumpsys input_method"):
        shell("input keyevent KEYCODE_ESCAPE")


def unread_dots():
    return sum(1 for x in nodes() if (x.get("content-desc") or "") == "Unread")


def to_list():
    for _ in range(6):
        if has(rid="newChat"):
            return
        shell("input keyevent KEYCODE_BACK"); time.sleep(1.5)
    launch()


def away_and_back(between):
    shell("input keyevent KEYCODE_HOME"); time.sleep(4)
    between(); time.sleep(2)
    shell(f"am start -n {PKG}/app.talaria.MainActivity"); time.sleep(6)


adb("uninstall", PKG, check=False)
adb("install", "-r", OLD)
shell(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
launch()
add_first_agent()
print(adb("install", "-r", NEW).strip().splitlines()[-1])
v = shell(f"dumpsys package {PKG} | grep -m1 versionName").strip()
check("updated", os.environ["WANT"] in v, v)
launch(); wait(rid="newChat", timeout=30)

def ask(text):
    n = runs(); tap(rid="composer"); type_text(text); tap(rid="send")
    end = time.time() + 20
    while runs() == n and time.time() < end: time.sleep(0.3)
    hide_keyboard()


# ---- a long command, a piece per line ----
tap(rid="newChat"); wait(rid="composer", timeout=20)
ask("restart the web server")
cmd("approval cd /srv/app && sudo systemctl stop nginx && rm -rf /tmp/build | tee log.txt"); wait(rid="approvalCard", timeout=30); time.sleep(2)
screenshot(f"{OUT}/approvals-card.png")
check("split_in_lines", has(text="sudo systemctl stop nginx &&") and has(text="rm -rf /tmp/build |"))
check("copy_offered", has(rid="copyCommand"))

# ---- Deny, then "Write it myself": the user's words go from the message box as an addition ----
before = reqs("/steer")
check("broken_on_purpose", False)
check("no_deny_and_explain", not has(contains="Deny and explain"))
tap(rid="choice-deny")
try: wait(rid="denyFollowUpWrite", timeout=15); told = True
except TimeoutError: told = False
screenshot(f"{OUT}/approvals-denied.png")
check("denied", reqs("/approval") >= 1)
check("write_it_myself_offered", told)
tap(rid="denyFollowUpWrite"); time.sleep(2)
n = find(rid="composer")
check("box_ready_to_add", n is not None and any(x.get("focused") == "true" for x in n.iter("node")) and not has(rid="denyFollowUps"))
type_text("just show me the logs"); tap(rid="send"); time.sleep(4)
check("note_added_once", reqs("/steer") == before + 1, reqs("/steer") - before)
cmd("finish OK, only the logs."); wait(contains="OK, only the logs.", timeout=30); time.sleep(2)

# ---- needs you: another chat waits while the user is elsewhere ----
ask("check the disks")
cmd("approval sudo smartctl -a /dev/sda")
to_list(); time.sleep(4); screenshot(f"{OUT}/approvals-list.png")
check("needs_you_on_the_list", has(contains="Needs your approval · "))
tap(contains="Disk space on ci-1"); wait(rid="composer", timeout=20); time.sleep(3); screenshot(f"{OUT}/approvals-bar.png")
check("needs_you_in_another_chat", has(rid="needsYou"))
# The bar opens the sheet of all tasks; the chat is one more tap.
tap(rid="needsYou"); time.sleep(2); tap(contains="Needs your approval"); wait(rid="approvalCard", timeout=20)
check("opens_the_chat_that_waits", has(rid="approvalCard") and not has(rid="needsYou"))
tap(rid="choice-deny"); time.sleep(2)

check("no_crash", app_crashes() == 0)
print(f"{sum(res)}/{len(res)} passed")
